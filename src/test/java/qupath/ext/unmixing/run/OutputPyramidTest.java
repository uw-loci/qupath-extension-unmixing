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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class OutputPyramidTest {

    @Test
    void theLuCaSlideGetsSevenLevelsAsWrittenBefore() {
        // 24960 x 34560: QuPath's dyadicDownsampling() wrote 7 levels (06c_performance.md).
        assertArrayEquals(new double[] {1, 2, 4, 8, 16, 32, 64}, OutputPyramid.downsamples(24960, 34560, 512), 0);
    }

    @Test
    void theThirtyTwoBandFieldGetsFiveLevels() {
        assertArrayEquals(new double[] {1, 2, 4, 8, 16}, OutputPyramid.downsamples(5604, 4200, 512), 0);
    }

    @Test
    void anImageInsideOneTileHasOneLevel() {
        assertArrayEquals(new double[] {1}, OutputPyramid.downsamples(300, 200, 512), 0);
    }

    @Test
    void diskNeedOfTheLuCaSlide() {
        // 4 components + residual, float32.
        OutputPyramid.DiskNeed need = OutputPyramid.diskNeed(24960, 34560, 5, 1);
        long tile = 512L * 512 * 5 * 4;
        // Levels 1 (25 x 34 tiles) and 2 (13 x 17 tiles) are staged at the same time.
        assertEquals((25 * 34 + 13 * 17) * tile, need.staging());
        long px =
                24960L * 34560 + 12480L * 17280 + 6240L * 8640 + 3120L * 4320 + 1560L * 2160 + 780L * 1080 + 390L * 540;
        assertEquals(px * 20, need.output());
        assertEquals(need.staging() + need.output(), need.total());
    }

    @Test
    void planesMultiplyTheNeed() {
        OutputPyramid.DiskNeed one = OutputPyramid.diskNeed(2000, 1500, 3, 1);
        OutputPyramid.DiskNeed four = OutputPyramid.diskNeed(2000, 1500, 3, 4);
        assertEquals(4 * one.staging(), four.staging());
        assertEquals(4 * one.output(), four.output());
    }

    @Test
    void aSingleLevelImageStagesNothing() {
        OutputPyramid.DiskNeed need = OutputPyramid.diskNeed(300, 200, 3, 1);
        assertEquals(0, need.staging());
        assertEquals(300L * 200 * 3 * 4, need.output());
    }
}
