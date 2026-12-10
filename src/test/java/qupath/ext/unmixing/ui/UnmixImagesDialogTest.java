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
import org.junit.jupiter.api.Test;

class UnmixImagesDialogTest {

    @Test
    void previewIsOffWithoutAProjectLikeRunAndCreateScript() {
        assertEquals(
                "open a project first.",
                UnmixImagesDialog.previewBlocker(false, false, true, true, null, 4, 4, 0),
                "a reference file given by path, an image, no project");
        assertNull(UnmixImagesDialog.previewBlocker(true, false, true, true, null, 4, 4, 0));
        assertEquals(
                "the reference set does not have this image's channels.",
                UnmixImagesDialog.previewBlocker(true, false, true, true, null, 4, 3, 0));
    }

    @Test
    void linearChannelsAreOffForMoreComponentsThanChannelsWithTheReason() {
        assertNull(UnmixImagesDialog.linearBlocker(true, false, true, true, true, null, 5, 5, 5));
        String why = UnmixImagesDialog.linearBlocker(true, false, true, true, true, null, 8, 5, 5);
        assertTrue(why.contains("8 components") && why.contains("5 channels") && why.contains("Run"), why);
        assertEquals(
                "open a project first.",
                UnmixImagesDialog.linearBlocker(false, false, true, true, true, null, 3, 32, 32));
        assertEquals(
                "the open image is not in the project.",
                UnmixImagesDialog.linearBlocker(true, false, true, false, true, null, 3, 32, 32));
        assertTrue(UnmixImagesDialog.linearBlocker(true, true, true, true, true, null, 3, 32, 32)
                .contains("current image"));
    }

    @Test
    void theRememberedSetNameIsNotResolvedWithoutAProject() {
        String abs = Path.of("/data/refs/set.json").toAbsolutePath().toString();
        // No project: a remembered set name would be looked up in QuPath's working folder.
        assertNull(UnmixImagesDialog.setToShow(null, "shared_set", false, false));
        // A file chosen with Browse... (absolute) still works without a project.
        assertEquals(abs, UnmixImagesDialog.setToShow(abs, "shared_set", false, false));
        assertEquals(abs, UnmixImagesDialog.setToShow(null, abs, false, false));
        // With a project the remembered name applies.
        assertEquals("shared_set", UnmixImagesDialog.setToShow(null, "shared_set", true, false));
        assertEquals("mine", UnmixImagesDialog.setToShow("mine", "shared_set", true, false));
        // Opening a project drops the file chosen while there was none, for the remembered set.
        assertEquals("shared_set", UnmixImagesDialog.setToShow(abs, "shared_set", true, true));
    }
}
