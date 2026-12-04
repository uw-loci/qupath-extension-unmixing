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

import java.io.IOException;
import java.util.List;

/** Unmixes one tile. The production implementation runs {@code unmix_tile.py}; tests use a Java stand-in. */
public interface TileUnmixer {

    /**
     * @param chw source pixels as {@code [channel][y][x]} flattened, C order; pixels outside the
     *     region are already 0
     * @param channels C
     * @param height tile height
     * @param width tile width
     * @return {@code K + 1} bands of {@code height * width} values (abundances, then residual) and the tile's counts
     */
    Result unmix(float[] chw, int channels, int height, int width) throws IOException;

    /**
     * One tile's output.
     *
     * @param bands {@code [K + 1][height * width]}
     * @param stats the tile's counts
     */
    record Result(float[][] bands, TileStats stats) {}

    /**
     * Counts from one tile, as {@code unmix_tile.py} reports them.
     *
     * @param solvedPixels pixels fitted
     * @param zeroPixels all-zero pixels, given 0 without a fit
     * @param nanPixels pixels that could not be fit or had non-finite input
     * @param bvlsFallback pixels LUMIC refit with its bounded solver
     * @param sumSqRes sum of squared residuals over fitted and zero pixels
     * @param sumSqX sum of squared input over the same pixels
     * @param solver the solver that ran, as Python names it; several joined by "; " when tiles
     *     differed; null when no pixel needed a fit
     */
    record TileStats(
            long solvedPixels,
            long zeroPixels,
            long nanPixels,
            long bvlsFallback,
            double sumSqRes,
            double sumSqX,
            String solver) {

        /** No pixels. */
        public static final TileStats EMPTY = new TileStats(0, 0, 0, 0, 0, 0, null);

        /** @return the sum of both */
        public TileStats plus(TileStats o) {
            return new TileStats(
                    solvedPixels + o.solvedPixels,
                    zeroPixels + o.zeroPixels,
                    nanPixels + o.nanPixels,
                    bvlsFallback + o.bvlsFallback,
                    sumSqRes + o.sumSqRes,
                    sumSqX + o.sumSqX,
                    joinSolvers(solver, o.solver));
        }

        private static String joinSolvers(String a, String b) {
            if (a == null || a.isEmpty() || a.equals(b)) {
                return b == null || b.isEmpty() ? a : b;
            }
            if (b == null || b.isEmpty() || List.of(a.split("; ")).contains(b)) {
                return a;
            }
            return a + "; " + b;
        }

        /** @return ||X - A S|| / ||X||, or NaN when there was no signal */
        public double relativeResidual() {
            return sumSqX > 0 ? Math.sqrt(sumSqRes / sumSqX) : Double.NaN;
        }
    }
}
