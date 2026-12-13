/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.analysis;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.Shape;
import java.awt.image.BufferedImage;
import java.awt.image.Raster;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import qupath.ext.unmixing.run.RunRecord;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.regions.ImageRegion;
import qupath.lib.regions.RegionRequest;

/**
 * The shuffled re-mix score ({@code remix_score.py}): per component, how well the references and
 * the solver recover that component when every component's abundances are shuffled across a pixel
 * sample, mixed back through the references with noise and unmixed again. A ranking, not an
 * accuracy: it is optimistic, because the references are exactly right by construction.
 *
 * @param names component names, in reference order
 * @param scores Pearson r per component; null when the component is 0 in every sampled pixel
 * @param nonzeroFraction fraction of sampled pixels where the first unmix gave the component a
 *     nonzero abundance
 * @param pixels pixels in the sample
 * @param noiseSd Gaussian noise added per channel (the first unmix's RMS residual per channel)
 * @param seed seed of the shuffle and the noise
 * @param normalization reference normalization used
 * @param sample how the pixels were chosen
 */
public record RemixScore(
        List<String> names,
        List<Double> scores,
        List<Double> nonzeroFraction,
        int pixels,
        double[] noiseSd,
        long seed,
        String normalization,
        String sample) {

    /** Scores below this are named as components that trade light with others. */
    public static final double LOW = 0.90;

    /** Most pixels sent to Python. */
    public static final int MAX_PIXELS = 20000;

    /** Seed for the pixel choice, the shuffle and the noise, so a rerun gives the same score. */
    public static final long SEED = 0;

    /** Side of the tiles the sample is read from. */
    static final int SAMPLE_TILE = 256;

    /** Most tiles read for one sample. */
    static final int SAMPLE_TILES = 16;

    /** What the score is, for logs, records and the Preview window. */
    public static final String ABOUT = "a ranking of the components, not an accuracy";

    /**
     * Reads {@code remix_score.py}'s result.
     *
     * @throws IOException when Python reported an error
     */
    public static RemixScore parse(String json, List<String> names, String normalization, String sample)
            throws IOException {
        JsonObject o = JsonParser.parseString(json).getAsJsonObject();
        if (o.has("error")) {
            throw new IOException("The re-mix score failed: " + o.get("error").getAsString());
        }
        List<Double> scores = new ArrayList<>();
        for (JsonElement e : o.getAsJsonArray("scores")) {
            scores.add(e.isJsonNull() ? null : e.getAsDouble());
        }
        List<Double> nonzero = new ArrayList<>();
        for (JsonElement e : o.getAsJsonArray("nonzero_fraction")) {
            nonzero.add(e.getAsDouble());
        }
        JsonArray sd = o.getAsJsonArray("noise_sd");
        double[] noise = new double[sd.size()];
        for (int i = 0; i < noise.length; i++) {
            noise[i] = sd.get(i).getAsDouble();
        }
        if (scores.size() != names.size()) {
            throw new IOException("The re-mix score has " + scores.size() + " components, expected " + names.size());
        }
        return new RemixScore(
                List.copyOf(names),
                java.util.Collections.unmodifiableList(scores),
                List.copyOf(nonzero),
                o.get("n_pixels").getAsInt(),
                noise,
                o.get("seed").getAsLong(),
                normalization,
                sample);
    }

    /** @return this score with {@code description} as its sample */
    public RemixScore withSample(String description) {
        return new RemixScore(names, scores, nonzeroFraction, pixels, noiseSd, seed, normalization, description);
    }

    /** @return the components scoring below {@link #LOW}, lowest first */
    public List<String> low() {
        List<Integer> idx = new ArrayList<>();
        for (int i = 0; i < scores.size(); i++) {
            if (scores.get(i) != null && scores.get(i) < LOW) {
                idx.add(i);
            }
        }
        idx.sort((a, b) -> Double.compare(scores.get(a), scores.get(b)));
        return idx.stream().map(names::get).toList();
    }

    /** @return "PD-L1 1.00, CD8 0.88, ..., Autofluorescence n/a (0 in every sampled pixel)" */
    public String scoresText() {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            Double s = scores.get(i);
            parts.add(
                    s == null
                            ? names.get(i) + " n/a (0 in every sampled pixel)"
                            : String.format(Locale.ROOT, "%s %.2f", names.get(i), s));
        }
        return String.join(", ", parts);
    }

    /** @return one line for logs, the run summary and the Preview window */
    public String text() {
        List<String> low = low();
        return String.format(Locale.ROOT, "Re-mix score (%s; 1 = recovered exactly): %s.", ABOUT, scoresText())
                + (low.isEmpty()
                        ? ""
                        : String.format(
                                Locale.ROOT,
                                " Below %.2f: %s; these trade light with other components, so check them first.",
                                LOW,
                                String.join(", ", low)))
                + String.format(
                        Locale.ROOT,
                        " Mean over the %d components %.2f (n/a counted as 0); compare this mean between "
                                + "normalizations in Preview.",
                        names.size(),
                        mean());
    }

    /**
     * @return the mean score over all components, a component without a score (0 in every sampled
     *     pixel) counted as 0; on LuCa this mean ranked the normalizations as their agreement with
     *     the scanner maker's unmixing did
     */
    public double mean() {
        double sum = 0;
        for (Double s : scores) {
            sum += s == null ? 0 : s;
        }
        return scores.isEmpty() ? Double.NaN : sum / scores.size();
    }

    /** @return how the score was made, including the noise model */
    public String method() {
        return String.format(
                Locale.ROOT,
                "Each component's abundances from unmixing %d sampled pixels (%s normalization) were shuffled "
                        + "across the pixels independently, mixed back through the references, given Gaussian noise "
                        + "with the first fit's RMS residual in each channel, and unmixed again; score = Pearson r "
                        + "between the shuffled and recovered abundances (seed %d). Optimistic: the references are "
                        + "exact by construction, so the score ranks components and does not predict their accuracy.",
                pixels,
                normalization,
                seed);
    }

    /** @return the record entry */
    public RunRecord.RemixScore toRecord() {
        RunRecord.RemixScore r = new RunRecord.RemixScore();
        r.about = ABOUT;
        r.method = method();
        r.normalization = normalization;
        r.pixels = pixels;
        r.seed = seed;
        r.sample = sample;
        r.noiseSd = noiseSd.clone();
        r.scores = new LinkedHashMap<>();
        r.nonzeroFraction = new LinkedHashMap<>();
        for (int i = 0; i < names.size(); i++) {
            r.scores.put(names.get(i), scores.get(i));
            r.nonzeroFraction.put(names.get(i), nonzeroFraction.get(i));
        }
        r.below = low();
        r.mean = mean();
        r.lowThreshold = LOW;
        return r;
    }

    /** @return a record entry saying why no score was made */
    public static RunRecord.RemixScore notComputed(String why) {
        RunRecord.RemixScore r = new RunRecord.RemixScore();
        r.about = ABOUT;
        r.error = why;
        return r;
    }

    /**
     * A pixel sample.
     *
     * @param pixels {@code [n][C]} source values
     * @param description for the record
     */
    public record Sample(double[][] pixels, String description) {}

    /**
     * Reads up to {@link #MAX_PIXELS} full-resolution pixels from up to {@link #SAMPLE_TILES}
     * tiles spread over {@code bounds}, keeping pixels inside {@code region} (when given) that are
     * finite and not zero in every channel. The choice is seeded, so the same image gives the same
     * sample.
     *
     * @param bounds area to sample, in level-0 pixels (its z and t are used)
     * @param region shape in level-0 pixels, or null for all of {@code bounds}
     */
    public static Sample samplePixels(ImageServer<BufferedImage> server, ImageRegion bounds, Shape region)
            throws IOException {
        int across = Math.max(1, (bounds.getWidth() + SAMPLE_TILE - 1) / SAMPLE_TILE);
        int down = Math.max(1, (bounds.getHeight() + SAMPLE_TILE - 1) / SAMPLE_TILE);
        int n = (int) Math.min((long) across * down, SAMPLE_TILES);
        int c = server.nChannels();
        double[][] keep = new double[MAX_PIXELS][];
        int kept = 0;
        long seen = 0;
        Random rng = seededRandom();
        double[] row = new double[SAMPLE_TILE];
        for (int i = 0; i < n; i++) {
            // As in the saturation sample: each column in turn, rows by a golden-ratio sequence.
            int col = n == (long) across * down ? i % across : (int) ((long) i * across / n);
            int r = n == (long) across * down ? i / across : (int) Math.floor(((i * 0.6180339887498949) % 1.0) * down);
            int x = bounds.getX() + col * SAMPLE_TILE;
            int y = bounds.getY() + r * SAMPLE_TILE;
            int w = Math.min(SAMPLE_TILE, bounds.getX() + bounds.getWidth() - x);
            int h = Math.min(SAMPLE_TILE, bounds.getY() + bounds.getHeight() - y);
            if (w <= 0 || h <= 0) {
                continue;
            }
            BufferedImage img = RegionReads.readRegionPadded(
                    server,
                    RegionRequest.createInstance(server.getPath(), 1.0, x, y, w, h, bounds.getZ(), bounds.getT()));
            if (img == null) {
                continue;
            }
            Raster raster = img.getRaster();
            double[][] bands = new double[c][w * h];
            for (int b = 0; b < c; b++) {
                for (int yy = 0; yy < h; yy++) {
                    raster.getSamples(0, yy, w, 1, b, row);
                    System.arraycopy(row, 0, bands[b], yy * w, w);
                }
            }
            for (int p = 0; p < w * h; p++) {
                int px = x + p % w;
                int py = y + p / w;
                if (region != null && !region.contains(px + 0.5, py + 0.5)) {
                    continue;
                }
                boolean signal = false;
                boolean finite = true;
                double[] v = new double[c];
                for (int b = 0; b < c; b++) {
                    v[b] = bands[b][p];
                    finite &= Double.isFinite(v[b]);
                    signal |= v[b] != 0;
                }
                if (!finite || !signal) {
                    continue;
                }
                seen++;
                if (kept < MAX_PIXELS) {
                    keep[kept++] = v;
                } else {
                    long j = (long) (rng.nextDouble() * seen);
                    if (j < MAX_PIXELS) {
                        keep[(int) j] = v;
                    }
                }
            }
        }
        double[][] out = java.util.Arrays.copyOf(keep, kept);
        String text = String.format(
                Locale.ROOT,
                "%d of %d pixels with signal, from %d full-resolution tile(s) of up to %d x %d in x %d y %d, %d x %d",
                kept,
                seen,
                n,
                SAMPLE_TILE,
                SAMPLE_TILE,
                bounds.getX(),
                bounds.getY(),
                bounds.getWidth(),
                bounds.getHeight());
        return new Sample(out, text);
    }

    /** @return {@link #scores} as a name-to-score map, in reference order */
    public Map<String, Double> byName() {
        Map<String, Double> m = new LinkedHashMap<>();
        for (int i = 0; i < names.size(); i++) {
            m.put(names.get(i), scores.get(i));
        }
        return m;
    }

    /**
     * Returns the generator for the reservoir sample.
     *
     * @return a new generator seeded with {@link #SEED}, so the sample is the same on every run
     */
    private static Random seededRandom() {
        return new Random(SEED);
    }
}
