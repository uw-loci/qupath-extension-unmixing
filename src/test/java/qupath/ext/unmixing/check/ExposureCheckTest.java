/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import qupath.ext.unmixing.inputs.ImageExposures;
import qupath.ext.unmixing.inputs.RefFixtures;
import qupath.ext.unmixing.spectra.ReferenceSet;

class ExposureCheckTest {

    @TempDir
    Path tmp;

    static ImageExposures all(double ms) {
        double[] v = new double[32];
        Arrays.fill(v, ms);
        return new ImageExposures(v, ImageExposures.SOURCE_OPTION);
    }

    static ImageExposures twoLevels(double a, double b) {
        double[] v = new double[32];
        Arrays.fill(v, 0, 16, a);
        Arrays.fill(v, 16, 32, b);
        return new ImageExposures(v, ImageExposures.SOURCE_IM3);
    }

    @Test
    void referencesAtOtherExposuresAreRescaledWithANoteThatSaysByHowMuch() throws Exception {
        ReferenceSet refs = ReferenceSet.read(RefFixtures.egfpMcherry(tmp.resolve("r.json"), 10.0, 20.0));
        List<PreflightReport.Row> rows = ExposureCheck.rows("core", all(40), refs);
        assertEquals(1, rows.size(), rows.toString());
        assertEquals("I10", rows.get(0).code());
        assertEquals(PreflightReport.Severity.INFO, rows.get(0).severity(), "a rescaling that was applied is a note");
        assertTrue(
                rows.get(0).message().contains("EGFP x4, mCherry x2"),
                rows.get(0).message());
    }

    @Test
    void equalExposuresOrNothingKnownGivesNoRow() throws Exception {
        ReferenceSet same = ReferenceSet.read(RefFixtures.egfpMcherry(tmp.resolve("s.json"), 40.0, 40.0));
        assertEquals(List.of(), ExposureCheck.rows("core", all(40), same));
        ReferenceSet old = ReferenceSet.read(RefFixtures.egfpMcherry(tmp.resolve("o.json")));
        assertEquals(List.of(), ExposureCheck.rows("core", ImageExposures.unknown("no file"), old));
        assertEquals(List.of(), ExposureCheck.rows("core", all(40), old), "one exposure for every channel: no harm");
        assertEquals(List.of(), ExposureCheck.rows("core", null, old), "exposures not read: no row");
    }

    @Test
    void separateImageExposuresWithReferencesOfUnknownExposureWarn() throws Exception {
        ReferenceSet partly = ReferenceSet.read(RefFixtures.measured(tmp.resolve("p.json"), 10.0, null));
        List<PreflightReport.Row> rows = ExposureCheck.rows("core", twoLevels(3.24, 15.7), partly);
        assertEquals(1, rows.size(), rows.toString());
        assertEquals("W11", rows.get(0).code());
        assertTrue(
                rows.get(0).message().contains("references for mCherry have no recorded exposures"),
                rows.get(0).message());
        assertTrue(rows.get(0).message().contains("3.24-15.7 ms"), rows.get(0).message());
    }

    @Test
    void referencesWithSeparateExposuresAndAnImageOfUnknownExposureWarn() throws Exception {
        ReferenceSet refs = ReferenceSet.read(RefFixtures.egfpMcherry(tmp.resolve("q.json"), 10.0, 20.0));
        List<PreflightReport.Row> rows = ExposureCheck.rows("core", ImageExposures.unknown("no file"), refs);
        assertEquals(1, rows.size(), rows.toString());
        assertEquals("W11", rows.get(0).code());
        assertTrue(
                rows.get(0).message().contains("this image's exposures are unknown: no file"),
                rows.get(0).message());
    }

    @Test
    void libraryCurvesAreExposureFreeAndFollowTheImagesExposures() throws Exception {
        // The fixture's rows are LUMIC bundled curves without recorded exposures: exposure-free.
        ReferenceSet curves = ReferenceSet.read(RefFixtures.egfpMcherry(tmp.resolve("c.json")));
        List<PreflightReport.Row> rows = ExposureCheck.rows("core", twoLevels(3.24, 15.7), curves);
        assertEquals(1, rows.size(), rows.toString());
        assertEquals("I10", rows.get(0).code());
        assertTrue(rows.get(0).message().contains("exposure-free"), rows.get(0).message());
    }
}
