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

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CurveEndsTest {

    @TempDir
    Path dir;

    private Path csv(String body) throws Exception {
        Path p = dir.resolve("c_emission.csv");
        Files.writeString(p, "wavelength_nm,relative_emission\n" + body);
        return p;
    }

    @Test
    void aCurveStartingHighInsideTheDetectorIsFlagged() throws Exception {
        // Shaped like FPbase's Opal 620 (spectrum 6190): starts at 590 nm at about 25 % of its peak.
        Path p = csv("590,0.25\n600,0.6\n620,1.0\n660,0.3\n700,0.01\n");
        String w = CurveEnds.warning("Opal 620", p, 415, 689);
        assertTrue(w != null && w.contains("starts at 590 nm at 25 %"), w);
    }

    @Test
    void aCompleteCurveIsNotFlagged() throws Exception {
        assertNull(CurveEnds.warning("EGFP", csv("450,0.0\n510,1.0\n600,0.02\n"), 415, 689));
    }

    @Test
    void aCutOutsideTheDetectorDoesNotMatter() throws Exception {
        assertNull(CurveEnds.warning("Opal 620", csv("590,0.25\n620,1.0\n700,0.01\n"), 600, 689));
    }

    @Test
    void aCurveEndingHighIsFlagged() throws Exception {
        String w = CurveEnds.warning("X", csv("500,0.0\n600,1.0\n650,0.5\n"), 415, 689);
        assertTrue(w != null && w.contains("ends at 650 nm at 50 %"), w);
    }
}
