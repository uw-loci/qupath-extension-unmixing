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
import java.util.Locale;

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
     * @param gpu what the GPU solver did, {@link GpuCheck#NONE} when it was off
     * @param rl what the Richardson-Lucy solver did, {@link RlCounts#NONE} for NNLS
     */
    record TileStats(
            long solvedPixels,
            long zeroPixels,
            long nanPixels,
            long bvlsFallback,
            double sumSqRes,
            double sumSqX,
            String solver,
            GpuCheck gpu,
            RlCounts rl) {

        /** No pixels. */
        public static final TileStats EMPTY = new TileStats(0, 0, 0, 0, 0, 0, null);

        /** Counts without the Richardson-Lucy solver. */
        public TileStats(
                long solvedPixels,
                long zeroPixels,
                long nanPixels,
                long bvlsFallback,
                double sumSqRes,
                double sumSqX,
                String solver,
                GpuCheck gpu) {
            this(solvedPixels, zeroPixels, nanPixels, bvlsFallback, sumSqRes, sumSqX, solver, gpu, RlCounts.NONE);
        }

        /** Counts without the GPU solver. */
        public TileStats(
                long solvedPixels,
                long zeroPixels,
                long nanPixels,
                long bvlsFallback,
                double sumSqRes,
                double sumSqX,
                String solver) {
            this(solvedPixels, zeroPixels, nanPixels, bvlsFallback, sumSqRes, sumSqX, solver, GpuCheck.NONE);
        }

        public TileStats {
            gpu = gpu == null ? GpuCheck.NONE : gpu;
            rl = rl == null ? RlCounts.NONE : rl;
        }

        /** @return the sum of both */
        public TileStats plus(TileStats o) {
            return new TileStats(
                    solvedPixels + o.solvedPixels,
                    zeroPixels + o.zeroPixels,
                    nanPixels + o.nanPixels,
                    bvlsFallback + o.bvlsFallback,
                    sumSqRes + o.sumSqRes,
                    sumSqX + o.sumSqX,
                    joinSolvers(solver, o.solver),
                    gpu.plus(o.gpu),
                    rl.plus(o.rl));
        }

        /**
         * @return the solver for the run record: Python's names, with the GPU solver's name replaced
         *     by how it was checked against LUMIC; null when no pixel needed a fit
         */
        public String solverSummary() {
            if (solver == null || !gpu.used()) {
                return solver;
            }
            if (gpu.gpuTiles() == 0) {
                return solver + "; GPU solver on, but LUMIC solved all " + gpu.lumicTiles() + " tiles on the CPU ("
                        + (gpu.notes() == null ? "no reason given" : gpu.notes()) + ")";
            }
            StringBuilder sb = new StringBuilder();
            for (String s : solver.split("; ")) {
                if (sb.length() > 0) {
                    sb.append("; ");
                }
                sb.append(s.startsWith(GpuCheck.PYTHON_NAME_PREFIX) ? gpu.describe() : s);
            }
            return sb.toString();
        }

        static String joinSolvers(String a, String b) {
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

    /**
     * What the Richardson-Lucy solver did over some tiles or regions (init_unmixing.py, solve_rl).
     *
     * @param pixels pixels it solved
     * @param iterationsSum iterations summed over those pixels
     * @param iterationsMax most iterations any pixel took
     * @param atCap pixels that reached the iteration limit without meeting the tolerance
     * @param clippedValues pixel values below 0 set to 0 before the fit
     * @param clippedReferenceValues reference values below 0 set to 0 (the same in every tile; the
     *     largest count is kept)
     * @param gpuTiles tiles the GPU solved
     * @param cpuTiles tiles the CPU solved although the GPU solver was on (it differed or declined)
     * @param checkedPixels pixels the CPU also solved, to check the GPU's result
     * @param maxRelDiff largest |GPU - CPU| over those pixels as a fraction of the largest
     *     abundance; NaN when nothing was checked
     * @param notes why the CPU solved tiles, distinct reasons joined by "; "; null when none
     */
    record RlCounts(
            long pixels,
            long iterationsSum,
            long iterationsMax,
            long atCap,
            long clippedValues,
            long clippedReferenceValues,
            long gpuTiles,
            long cpuTiles,
            long checkedPixels,
            double maxRelDiff,
            String notes) {

        /** The Richardson-Lucy solver did not run. */
        public static final RlCounts NONE = new RlCounts(0, 0, 0, 0, 0, 0, 0, 0, 0, Double.NaN, null);

        /** @return true when the Richardson-Lucy solver ran on any pixel */
        public boolean used() {
            return pixels > 0;
        }

        /** @return mean iterations per pixel, NaN when none */
        public double iterationsMean() {
            return pixels > 0 ? (double) iterationsSum / pixels : Double.NaN;
        }

        /** @return the sum of both */
        public RlCounts plus(RlCounts o) {
            if (!o.used() && o.cpuTiles == 0) {
                return this;
            }
            if (!used() && cpuTiles == 0) {
                return o;
            }
            double max = Double.isNaN(maxRelDiff)
                    ? o.maxRelDiff
                    : Double.isNaN(o.maxRelDiff) ? maxRelDiff : Math.max(maxRelDiff, o.maxRelDiff);
            return new RlCounts(
                    pixels + o.pixels,
                    iterationsSum + o.iterationsSum,
                    Math.max(iterationsMax, o.iterationsMax),
                    atCap + o.atCap,
                    clippedValues + o.clippedValues,
                    Math.max(clippedReferenceValues, o.clippedReferenceValues),
                    gpuTiles + o.gpuTiles,
                    cpuTiles + o.cpuTiles,
                    checkedPixels + o.checkedPixels,
                    max,
                    TileStats.joinSolvers(notes, o.notes));
        }

        /**
         * @param maxIterations the run's iteration limit
         * @param stopText the run's stopping rule in words
         * @return e.g. "Richardson-Lucy on 1200000 pixels: 71.3 iterations on average, at most 912;
         *     0 pixels reached the limit of 1000 (stop: ...); 0 values below 0 set to 0"
         */
        public String describe(int maxIterations, String stopText) {
            StringBuilder sb = new StringBuilder(String.format(
                    Locale.ROOT,
                    "Richardson-Lucy on %d pixels: %.1f iterations on average, at most %d; %d pixels (%s) reached "
                            + "the limit of %d without meeting the tolerance (stop rule: %s); %d input values below 0 "
                            + "set to 0",
                    pixels,
                    iterationsMean(),
                    iterationsMax,
                    atCap,
                    percent(atCap, pixels),
                    maxIterations,
                    stopText,
                    clippedValues));
            if (clippedReferenceValues > 0) {
                sb.append(String.format(Locale.ROOT, "; %d reference values below 0 set to 0", clippedReferenceValues));
            }
            if (gpuTiles > 0 || cpuTiles > 0) {
                sb.append(String.format(
                        Locale.ROOT,
                        "; GPU solved %d of %d tiles, checked against the CPU on %d pixels, max relative difference %s",
                        gpuTiles,
                        gpuTiles + cpuTiles,
                        checkedPixels,
                        Double.isNaN(maxRelDiff) ? "n/a" : String.format(Locale.ROOT, "%.2g", maxRelDiff)));
                if (cpuTiles > 0) {
                    sb.append(" (CPU instead: ")
                            .append(notes == null ? "no reason given" : notes)
                            .append(')');
                }
            }
            return sb.toString();
        }

        private static String percent(long part, long whole) {
            return whole > 0 ? String.format(Locale.ROOT, "%.2f %%", 100.0 * part / whole) : "n/a";
        }
    }

    /**
     * What the optional GPU solver did over some tiles (init_unmixing.py, solve_abundances_checked).
     *
     * @param gpuTiles tiles whose result came from the GPU
     * @param checkedPixels pixels LUMIC also solved, to check the GPU's result
     * @param maxRelDiff largest |GPU - LUMIC| over those pixels, as a fraction of the largest
     *     abundance LUMIC gave them in the same tile; NaN when nothing was checked
     * @param lumicTiles tiles LUMIC solved instead (the GPU differed, declined or failed)
     * @param notes why, distinct reasons joined by "; "; null when none
     */
    record GpuCheck(long gpuTiles, long checkedPixels, double maxRelDiff, long lumicTiles, String notes) {

        /** The GPU solver was off. */
        public static final GpuCheck NONE = new GpuCheck(0, 0, Double.NaN, 0, null);

        /** Start of the solver name unmix_tile.py reports for the GPU (SOLVER_GPU). */
        public static final String PYTHON_NAME_PREFIX = "own GPU solver";

        /** @return true when the GPU solver was on for any tile */
        public boolean used() {
            return gpuTiles > 0 || lumicTiles > 0;
        }

        /** @return the sum of both */
        public GpuCheck plus(GpuCheck o) {
            if (!o.used()) {
                return this;
            }
            if (!used()) {
                return o;
            }
            double max = Double.isNaN(maxRelDiff)
                    ? o.maxRelDiff
                    : Double.isNaN(o.maxRelDiff) ? maxRelDiff : Math.max(maxRelDiff, o.maxRelDiff);
            return new GpuCheck(
                    gpuTiles + o.gpuTiles,
                    checkedPixels + o.checkedPixels,
                    max,
                    lumicTiles + o.lumicTiles,
                    TileStats.joinSolvers(notes, o.notes));
        }

        /**
         * @return e.g. "own GPU solver (exact NNLS by active-set enumeration, after LUMIC's solver
         *     auto), validated against LUMIC on 256000 pixels, max relative difference 3.1e-15"
         */
        public String describe() {
            String s = String.format(
                    Locale.ROOT,
                    "own GPU solver (exact NNLS by active-set enumeration, after LUMIC's solver auto), "
                            + "validated against LUMIC on %d pixels, max relative difference %s",
                    checkedPixels,
                    Double.isNaN(maxRelDiff) ? "n/a" : String.format(Locale.ROOT, "%.2g", maxRelDiff));
            if (lumicTiles > 0) {
                s += String.format(
                        Locale.ROOT,
                        "; %d of %d tiles solved by LUMIC on the CPU instead (%s)",
                        lumicTiles,
                        gpuTiles + lumicTiles,
                        notes == null ? "no reason given" : notes);
            }
            return s;
        }
    }
}
