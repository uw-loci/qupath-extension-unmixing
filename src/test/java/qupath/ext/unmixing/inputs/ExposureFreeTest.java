/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.inputs;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import qupath.ext.unmixing.spectra.ReferenceSet;

class ExposureFreeTest {

    @TempDir
    Path tmp;

    static final double[][] REFS = {{1, 2, 3}, {4, 5, 6}};

    static ImageExposures image(double... ms) {
        return new ImageExposures(ms, ImageExposures.SOURCE_IM3);
    }

    @Test
    void anExposureFreeComponentFollowsTheImagesExposuresRelativeToTheLongest() {
        double[][] refExp = {null, {10, 10, 10}};
        boolean[] free = {true, false};
        InputCorrection c =
                InputCorrection.of(REFS, refExp, free, List.of("Curve", "Measured"), image(5, 10, 20), null, null);
        assertTrue(c.rescaled());
        assertArrayEquals(new double[] {0.25, 0.5, 1}, c.factors()[0]);
        assertArrayEquals(new double[] {0.5, 1, 2}, c.factors()[1]);
        assertEquals(List.of("Curve"), c.toRecord().exposureFree);
    }

    @Test
    void equalImageExposuresLeaveExposureFreeCurvesUntouched() {
        InputCorrection c = InputCorrection.of(
                REFS, null, new boolean[] {true, true}, List.of("A", "B"), image(7, 7, 7), null, null);
        assertFalse(c.rescaled());
        assertTrue(c.identity());
        assertEquals("", c.fingerprintText());
    }

    @Test
    void curvesWithoutRecordedExposuresAreExposureFreeAndRecordedOnesAreNot() throws Exception {
        ReferenceSet curves = ReferenceSet.read(RefFixtures.egfpMcherry(tmp.resolve("c.json")));
        assertArrayEquals(new boolean[] {true, true}, curves.componentExposureFree());
        ReferenceSet measured = ReferenceSet.read(RefFixtures.egfpMcherry(tmp.resolve("m.json"), 10.0, null));
        assertArrayEquals(new boolean[] {false, true}, measured.componentExposureFree());
    }
}
