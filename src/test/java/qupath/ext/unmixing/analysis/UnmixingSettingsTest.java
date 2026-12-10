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
    void richardsonLucyOptionsParseAndRoundTrip() {
        var s = UnmixingSettings.fromOptions(Map.of("solver", "RL", "rlIterations", 250, "rlTolerance", "1e-5"));
        assertTrue(s.richardsonLucy());
        assertEquals(250, s.rlIterations());
        assertEquals(1e-5, s.rlTolerance());
        assertEquals(s, UnmixingSettings.fromOptions(s.toOptions()));
        assertEquals(
                "at most 250 iterations per pixel, stopping when the abundances change by at most 0.00001 of their sum",
                s.rlStopText());
        assertEquals("rl(iterations=250,tolerance=0.00001)+gpu", s.runSolverLabel(4, true));
        var d = UnmixingSettings.fromOptions(Map.of("solver", "rl"));
        assertEquals(UnmixingSettings.RL_DEFAULT_ITERATIONS, d.rlIterations());
        assertEquals(UnmixingSettings.RL_DEFAULT_TOLERANCE, d.rlTolerance());
        assertEquals(
                "1000 iterations per pixel (no early stop)",
                UnmixingSettings.fromOptions(Map.of("solver", "rl", "rlTolerance", 0))
                        .rlStopText());
    }

    @Test
    void nnlsSettingsLeaveTheSolverKeysOutSoOldScriptsAndFingerprintsStay() {
        var s = UnmixingSettings.defaults();
        assertFalse(s.richardsonLucy());
        assertEquals("nnls", s.solver());
        assertFalse(s.toOptions().containsKey("solver"));
        assertFalse(s.toOptions().containsKey("rlIterations"));
        assertEquals("auto", s.runSolverLabel(6, false));
        assertEquals("nnls+gpu", s.runSolverLabel(7, true));
        assertNull(s.rlStopText());
    }

    @Test
    void badRichardsonLucyOptionsAreErrors() {
        assertThrows(IllegalArgumentException.class, () -> UnmixingSettings.fromOptions(Map.of("solver", "lsq")));
        assertThrows(IllegalArgumentException.class, () -> UnmixingSettings.fromOptions(Map.of("rlIterations", 100)));
        assertThrows(
                IllegalArgumentException.class,
                () -> UnmixingSettings.fromOptions(Map.of("solver", "rl", "rlIterations", 0)));
        assertThrows(
                IllegalArgumentException.class,
                () -> UnmixingSettings.fromOptions(Map.of("solver", "rl", "rlTolerance", 1.5)));
        assertThrows(
                IllegalArgumentException.class,
                () -> UnmixingSettings.fromOptions(Map.of("solver", "rl", "rlTolerance", "small")));
    }

    @Test
    void solverMatchesTheInitScript() {
        assertEquals("auto", UnmixingSettings.solverFor(6));
        assertEquals("nnls", UnmixingSettings.solverFor(7));
    }
}
