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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import qupath.ext.unmixing.run.ScriptTemplates;

class UnmixingSettingsInputsTest {

    @Test
    void theDefaultsAddNoKeysSoOldScriptsAndHashesStayTheSame() {
        Map<String, Object> o = UnmixingSettings.defaults().toOptions();
        assertFalse(o.containsKey("exposures"));
        assertFalse(o.containsKey("offset"));
        assertFalse(o.containsKey("offsetClass"));
        assertEquals("file", UnmixingSettings.defaults().exposures());
        assertNull(UnmixingSettings.defaults().offsetValues());
    }

    @Test
    void theOptionsSurviveTheGeneratedScriptsRoundTrip() {
        UnmixingSettings s = UnmixingSettings.fromOptions(
                Map.of("exposures", List.of(3.24, 15.683391571044922), "offset", List.of(18, 50.5)));
        String literal = ScriptTemplates.groovyMap(s.toOptions());
        assertEquals(List.of(18.0, 50.5), s.toOptions().get("offset"));
        org.junit.jupiter.api.Assertions.assertTrue(literal.contains("offset: ['18.0', '50.5']"), literal);
        org.junit.jupiter.api.Assertions.assertTrue(literal.contains("exposures: '3.24,15.683391571044922'"), literal);
        // The generated script holds the list as strings; parse it back as the script passes it.
        Map<String, Object> back = new java.util.LinkedHashMap<>(s.toOptions());
        back.put(
                "offset",
                ((List<?>) back.get("offset")).stream().map(String::valueOf).toList());
        UnmixingSettings again = UnmixingSettings.fromOptions(back);
        assertEquals(s, again, literal);
        assertEquals("3.24,15.683391571044922", again.exposures());
        assertArrayEquals(new double[] {18, 50.5}, again.offsetValues());
        assertEquals(
                "Background",
                UnmixingSettings.fromOptions(Map.of("offsetClass", "Background"))
                        .offsetClass());
    }

    @Test
    void badValuesAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> UnmixingSettings.fromOptions(Map.of("exposures", "auto")));
        assertThrows(IllegalArgumentException.class, () -> UnmixingSettings.fromOptions(Map.of("exposures", "1, 0")));
        assertThrows(
                IllegalArgumentException.class,
                () -> UnmixingSettings.fromOptions(Map.of("offset", List.of(1, 2), "offsetClass", "Background")));
        assertEquals(
                "ignore",
                UnmixingSettings.fromOptions(Map.of("exposures", "IGNORE")).exposures());
    }
}
