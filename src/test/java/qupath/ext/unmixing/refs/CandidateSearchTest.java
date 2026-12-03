/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.refs;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.FloatBuffer;
import java.util.List;
import org.junit.jupiter.api.Test;
import qupath.ext.unmixing.service.ApposeArrays;

class CandidateSearchTest {

    @Test
    void nineSearchDimensionsAreRefusedBeforePythonRuns() {
        var e = assertThrows(
                IllegalArgumentException.class, () -> new CandidateSearch.Settings(50_000, 9, 1.0, 50, 0.1, "L1", 0));
        assertTrue(e.getMessage().contains("from 2 to 8"), e.getMessage());
        assertThrows(
                IllegalArgumentException.class, () -> new CandidateSearch.Settings(200_001, 4, 1.0, 50, 0.1, "L1", 0));
        assertThrows(
                IllegalArgumentException.class, () -> new CandidateSearch.Settings(1000, 4, 1.0, 50, 0.1, "max", 0));
    }

    @Test
    void regionsAreSampledInsideTheAnnotationOnlyAndRepeatably() throws Exception {
        var img = AnnotationReferencesTest.image();
        var left = AnnotationReferencesTest.rect(20, 10, 20, 20, null, null);
        var s1 = CandidateSearch.samplePixels(img.getServer(), List.of(left), 0, 0, 100, 7);
        var s2 = CandidateSearch.samplePixels(img.getServer(), List.of(left), 0, 0, 100, 7);
        assertEquals(100, s1.n());
        assertEquals(400, s1.pixelsSeen());
        assertArrayEquals(s1.values(), s2.values(), "same seed, same sample");
        for (int i = 0; i < s1.n(); i++) {
            assertEquals(100f, s1.values()[i * 4], "pixel " + i + " is from inside the annotation");
        }
        var all = CandidateSearch.samplePixels(img.getServer(), List.of(left), 0, 0, 1000, 7);
        assertEquals(400, all.n(), "fewer pixels than asked: all of them");
    }

    @Test
    void onlyPixelsInsideAnEllipseAreSampled() throws Exception {
        var img = AnnotationReferencesTest.image();
        var ellipse = qupath.lib.objects.PathObjects.createAnnotationObject(
                qupath.lib.roi.ROIs.createEllipseROI(20, 10, 20, 20, qupath.lib.regions.ImagePlane.getDefaultPlane()));
        var s = CandidateSearch.samplePixels(img.getServer(), List.of(ellipse), 0, 0, 1000, 3);
        // pi * 10^2 = 314 of the 400 bounding-box pixels
        assertTrue(s.pixelsSeen() > 300 && s.pixelsSeen() < 330, "" + s.pixelsSeen());
    }

    @Test
    void reservoirSamplingIsUniform() {
        int hits = 0;
        int trials = 2000;
        for (int t = 0; t < trials; t++) {
            var r = new CandidateSearch.Reservoir(10, 1, new java.util.SplittableRandom(t));
            for (int i = 0; i < 100; i++) {
                r.offer(new float[] {i});
            }
            for (int i = 0; i < 10; i++) {
                hits += r.values[i] >= 90 ? 1 : 0;
            }
        }
        // the last 10 of 100 pixels should fill 10 % of the slots
        assertEquals(0.10, hits / (10.0 * trials), 0.01);
    }

    @Test
    void aLargeWholeImageIsSampledFromAboutFourMegapixelsOfTiles() throws Exception {
        var big = new SyntheticServer(3000, 3000, List.of("a", "b"), (x, y, c) -> 1 + c);
        var s = CandidateSearch.samplePixels(big, List.of(), 0, 0, 5000, 1);
        assertEquals(big.pixelsRead, s.pixelsSeen(), "only the chosen tiles are read");
        assertTrue(s.pixelsSeen() > 3_000_000 && s.pixelsSeen() <= 16L * 512 * 512, "" + s.pixelsSeen());
        assertTrue(s.description().contains("16 random tiles"), s.description());
    }

    @Test
    void theSampleGoesToPythonAsPixelsByChannels() {
        var s = new CandidateSearch.Sample(new float[] {1, 2, 3, 4, 5, 6, 0, 0}, 3, 2, 3, "x");
        var a = s.toNDArray();
        try {
            assertArrayEquals(new int[] {3, 2}, ApposeArrays.shape(a));
            FloatBuffer f = ApposeArrays.bytes(a).asFloatBuffer();
            float[] got = new float[6];
            f.get(got);
            assertArrayEquals(new float[] {1, 2, 3, 4, 5, 6}, got);
        } finally {
            ApposeArrays.closeQuietly(a);
        }
    }
}
