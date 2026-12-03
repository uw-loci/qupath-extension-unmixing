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

import java.util.Locale;
import qupath.lib.roi.interfaces.ROI;

/**
 * The full-resolution pixel box read for one ROI: its bounds clipped to the image.
 *
 * @param x left edge, pixels
 * @param y top edge, pixels
 * @param width box width, pixels
 * @param height box height, pixels
 * @param channels channels read per pixel
 */
public record RegionPlan(int x, int y, int width, int height, int channels) {

    /**
     * Largest box read in one go, in float32 samples (pixels x channels): 1 GiB. Larger regions
     * are refused rather than tiled, for now.
     */
    public static final long MAX_SAMPLES = 1L << 28;

    /** Bounds of {@code roi} clipped to a {@code imageWidth} x {@code imageHeight} image. */
    public static RegionPlan of(ROI roi, int imageWidth, int imageHeight, int channels) {
        return of(
                roi.getBoundsX(),
                roi.getBoundsY(),
                roi.getBoundsWidth(),
                roi.getBoundsHeight(),
                imageWidth,
                imageHeight,
                channels);
    }

    static RegionPlan of(double bx, double by, double bw, double bh, int imageWidth, int imageHeight, int channels) {
        int x0 = (int) Math.max(0, Math.floor(bx));
        int y0 = (int) Math.max(0, Math.floor(by));
        int x1 = (int) Math.min(imageWidth, Math.ceil(bx + bw));
        int y1 = (int) Math.min(imageHeight, Math.ceil(by + bh));
        return new RegionPlan(x0, y0, Math.max(0, x1 - x0), Math.max(0, y1 - y0), channels);
    }

    /** @return pixels x channels */
    public long samples() {
        return (long) width * height * channels;
    }

    /** @return true when the box holds no pixels */
    public boolean isEmpty() {
        return width <= 0 || height <= 0;
    }

    /** @return null when the box can be read, otherwise why not */
    public String problem() {
        if (isEmpty()) {
            return "The selected annotation does not overlap the image.";
        }
        if (samples() > MAX_SAMPLES) {
            return String.format(
                    Locale.ROOT,
                    "The selected annotation is too large to unmix in one piece: %d x %d pixels x %d channels"
                            + " is %.1f GiB as 32-bit values (limit %.1f GiB). Draw a smaller annotation.",
                    width,
                    height,
                    channels,
                    samples() * 4.0 / (1L << 30),
                    MAX_SAMPLES * 4.0 / (1L << 30));
        }
        return null;
    }
}
