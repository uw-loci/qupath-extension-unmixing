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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PoolTileUnmixerTest {

    private static final String DIRECT = "SciPy nnls direct";

    @Test
    void statsCarryTheSolverThatRan() {
        TileUnmixer.TileStats s = PoolTileUnmixer.parseStats("{\"solved_pixels\": 10, \"zero_pixels\": 2, "
                + "\"nan_pixels\": 1, \"bvls_fallback\": 0, \"solver\": \"" + DIRECT + "\", \"seconds\": 0.1, "
                + "\"sum_sq_res\": 1.5, \"sum_sq_x\": 3.0}");
        assertEquals(10, s.solvedPixels());
        assertEquals(DIRECT, s.solver());
    }

    @Test
    void aTileWithNothingToFitNamesNoSolver() {
        TileUnmixer.TileStats s = PoolTileUnmixer.parseStats("{\"solved_pixels\": 0, \"zero_pixels\": 4, "
                + "\"nan_pixels\": 0, \"bvls_fallback\": 0, \"solver\": null, \"seconds\": 0.1, "
                + "\"sum_sq_res\": 0, \"sum_sq_x\": 0}");
        assertNull(s.solver());
    }

    @Test
    void summedStatsNameEachSolverOnce() {
        TileUnmixer.TileStats a = stats(DIRECT);
        TileUnmixer.TileStats none = stats(null);
        TileUnmixer.TileStats other = stats("LUMIC nnls");
        TileUnmixer.TileStats sum = TileUnmixer.TileStats.EMPTY
                .plus(none)
                .plus(a)
                .plus(a)
                .plus(none)
                .plus(other)
                .plus(a);
        assertEquals(DIRECT + "; LUMIC nnls", sum.solver());
        assertEquals(6, sum.solvedPixels());
    }

    private static final String GPU = "own GPU solver (exact NNLS by enumerating active sets, CuPy float64)";
    private static final String AUTO = "LUMIC positive_least_squares (solver auto)";

    private static TileUnmixer.TileStats gpuTile(boolean fellBack, double diff, String note) {
        return PoolTileUnmixer.parseStats("{\"solved_pixels\": 100, \"zero_pixels\": 0, \"nan_pixels\": 0, "
                + "\"bvls_fallback\": 0, \"solver\": \"" + (fellBack ? AUTO : GPU) + "\", \"seconds\": 0.1, "
                + "\"sum_sq_res\": 1, \"sum_sq_x\": 2, \"gpu\": {\"checked\": " + (Double.isNaN(diff) ? 0 : 256)
                + ", \"max_rel_diff\": " + (Double.isNaN(diff) ? "null" : diff) + ", \"fell_back\": " + fellBack
                + ", \"note\": "
                + (note == null ? "null" : "\"" + note + "\"") + "}}");
    }

    @Test
    void withoutTheGpuSolverTheStatsSayNothingAboutIt() {
        TileUnmixer.TileStats s = stats(AUTO);
        assertSame(TileUnmixer.GpuCheck.NONE, s.gpu());
        assertFalse(s.gpu().used());
        assertEquals(AUTO, s.solverSummary());
        assertSame(
                TileUnmixer.GpuCheck.NONE,
                PoolTileUnmixer.parseStats("{\"solved_pixels\": 1, \"zero_pixels\": 0, "
                                + "\"nan_pixels\": 0, \"bvls_fallback\": 0, \"solver\": null, \"gpu\": null, "
                                + "\"sum_sq_res\": 0, \"sum_sq_x\": 0}")
                        .gpu());
    }

    @Test
    void gpuTilesAddUpTheirChecksAgainstLumic() {
        TileUnmixer.TileStats sum = TileUnmixer.TileStats.EMPTY
                .plus(gpuTile(false, 2e-15, null))
                .plus(gpuTile(false, 3.1e-15, null))
                .plus(gpuTile(false, 1e-16, null));
        TileUnmixer.GpuCheck g = sum.gpu();
        assertEquals(3, g.gpuTiles());
        assertEquals(0, g.lumicTiles());
        assertEquals(768, g.checkedPixels());
        assertEquals(3.1e-15, g.maxRelDiff());
        assertEquals(
                "own GPU solver (exact NNLS by active-set enumeration, after LUMIC's solver auto), validated "
                        + "against LUMIC on 768 pixels, max relative difference 3.1e-15",
                sum.solverSummary());
    }

    @Test
    void aTileLumicSolvedInsteadIsCountedWithItsReason() {
        String why = "GPU differs from LUMIC by 0.001 of the largest abundance (limit 1e-08)";
        TileUnmixer.TileStats sum =
                gpuTile(false, 1e-15, null).plus(gpuTile(true, 1e-3, why)).plus(gpuTile(false, 2e-15, null));
        assertEquals(2, sum.gpu().gpuTiles());
        assertEquals(1, sum.gpu().lumicTiles());
        assertEquals(1e-3, sum.gpu().maxRelDiff());
        String summary = sum.solverSummary();
        assertTrue(summary.startsWith("own GPU solver"), summary);
        assertTrue(summary.contains("1 of 3 tiles solved by LUMIC on the CPU instead (" + why + ")"), summary);
        assertTrue(summary.endsWith("; " + AUTO), summary);
    }

    @Test
    void whenLumicSolvedEveryTileTheSummarySaysTheGpuWasNotUsed() {
        String why = "11 components, above the GPU solver's limit of 10";
        TileUnmixer.TileStats sum = gpuTile(true, Double.NaN, why).plus(gpuTile(true, Double.NaN, why));
        assertEquals(0, sum.gpu().gpuTiles());
        assertTrue(Double.isNaN(sum.gpu().maxRelDiff()));
        assertEquals(
                AUTO + "; GPU solver on, but LUMIC solved all 2 tiles on the CPU (" + why + ")", sum.solverSummary());
    }

    private static TileUnmixer.TileStats stats(String solver) {
        return new TileUnmixer.TileStats(1, 0, 0, 0, 0, 0, solver);
    }
}
