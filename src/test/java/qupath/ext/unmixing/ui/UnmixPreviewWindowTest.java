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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class UnmixPreviewWindowTest {

    @Test
    void aNearlyFlatResidualIsScaledToTheSignalNotStretched() {
        // The grad tester's case: residual 0.269-0.274 in image units, 0.01 % of the signal.
        float[] residual = new float[100];
        Arrays.fill(residual, 0, 50, 0.274f);
        Arrays.fill(residual, 50, 100, 0.269f);
        double relative = 1.0e-4;
        float signal = UnmixPreviewWindow.typicalSignal(residual, relative, false);
        assertEquals(2715, signal, 10);
        // Both halves land in the darkest 0.02 % of the gray scale, instead of black and white.
        assertTrue(0.274f / signal < 0.001f);
    }

    @Test
    void theRelativeResidualIsScaledToOne() {
        assertEquals(1f, UnmixPreviewWindow.typicalSignal(new float[] {0.1f, 0.2f}, 0.15, true));
    }

    @Test
    void noSignalGivesNoScale() {
        assertTrue(Float.isNaN(UnmixPreviewWindow.typicalSignal(new float[] {0f, 0f}, Double.NaN, false)));
        assertTrue(Float.isNaN(UnmixPreviewWindow.typicalSignal(new float[] {Float.NaN}, 0.5, false)));
    }

    @Test
    void valuesKeepAboutFourSignificantFigures() {
        assertEquals("43955", UnmixPreviewWindow.formatValue(43955.191).replaceAll("[^0-9]", ""));
        assertEquals("0.2742", UnmixPreviewWindow.formatValue(0.27421).replace(',', '.'));
        assertEquals("13.19", UnmixPreviewWindow.formatValue(13.186).replace(',', '.'));
    }
}
