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

import java.awt.Shape;
import java.awt.image.BufferedImage;
import java.awt.image.Raster;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import qupath.ext.unmixing.LumicCredits;
import qupath.ext.unmixing.spectra.ReferenceSet;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.regions.ImageRegion;
import qupath.lib.regions.RegionRequest;
import qupath.lib.roi.interfaces.ROI;

/**
 * Unmixes one small region in memory, with the same tile path as Unmix images, and writes
 * nothing. Tiles are computed one after another on the calling thread, so canceling that
 * thread's Python task stops it.
 */
public final class UnmixPreview {

    /** Largest preview side, in pixels. */
    public static final int MAX_SIDE = 1024;

    /**
     * A computed preview.
     *
     * @param box the region, in image pixels (level 0)
     * @param names component names, then {@code Residual}
     * @param bands {@code [K + 1][width * height]}, row by row
     * @param stats the region's counts (unresolved pixels, relative residual)
     * @param regionText how the box was chosen, for the header
     * @param remix the shuffled re-mix score on the box's pixels, or null
     * @param remixNote why there is no re-mix score, or null
     * @param saturation saturated pixels in the box (raw values), or null
     */
    public record Result(
            String imageName,
            ImageRegion box,
            List<String> names,
            float[][] bands,
            TileUnmixer.TileStats stats,
            String referencesName,
            String normalization,
            String regionText,
            RemixScore remix,
            String remixNote,
            SaturationCount.Report saturation) {

        /** A result without a re-mix score yet. */
        public Result(
                String imageName,
                ImageRegion box,
                List<String> names,
                float[][] bands,
                TileUnmixer.TileStats stats,
                String referencesName,
                String normalization,
                String regionText) {
            this(imageName, box, names, bands, stats, referencesName, normalization, regionText, null, null, null);
        }

        /** @return this result with a re-mix score, or with the reason there is none */
        public Result withRemix(RemixScore score, String note) {
            return new Result(
                    imageName,
                    box,
                    names,
                    bands,
                    stats,
                    referencesName,
                    normalization,
                    regionText,
                    score,
                    note,
                    saturation);
        }

        /** @return this result with its saturated-pixel counts */
        public Result withSaturation(SaturationCount.Report report) {
            return new Result(
                    imageName,
                    box,
                    names,
                    bands,
                    stats,
                    referencesName,
                    normalization,
                    regionText,
                    remix,
                    remixNote,
                    report);
        }

        /** @return the saturation line for the window: the warning, "none found", or "" when not counted */
        public String saturationText() {
            return saturation == null ? "" : saturation.text("This region");
        }

        /** @return the re-mix line for the window, or the reason there is none */
        public String remixText() {
            if (remix != null) {
                return remix.text();
            }
            return remixNote == null ? "" : "Re-mix score not computed: " + remixNote;
        }

        public int width() {
            return box.getWidth();
        }

        public int height() {
            return box.getHeight();
        }

        /** @return value of band {@code b} at preview pixel (px, py) */
        public float value(int b, int px, int py) {
            return bands[b][py * width() + px];
        }

        /**
         * The display range of one or more bands taken together, for scaling panels to gray.
         * Display only: it never changes a computed value.
         *
         * @param clip fraction of the values cut off at each end (0 = min to max, 0.005 = the
         *     0.5th to the 99.5th percentile)
         * @param band band indices pooled into one range
         * @return {low, high}, ignoring NaN; {0, 0} when every value is NaN
         */
        public float[] displayRange(double clip, int... band) {
            float[][] values = new float[band.length][];
            for (int i = 0; i < band.length; i++) {
                values[i] = bands[band[i]];
            }
            return UnmixPreview.displayRange(clip, values);
        }

        /** @return the 02a header line */
        public String header() {
            return String.format(
                    Locale.ROOT,
                    "Preview of %s, %s %d x %d at (%d, %d), %s, %s%s. Not saved.",
                    imageName,
                    regionText,
                    width(),
                    height(),
                    box.getX(),
                    box.getY(),
                    referencesName,
                    normalization,
                    stats.rl().used() ? ", Poisson solver (Richardson-Lucy)" : "");
        }

        /** @return who computed the abundances, for the window's credit line */
        public String credit() {
            return stats.rl().used()
                    ? "Computed by the Poisson solver (Richardson-Lucy, Kumar et al. 2025); references normalized by "
                            + "LUMIC " + LumicCredits.LUMIC_VERSION + "."
                    : "Computed by LUMIC " + LumicCredits.LUMIC_VERSION + ".";
        }
    }

    private UnmixPreview() {}

    /** Fraction cut off at each end by the default percentile contrast (0.5 % to 99.5 %). */
    public static final double DEFAULT_CLIP = 0.005;

    /**
     * The display range of the pooled values, ignoring NaN.
     *
     * @param clip fraction cut off at each end, 0 to below 0.5 (0 = min to max)
     * @return {low, high}; {0, 0} when every value is NaN
     */
    public static float[] displayRange(double clip, float[]... values) {
        if (!(clip >= 0 && clip < 0.5)) {
            throw new IllegalArgumentException("clip must be at least 0 and below 0.5, not " + clip);
        }
        int n = 0;
        for (float[] a : values) {
            n += a.length;
        }
        float[] all = new float[n];
        int k = 0;
        for (float[] a : values) {
            for (float v : a) {
                if (!Float.isNaN(v)) {
                    all[k++] = v;
                }
            }
        }
        if (k == 0) {
            return new float[] {0, 0};
        }
        Arrays.sort(all, 0, k);
        int lo = (int) Math.floor(clip * (k - 1));
        int hi = (int) Math.ceil((1 - clip) * (k - 1));
        return new float[] {all[lo], all[Math.max(lo, hi)]};
    }

    /**
     * The box for one area annotation: its bounds clipped to the image, cropped about its center
     * to at most {@link #MAX_SIDE} on each side.
     */
    public static ImageRegion boxFor(ROI roi, int imageWidth, int imageHeight) {
        return centered(
                roi.getBoundsX(),
                roi.getBoundsY(),
                roi.getBoundsWidth(),
                roi.getBoundsHeight(),
                imageWidth,
                imageHeight,
                roi.getZ(),
                roi.getT());
    }

    /**
     * The box for the visible part of the viewer, cropped about its center to at most {@link
     * #MAX_SIDE} on each side.
     */
    public static ImageRegion centered(
            double x, double y, double w, double h, int imageWidth, int imageHeight, int z, int t) {
        int x0 = (int) Math.max(0, Math.floor(x));
        int y0 = (int) Math.max(0, Math.floor(y));
        int x1 = (int) Math.min(imageWidth, Math.ceil(x + w));
        int y1 = (int) Math.min(imageHeight, Math.ceil(y + h));
        int bw = x1 - x0;
        int bh = y1 - y0;
        if (bw <= 0 || bh <= 0) {
            throw new IllegalArgumentException("The preview region does not overlap the image.");
        }
        if (bw > MAX_SIDE) {
            x0 += (bw - MAX_SIDE) / 2;
            bw = MAX_SIDE;
        }
        if (bh > MAX_SIDE) {
            y0 += (bh - MAX_SIDE) / 2;
            bh = MAX_SIDE;
        }
        return ImageRegion.createInstance(x0, y0, bw, bh, z, t);
    }

    /**
     * Unmixes {@code box} tile by tile.
     *
     * @param region pixels to keep inside the box (source coordinates), or null for all
     * @param canceled checked before each tile
     * @param progress receives (tiles done, tiles in all); may be null
     * @throws CancellationException when {@code canceled} turned true
     */
    public static Result compute(
            ImageServer<BufferedImage> source,
            String imageName,
            ReferenceSet refs,
            UnmixingSettings settings,
            ImageRegion box,
            Shape region,
            String regionText,
            TileUnmixer unmixer,
            BooleanSupplier canceled,
            BiConsumer<Integer, Integer> progress)
            throws IOException {
        if (box.getWidth() > MAX_SIDE || box.getHeight() > MAX_SIDE) {
            throw new IllegalArgumentException("A preview is at most " + MAX_SIDE + " x " + MAX_SIDE + " pixels.");
        }
        List<String> names = new ArrayList<>();
        for (int i = 0; i < refs.nComponents(); i++) {
            names.add(refs.displayName(i));
        }
        BooleanSupplier stop = canceled == null ? () -> false : canceled;
        UnmixedImageServer server = new UnmixedImageServer(
                source, names, true, unmixer, box, region, true, stop, "preview-" + System.nanoTime());
        int w = box.getWidth();
        int h = box.getHeight();
        int tile = UnmixingSettings.TILE_SIZE;
        int nb = names.size() + 1;
        float[][] bands = new float[nb][w * h];
        int total = ((w + tile - 1) / tile) * ((h + tile - 1) / tile);
        int done = 0;
        for (int ty = 0; ty < h; ty += tile) {
            for (int tx = 0; tx < w; tx += tile) {
                int tw = Math.min(tile, w - tx);
                int th = Math.min(tile, h - ty);
                BufferedImage img;
                try {
                    img = server.readRegion(RegionRequest.createInstance(server.getPath(), 1.0, tx, ty, tw, th));
                } catch (IOException e) {
                    if (stop.getAsBoolean()) {
                        throw new CancellationException("Preview stopped.");
                    }
                    throw e;
                }
                if (server.tilesFailed() > 0) {
                    throw new IOException("Unmixing the preview failed: " + server.firstFailure());
                }
                Raster r = img.getRaster();
                for (int b = 0; b < nb; b++) {
                    for (int y = 0; y < th; y++) {
                        for (int x = 0; x < tw; x++) {
                            bands[b][(ty + y) * w + tx + x] = r.getSampleFloat(x, y, b);
                        }
                    }
                }
                done++;
                if (progress != null) {
                    progress.accept(done, total);
                }
            }
        }
        names.add("Residual");
        return new Result(
                        imageName,
                        box,
                        List.copyOf(names),
                        bands,
                        server.stats(),
                        refs.name(),
                        settings.normalization(),
                        regionText)
                .withSaturation(server.saturationReport());
    }
}
