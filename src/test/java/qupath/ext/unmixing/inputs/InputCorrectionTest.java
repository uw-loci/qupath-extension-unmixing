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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import qupath.ext.unmixing.analysis.TileUnmixer;

class InputCorrectionTest {

    static final double[][] REFS = {{1, 2, 3}, {4, 5, 6}};
    static final List<String> NAMES = List.of("A", "B");

    static ImageExposures image(double... ms) {
        return new ImageExposures(ms, ImageExposures.SOURCE_OPTION);
    }

    @Test
    void referencesAreRescaledByImageOverReferenceExposurePerComponentAndChannel() {
        double[][] refExp = {{10, 10, 20}, {5, 40, 40}};
        InputCorrection c = InputCorrection.of(REFS, refExp, NAMES, image(20, 20, 20), null, null);
        assertTrue(c.rescaled());
        assertArrayEquals(new double[] {2, 2, 1}, c.factors()[0]);
        assertArrayEquals(new double[] {4, 0.5, 0.5}, c.factors()[1]);
        assertArrayEquals(new double[] {2, 4, 3}, c.references()[0]);
        assertArrayEquals(new double[] {16, 2.5, 3}, c.references()[1]);
        assertTrue(c.fingerprintText().startsWith(" exposureScale="), c.fingerprintText());
        assertEquals(List.of("A", "B"), List.copyOf(c.toRecord().scaleFactors.keySet()));
    }

    @Test
    void equalExposuresChangeNothingAndLeaveTheFingerprintAlone() {
        double[][] refExp = {{7, 7, 9}, {7, 7, 9}};
        InputCorrection c = InputCorrection.of(REFS, refExp, NAMES, image(7, 7, 9), null, null);
        assertFalse(c.rescaled());
        assertTrue(c.identity());
        assertEquals("", c.fingerprintText());
        for (int j = 0; j < REFS.length; j++) {
            for (int ch = 0; ch < REFS[0].length; ch++) {
                assertEquals(
                        Double.doubleToRawLongBits(REFS[j][ch]),
                        Double.doubleToRawLongBits(c.references()[j][ch]),
                        "bit-identical reference value");
            }
        }
        assertTrue(c.exposureNote().contains("measured at this image's exposures"), c.exposureNote());
    }

    @Test
    void anUnknownSideMeansNoRescalingAndSaysWhich() {
        double[][] partly = {{10, 10, 10}, null};
        InputCorrection c = InputCorrection.of(REFS, partly, NAMES, image(20, 20, 20), null, null);
        assertFalse(c.rescaled());
        assertTrue(c.exposureNote().contains("references for B have no recorded exposures"), c.exposureNote());

        InputCorrection d = InputCorrection.of(
                REFS, new double[][] {{1, 1, 1}, {1, 1, 1}}, NAMES, ImageExposures.unknown("no file"), null, null);
        assertFalse(d.rescaled());
        assertTrue(d.exposureNote().contains("unknown: no file"), d.exposureNote());
    }

    @Test
    void theOffsetSkipsAllZeroPixelsAndSubtractsFromTheRest() {
        // 3 channels x 4 pixels: pixel 1 is all zero (outside the region), pixel 3 is zero in one channel only.
        float[] chw = {
            10, 0, 30, 0, //
            11, 0, 31, 5, //
            12, 0, 32, 0
        };
        InputCorrection.subtractOffset(chw, 3, 4, new double[] {1, 2, 3});
        assertArrayEquals(new float[] {9, 0, 29, -1, 9, 0, 29, 3, 9, 0, 29, -3}, chw);
    }

    @Test
    void theOffsetIsSubtractedInAnApposeFloatBuffer() {
        // 2 channels x 2 pixels, channel-major as ApposeArrays.bandsFloat32CHW writes; pixel 1 is all zero.
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocateDirect(4 * 4).order(java.nio.ByteOrder.nativeOrder());
        b.asFloatBuffer().put(new float[] {10, 0, 20, 0});
        InputCorrection.subtractOffset(b, 2, 2, new double[] {1, 2});
        float[] out = new float[4];
        b.asFloatBuffer().get(out);
        assertArrayEquals(new float[] {9, 0, 18, 0}, out);
    }

    @Test
    void theOffsetReachesTheSolverThroughTheWrapper() throws Exception {
        float[][] seen = new float[1][];
        TileUnmixer inner = (chw, c, h, w) -> {
            seen[0] = chw.clone();
            return new TileUnmixer.Result(new float[3][h * w], TileUnmixer.TileStats.EMPTY);
        };
        InputCorrection c =
                InputCorrection.of(REFS, null, NAMES, ImageExposures.unknown("x"), new double[] {1, 1, 1}, "entered");
        c.wrap(inner).unmix(new float[] {5, 6, 7}, 3, 1, 1);
        assertArrayEquals(new float[] {4, 5, 6}, seen[0]);
        assertEquals(" offset=1,1,1", c.fingerprintText());
        assertArrayEquals(new double[] {1, 1, 1}, c.toRecord().offset);
        assertEquals("entered", c.toRecord().offsetSource);

        InputCorrection none = InputCorrection.of(REFS, null, NAMES, ImageExposures.unknown("x"), null, null);
        assertSame(inner, none.wrap(inner), "no offset: the solver is used as it is");
        double[][] sample = {{1, 2, 3}};
        assertSame(sample, none.subtractOffset(sample));
    }

    @Test
    void anAllZeroOffsetIsNoOffset() {
        InputCorrection c =
                InputCorrection.of(REFS, null, NAMES, ImageExposures.unknown("x"), new double[] {0, 0, 0}, "entered");
        assertNull(c.offset());
        assertTrue(c.identity());
    }

    @Test
    void anOffsetOfTheWrongLengthIsRefused() {
        assertThrows(
                IllegalArgumentException.class,
                () -> InputCorrection.of(REFS, null, NAMES, ImageExposures.unknown("x"), new double[] {1, 2}, "e"));
    }

    @Test
    void numbersParseListsAndText() {
        assertArrayEquals(new double[] {1, 2.5, 3}, InputCorrection.numbers(List.of(1, 2.5, 3L), "x"));
        assertArrayEquals(new double[] {1, 2.5, 3}, InputCorrection.numbers("[1, 2.5 3]", "x"));
        assertThrows(IllegalArgumentException.class, () -> InputCorrection.numbers("1, a", "x"));
        assertThrows(IllegalArgumentException.class, () -> InputCorrection.numbers("", "x"));
        assertEquals("3.24,15.683391571044922", InputCorrection.joinExact(new double[] {3.24, 15.683391571044922}));
    }
}
