/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.refs;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.awt.geom.Area;
import java.awt.image.BufferedImage;
import java.awt.image.Raster;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.function.BiConsumer;
import org.apposed.appose.NDArray;
import qupath.ext.unmixing.analysis.RegionPlan;
import qupath.ext.unmixing.service.ApposeArrays;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.objects.PathObject;
import qupath.lib.regions.RegionRequest;
import qupath.lib.roi.RoiTools;
import qupath.lib.roi.interfaces.ROI;

/**
 * Blind references: sample pixels, find the most distinct pixel spectra (LUMIC {@code
 * essential_spectral_pixels} + {@code unique_profiles}), then refine them with LUMIC's MCR-ALS.
 */
public final class CandidateSearch {

    /** Largest search dimension (the convex hull explodes above it); matches the Python cap. */
    public static final int MAX_NPC = 8;
    /** Most pixels one search may sample; matches the Python cap. */
    public static final int MAX_PIXELS = 200_000;
    /** Full-resolution pixels read from a large image when sampling the whole image. */
    static final long WHOLE_IMAGE_BUDGET = 4L << 20;

    static final int TILE = 512;

    /**
     * Search settings.
     *
     * @param samplePixels pixels to sample, 1..{@link #MAX_PIXELS}
     * @param npc candidate search dimensions, 2..{@link #MAX_NPC}
     * @param noisePercent noise allowance for {@code unique_profiles}, percent
     * @param maxIterations MCR-ALS iteration limit
     * @param tolPercent MCR-ALS stops when an update improves the fit by no more than this
     * @param norm MCR-ALS spectrum scale: {@code L1}, {@code L2} or {@code none}
     * @param seed sampling seed, so a search can be repeated
     */
    public record Settings(
            int samplePixels,
            int npc,
            double noisePercent,
            int maxIterations,
            double tolPercent,
            String norm,
            long seed) {

        public static Settings defaults() {
            return new Settings(50_000, 4, 1.0, 50, 0.1, "L1", 0);
        }

        /** @throws IllegalArgumentException with the limit that was broken */
        public Settings {
            if (npc < 2 || npc > MAX_NPC) {
                throw new IllegalArgumentException(String.format(
                        Locale.ROOT, "Candidate search dimensions must be from 2 to %d (got %d).", MAX_NPC, npc));
            }
            if (samplePixels < 1 || samplePixels > MAX_PIXELS) {
                throw new IllegalArgumentException(
                        String.format(Locale.ROOT, "Sample from 1 to %d pixels (got %d).", MAX_PIXELS, samplePixels));
            }
            if (maxIterations < 1) {
                throw new IllegalArgumentException("Maximum iterations must be at least 1.");
            }
            if (!(noisePercent >= 0) || !(tolPercent > 0)) {
                throw new IllegalArgumentException("Noise allowance must be >= 0 and the stop change > 0.");
            }
            if (!List.of("L1", "L2", "none").contains(norm)) {
                throw new IllegalArgumentException("norm must be L1, L2 or none, not " + norm);
            }
        }
    }

    /** Sampled pixels: {@code values[n * channels + c]}. */
    public record Sample(float[] values, int n, int channels, long pixelsSeen, String description) {

        /** @return an (n, channels) float32 array for a task; the caller closes it */
        public NDArray toNDArray() {
            NDArray a = ApposeArrays.allocate(NDArray.DType.FLOAT32, n, channels);
            ApposeArrays.bytes(a).asFloatBuffer().put(values, 0, n * channels);
            return a;
        }
    }

    /** The outcome of MCR-ALS. */
    public record Refined(
            double[][] spectra,
            String stopReason,
            int iterations,
            int bestIteration,
            double bestRelativeL2,
            double[] rHistory) {

        /** @return the 02a status line */
        public String statusLine() {
            if ("converged".equals(stopReason)) {
                return String.format(
                        Locale.ROOT,
                        "MCR-ALS converged at iteration %d; best fit leaves %.1f %% unexplained.",
                        iterations,
                        bestRelativeL2 * 100);
            }
            return String.format(
                    Locale.ROOT,
                    "MCR-ALS stopped at the iteration limit (%d); the result may not be final. "
                            + "Best fit leaves %.1f %% unexplained.",
                    iterations,
                    bestRelativeL2 * 100);
        }
    }

    private CandidateSearch() {}

    /**
     * Samples pixels uniformly (reservoir sampling, seeded) from inside the regions, or from the
     * whole image when {@code regions} is empty. A large whole image is sampled from random
     * full-resolution 512-pixel tiles totaling about 4 M pixels.
     *
     * @param z plane for the whole-image case (regions use their own plane)
     * @param t time point for the whole-image case
     */
    public static Sample samplePixels(
            ImageServer<BufferedImage> server,
            Collection<PathObject> regions,
            int z,
            int t,
            int samplePixels,
            long seed)
            throws IOException {
        int c = server.nChannels();
        Reservoir res = new Reservoir(samplePixels, c, new SplittableRandom(seed));
        String description;
        if (regions != null && !regions.isEmpty()) {
            for (PathObject p : regions) {
                ROI roi = p.getROI();
                if (roi == null || !roi.isArea()) {
                    throw new IllegalArgumentException(p.getDisplayedName() + " has no area.");
                }
                RegionPlan plan = RegionPlan.of(roi, server.getWidth(), server.getHeight(), c);
                String problem = plan.problem();
                if (problem != null) {
                    throw new IllegalArgumentException(p.getDisplayedName() + ": " + problem);
                }
                Area area = RoiTools.getArea(roi);
                for (int ty = plan.y(); ty < plan.y() + plan.height(); ty += TILE) {
                    for (int tx = plan.x(); tx < plan.x() + plan.width(); tx += TILE) {
                        int w = Math.min(TILE, plan.x() + plan.width() - tx);
                        int h = Math.min(TILE, plan.y() + plan.height() - ty);
                        readInto(server, res, tx, ty, w, h, roi.getZ(), roi.getT(), area);
                    }
                }
            }
            description = regions.size() + " annotation" + (regions.size() == 1 ? "" : "s");
        } else {
            long total = (long) server.getWidth() * server.getHeight();
            List<int[]> tiles = new ArrayList<>();
            for (int ty = 0; ty < server.getHeight(); ty += TILE) {
                for (int tx = 0; tx < server.getWidth(); tx += TILE) {
                    tiles.add(new int[] {tx, ty});
                }
            }
            if (total > WHOLE_IMAGE_BUDGET) {
                shuffle(tiles, new SplittableRandom(seed ^ 0x5DEECE66DL));
                int keep = (int) Math.max(1, Math.ceil(WHOLE_IMAGE_BUDGET / (double) (TILE * TILE)));
                tiles = tiles.subList(0, Math.min(keep, tiles.size()));
                description = "whole image (" + tiles.size() + " random tiles of " + TILE + " x " + TILE + ")";
            } else {
                description = "whole image";
            }
            for (int[] xy : tiles) {
                int w = Math.min(TILE, server.getWidth() - xy[0]);
                int h = Math.min(TILE, server.getHeight() - xy[1]);
                readInto(server, res, xy[0], xy[1], w, h, z, t, null);
            }
        }
        if (res.n == 0) {
            throw new IllegalArgumentException("No pixels to sample in " + description + ".");
        }
        return new Sample(res.values, res.n, c, res.seen, description);
    }

    /**
     * Finds {@code k} starting spectra among the most distinct sampled pixels. Cancel by
     * restarting the Python process running it (the search cannot be interrupted).
     *
     * @return k raw pixel spectra
     */
    public static double[][] findCandidates(ScriptRunner runner, Sample sample, int k, Settings s) throws IOException {
        if (k < 1 || k > sample.channels()) {
            throw new IllegalArgumentException(
                    String.format(Locale.ROOT, "Ask for 1 to %d components (got %d).", sample.channels(), k));
        }
        NDArray pixels = sample.toNDArray();
        try {
            Map<String, Object> inputs = new LinkedHashMap<>();
            inputs.put("pixels", pixels);
            inputs.put("mode", "candidates");
            inputs.put("k", k);
            inputs.put("npc", s.npc());
            inputs.put("f", s.noisePercent());
            JsonObject r = runner.run("candidate_spectra", inputs, null);
            return matrix(r.getAsJsonArray("profiles"));
        } finally {
            ApposeArrays.closeQuietly(pixels);
        }
    }

    /**
     * Refines starting spectra with MCR-ALS.
     *
     * @param progress receives (iterations done, maximum); may be null
     */
    public static Refined refine(
            ScriptRunner runner, Sample sample, double[][] start, Settings s, BiConsumer<Long, Long> progress)
            throws IOException {
        int k = start.length;
        NDArray pixels = sample.toNDArray();
        NDArray startArray = ApposeArrays.float64Matrix(start, k, sample.channels());
        try {
            Map<String, Object> inputs = new LinkedHashMap<>();
            inputs.put("pixels", pixels);
            inputs.put("mode", "refine");
            inputs.put("start", startArray);
            inputs.put("k", k);
            inputs.put("mcr_iters", s.maxIterations());
            inputs.put("tol_percent", s.tolPercent());
            inputs.put("norm", s.norm());
            JsonObject r = runner.run("candidate_spectra", inputs, progress);
            return new Refined(
                    matrix(r.getAsJsonArray("spectra")),
                    r.get("stop_reason").getAsString(),
                    r.get("iterations").getAsInt(),
                    r.get("best_iteration").getAsInt(),
                    r.get("best_relative_l2").getAsDouble(),
                    LibraryReferences.doubles(r.getAsJsonArray("r_history")));
        } finally {
            ApposeArrays.closeQuietly(pixels, startArray);
        }
    }

    /** Components named "Candidate 1..k", unchecked until the user names them (02a 2c). */
    public static List<ReferenceDraft.Component> components(
            double[][] spectra, String source, Sample sample, Settings s, Refined refined) {
        List<ReferenceDraft.Component> out = new ArrayList<>();
        for (int i = 0; i < spectra.length; i++) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("source", source);
            p.put("sampled_pixels", sample.n());
            p.put("sampled_from", sample.description());
            p.put("npc", s.npc());
            p.put("noise_percent", s.noisePercent());
            p.put("seed", s.seed());
            if (refined != null) {
                Map<String, Object> mcr = new LinkedHashMap<>();
                mcr.put("iterations", refined.iterations());
                mcr.put("best_iteration", refined.bestIteration());
                mcr.put("stop_reason", refined.stopReason());
                mcr.put("best_relative_l2", refined.bestRelativeL2());
                mcr.put("norm", s.norm());
                mcr.put("tol_percent", s.tolPercent());
                mcr.put("max_iterations", s.maxIterations());
                p.put("mcr", mcr);
            }
            out.add(new ReferenceDraft.Component(
                    "Candidate " + (i + 1), spectra[i], p, ReferenceDraft.sourceLabel(p), false));
        }
        return out;
    }

    private static void readInto(
            ImageServer<BufferedImage> server, Reservoir res, int x, int y, int w, int h, int z, int t, Area area)
            throws IOException {
        if (w <= 0 || h <= 0) {
            return;
        }
        BufferedImage img = server.readRegion(RegionRequest.createInstance(server.getPath(), 1.0, x, y, w, h, z, t));
        Raster raster = img.getRaster();
        int c = res.channels;
        float[] px = new float[c];
        for (int yy = 0; yy < h; yy++) {
            for (int xx = 0; xx < w; xx++) {
                if (area != null && !area.contains(x + xx + 0.5, y + yy + 0.5)) {
                    continue;
                }
                for (int b = 0; b < c; b++) {
                    px[b] = raster.getSampleFloat(xx, yy, b);
                }
                res.offer(px);
            }
        }
    }

    private static void shuffle(List<int[]> list, SplittableRandom rng) {
        for (int i = list.size() - 1; i > 0; i--) {
            int j = rng.nextInt(i + 1);
            int[] tmp = list.get(i);
            list.set(i, list.get(j));
            list.set(j, tmp);
        }
    }

    private static double[][] matrix(JsonArray rows) {
        double[][] m = new double[rows.size()][];
        for (int i = 0; i < m.length; i++) {
            m[i] = LibraryReferences.doubles(rows.get(i).getAsJsonArray());
        }
        return m;
    }

    /** Uniform sample without replacement of a stream of pixels (Algorithm R). */
    static final class Reservoir {
        final float[] values;
        final int capacity;
        final int channels;
        final SplittableRandom rng;
        int n;
        long seen;

        Reservoir(int capacity, int channels, SplittableRandom rng) {
            this.values = new float[capacity * channels];
            this.capacity = capacity;
            this.channels = channels;
            this.rng = rng;
        }

        void offer(float[] px) {
            seen++;
            int slot;
            if (n < capacity) {
                slot = n++;
            } else {
                long j = rng.nextLong(seen);
                if (j >= capacity) {
                    return;
                }
                slot = (int) j;
            }
            System.arraycopy(px, 0, values, slot * channels, channels);
        }
    }
}
