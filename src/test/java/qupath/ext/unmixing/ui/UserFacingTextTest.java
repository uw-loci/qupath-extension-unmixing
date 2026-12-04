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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import qupath.ext.unmixing.analysis.UnmixOutcome;

/** Texts in the windows that say what the extension does and what its output is. */
class UserFacingTextTest {

    private static UnmixOutcome complete(List<String> channels) {
        return new UnmixOutcome(
                "complete",
                "20261204-000000-abcdef",
                "scan.tif",
                "scan.tif [unmixed: luca4]",
                "7",
                "/p/unmixing/images/scan.ome.tif",
                channels,
                "/p/unmixing/runs/20261204-000000-abcdef",
                "4 tiles, relative residual 0.25",
                List.of(),
                4,
                1.0);
    }

    @Test
    void theOkLineNamesTheOutputChannels() {
        String line =
                UnmixProgressWindow.resultLine(complete(List.of("DAPI", "CK", "CD68", "Autofluorescence", "Residual")));
        assertEquals(
                "[OK]   scan.tif -> scan.tif [unmixed: luca4]: channels DAPI, CK, CD68, Autofluorescence, "
                        + "Residual (32-bit abundances)",
                line);
    }

    @Test
    void theOkLineOfAMeasurementsRunKeepsItsMessage() {
        UnmixOutcome o = new UnmixOutcome(
                "complete",
                "r",
                "scan.tif",
                null,
                null,
                null,
                List.of(),
                "/r",
                "2 annotations measured",
                List.of(),
                0,
                1.0);
        assertEquals("[OK]   scan.tif: 2 annotations measured", UnmixProgressWindow.resultLine(o));
    }

    @Test
    void theReferenceLineSaysWhatTheOutputWillHold() {
        List<String> names = List.of("DAPI", "CK", "CD68", "Autofluorescence");
        assertEquals(
                "4 components: DAPI, CK, CD68, Autofluorescence; 5 channels. The new image gets 5 channels: "
                        + "the 4 components, then Residual.",
                UnmixImagesDialog.referenceSummary(names, 5, true, true));
        assertEquals(
                "4 components: DAPI, CK, CD68, Autofluorescence; 5 channels. The new image gets 4 channels, "
                        + "one per component.",
                UnmixImagesDialog.referenceSummary(names, 5, false, true));
        assertEquals(
                "4 components: DAPI, CK, CD68, Autofluorescence; 5 channels. Each annotation gets the mean "
                        + "abundance of each component.",
                UnmixImagesDialog.referenceSummary(names, 5, true, false));
    }

    @Test
    void normalizationHelpDoesNotClaimL2IsComparableBetweenComponents() {
        assertTrue(UnmixImagesDialog.normHelp("L1").contains("where the fit is good"));
        String l2 = UnmixImagesDialog.normHelp("L2");
        assertFalse(l2.contains("Comparable between components"), l2);
        assertTrue(l2.contains("use L1"), l2);
    }

    @Test
    void annotationHelpWarnsAboutMultiplexedSections() {
        assertTrue(ReferenceSpectraWindow.ANNOTATION_HELP.contains("single-stain control slides"));
        assertTrue(ReferenceSpectraWindow.ANNOTATION_HELP.contains("too bright"));
    }

    @Test
    void allWithClassFollowsTheClassesOfTheNewImage() {
        java.util.TreeSet<String> og = new java.util.TreeSet<>(List.of("Oregon Green 488"));
        assertEquals("Oregon Green 488", ReferenceSpectraWindow.classToShow("DAPI", og));
        assertEquals(
                "DAPI", ReferenceSpectraWindow.classToShow("DAPI", new java.util.TreeSet<>(List.of("CK", "DAPI"))));
        assertEquals("CK", ReferenceSpectraWindow.classToShow(null, new java.util.TreeSet<>(List.of("CK", "DAPI"))));
        assertEquals("DAPI", ReferenceSpectraWindow.classToShow("DAPI", new java.util.TreeSet<>()));
    }

    @Test
    void curvesForThisImageAreForSpectralDetectors() {
        assertTrue(ReferenceSpectraWindow.CURVES_IMAGE_TIP.contains("filter channels"));
    }
}
