/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.run;

import java.util.ArrayList;
import java.util.List;

/** The pyramid levels of an unmixed image and the disk space writing it takes. */
public final class OutputPyramid {

    /** Tile edge in pixels of the computed image and of the file written. */
    public static final int TILE_SIZE = 512;

    private OutputPyramid() {}

    /**
     * Disk space for one unmixed image, in bytes.
     *
     * @param staging the largest the staged lower levels get while the file is written (two
     *     consecutive levels, whole tiles), deleted once the image is done
     * @param output the new file at most: every level uncompressed (lossless compression usually
     *     makes it smaller, by about half on the slides tried)
     */
    public record DiskNeed(long staging, long output) {
        /** @return both together: what must be free before the image starts */
        public long total() {
            return staging + output;
        }
    }

    /**
     * The downsamples {@code OMEPyramidWriter.Builder.dyadicDownsampling()} picks when called
     * before {@code tileSize(...)}: halving while both sides stay above the builder's default tile
     * (256, or the preferred tile when the whole image fits in one), then dropping levels with a
     * side of 16 pixels or less, as {@code build()} does.
     *
     * @param width image width
     * @param height image height
     * @param preferredTile the source server's preferred tile size
     * @return downsamples, ascending, the first 1
     */
    public static double[] downsamples(int width, int height, int preferredTile) {
        int t = preferredTile >= width && preferredTile >= height ? preferredTile : 256;
        List<Double> list = new ArrayList<>();
        double next = 1.0;
        do {
            list.add(next);
            next *= 2.0;
        } while ((int) (width / next) > t && (int) (height / next) > t);
        int last = 1;
        while (last < list.size() && width / list.get(last) > 16 && height / list.get(last) > 16) {
            last++;
        }
        return list.subList(0, last).stream().mapToDouble(Double::doubleValue).toArray();
    }

    /**
     * @param width unmixed image width (the region's bounding box)
     * @param height unmixed image height
     * @param bands channels written (components, plus the residual when written)
     * @param planes z slices times time points
     * @return the disk space the image takes while and after it is written
     */
    public static DiskNeed diskNeed(int width, int height, int bands, int planes) {
        double[] ds = downsamples(width, height, TILE_SIZE);
        long pixelBytes = (long) bands * Float.BYTES * planes;
        long output = 0;
        long[] staged = new long[ds.length + 1];
        for (int level = 0; level < ds.length; level++) {
            long w = Math.max(1, (long) (width / ds[level]));
            long h = Math.max(1, (long) (height / ds[level]));
            output += w * h * pixelBytes;
            if (level > 0) {
                long tiles = ceilDiv(w, TILE_SIZE) * ceilDiv(h, TILE_SIZE);
                staged[level] = tiles * TILE_SIZE * TILE_SIZE * pixelBytes;
            }
        }
        long staging = 0;
        for (int level = 1; level < ds.length; level++) {
            staging = Math.max(staging, staged[level] + staged[level + 1]);
        }
        return new DiskNeed(staging, output);
    }

    private static long ceilDiv(long a, long b) {
        return (a + b - 1) / b;
    }
}
