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
import static org.junit.jupiter.api.Assertions.assertNull;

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

    private static TileUnmixer.TileStats stats(String solver) {
        return new TileUnmixer.TileStats(1, 0, 0, 0, 0, 0, solver);
    }
}
