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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

class UnmixingSettingsTest {

    @Test
    void defaultsAreL1RmsAndZeroForUnfitPixels() {
        UnmixingSettings s = UnmixingSettings.defaults();
        assertEquals("L1", s.normalization());
        assertEquals("rms", s.residual());
        assertEquals("zero", s.nanPolicy());
        assertEquals("image", s.region());
        assertEquals("image", s.output());
        assertEquals("update", s.existing());
        assertEquals(UnmixingSettings.DEFAULT_NAME, s.name());
        assertTrue(s.copyAnnotations());
        assertEquals("script", s.trigger());
    }

    @Test
    void anUnknownKeyIsAnError() {
        var e = assertThrows(
                IllegalArgumentException.class, () -> UnmixingSettings.fromOptions(Map.of("normalisation", "L2")));
        assertTrue(e.getMessage().contains("normalisation"), e.getMessage());
    }

    @Test
    void anUnknownValueIsAnError() {
        assertThrows(IllegalArgumentException.class, () -> UnmixingSettings.fromOptions(Map.of("residual", "max")));
        assertThrows(IllegalArgumentException.class, () -> UnmixingSettings.fromOptions(Map.of("workers", 1.5)));
        assertThrows(
                IllegalArgumentException.class, () -> UnmixingSettings.fromOptions(Map.of("copyAnnotations", "yes")));
    }

    @Test
    void measurementsNeedTheAnnotationRegion() {
        assertThrows(
                IllegalArgumentException.class, () -> UnmixingSettings.fromOptions(Map.of("output", "measurements")));
        var s = UnmixingSettings.fromOptions(Map.of("output", "measurements", "region", "annotations"));
        assertEquals("measurements", s.output());
    }

    @Test
    void valuesAreCaseInsensitiveAndRoundTrip() {
        var s = UnmixingSettings.fromOptions(
                Map.of("normalization", "l2", "residual", "NONE", "workers", "3", "copyAnnotations", "false"));
        assertEquals("L2", s.normalization());
        assertFalse(s.hasResidual());
        assertEquals("rms", s.pythonResidual());
        assertEquals(3, s.workers());
        assertEquals(s, UnmixingSettings.fromOptions(s.toOptions()));
        assertEquals(
                "none",
                UnmixingSettings.fromOptions(Map.of("normalization", "None")).normalization());
    }

    @Test
    void nameTokensAreFilledIn() {
        var s = UnmixingSettings.defaults();
        assertEquals("img.tif [unmixed: refs]", s.outputName("img.tif", "refs", "2026-12-02"));
        var d = UnmixingSettings.fromOptions(Map.of("name", "{image} - {date}"));
        assertEquals("a - 2026-12-02", d.outputName("a", "r", "2026-12-02"));
    }

    @Test
    void solverMatchesTheInitScript() {
        assertEquals("auto", UnmixingSettings.solverFor(6));
        assertEquals("nnls", UnmixingSettings.solverFor(7));
    }
}
