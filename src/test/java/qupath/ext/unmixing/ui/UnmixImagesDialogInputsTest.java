/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import qupath.ext.unmixing.inputs.ImageExposures;
import qupath.ext.unmixing.inputs.RefFixtures;
import qupath.ext.unmixing.spectra.ReferenceSet;

/** The text and checks behind the dialog's Offset and Exposures rows. */
class UnmixImagesDialogInputsTest {

    @TempDir
    Path tmp;

    @Test
    void theExposuresLineSaysWhatWasFoundOnBothSides() throws Exception {
        double[] ms = new double[32];
        Arrays.fill(ms, 0, 16, 3.24);
        Arrays.fill(ms, 16, 32, 15.68);
        ReferenceSet measured = ReferenceSet.read(RefFixtures.measured(tmp.resolve("m.json"), 10.0, null));
        String line = UnmixImagesDialog.exposureLine(new ImageExposures(ms, ImageExposures.SOURCE_IM3), measured);
        assertEquals(
                "Image: 3.24-15.68 ms per channel (from the .im3 file). Reference set: recorded for 1 of 2 "
                        + "components; none for mCherry.",
                line);
        ReferenceSet curves = ReferenceSet.read(RefFixtures.egfpMcherry(tmp.resolve("c.json")));
        assertEquals(
                "Image: not known (the file records no exposure times). Reference set: 2 exposure-free curves.",
                UnmixImagesDialog.exposureLine(ImageExposures.unknown("the file records no exposure times"), curves));
        Arrays.fill(ms, 40);
        assertTrue(UnmixImagesDialog.exposureLine(new ImageExposures(ms, ImageExposures.SOURCE_METADATA), curves)
                .startsWith("Image: 40 ms in every channel (entered for this image)."));
    }

    @Test
    void theOffsetRowSaysWhyRunIsOff() {
        assertNull(UnmixImagesDialog.offsetProblem(UnmixImagesDialog.OFFSET_NONE, "", null, 3, false));
        assertEquals(
                "choose the class of the background annotations for the offset.",
                UnmixImagesDialog.offsetProblem(UnmixImagesDialog.OFFSET_CLASS, "", null, 3, false));
        assertEquals(
                "this image has no area annotation of class Glass for the offset; draw one on background.",
                UnmixImagesDialog.offsetProblem(UnmixImagesDialog.OFFSET_CLASS, "", "Glass", 3, false));
        assertNull(UnmixImagesDialog.offsetProblem(UnmixImagesDialog.OFFSET_CLASS, "", "Glass", 3, true));
        assertEquals(
                "type one offset value per channel (3 channels; 2 given).",
                UnmixImagesDialog.offsetProblem(UnmixImagesDialog.OFFSET_TYPED, "10, 20", null, 3, false));
        assertEquals(
                "the offset must be numbers separated by commas.",
                UnmixImagesDialog.offsetProblem(UnmixImagesDialog.OFFSET_TYPED, "10, x, 3", null, 3, false));
        assertNull(UnmixImagesDialog.offsetProblem(UnmixImagesDialog.OFFSET_TYPED, "10, 20, 30", null, 3, false));
        assertNull(
                UnmixImagesDialog.offsetProblem(UnmixImagesDialog.OFFSET_TYPED, "10, 20", null, -1, false),
                "project mode: the count is checked per image when the run starts");
    }

    @Test
    void theOffsetChoiceBecomesTheSameOptionsForRunAndLinearChannels() {
        assertEquals(
                java.util.Map.of("offsetClass", "Glass"),
                UnmixImagesDialog.inputOptions(UnmixImagesDialog.OFFSET_CLASS, "Glass", ""));
        assertEquals(
                java.util.Map.of("offset", "10, 20"),
                UnmixImagesDialog.inputOptions(UnmixImagesDialog.OFFSET_TYPED, null, "10, 20"));
        assertTrue(UnmixImagesDialog.inputOptions("None", null, "10").isEmpty());
    }
}
