/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** What the About text and the Extension Manager description say the extension does. */
class LumicCreditsTest {

    @Test
    void aboutNamesWhatTheExtensionComputesItself() {
        String about = LumicCredits.ABOUT_TEXT;
        assertFalse(about.contains("only moves"), about);
        for (String part : new String[] {
            "annotation spectra",
            "data",
            "residual channel",
            "GPU solver",
            "Richardson-Lucy",
            "doi:10.1038/s41566-025-01745-7"
        }) {
            assertTrue(about.contains(part), part + " missing from: " + about);
        }
    }

    @Test
    void descriptionCoversLambdaStacksAndFilterChannels() {
        String d = new UnmixingExtension().getDescription();
        assertTrue(d.contains("lambda stacks"), d);
        assertTrue(d.contains("crosstalk correction"), d);
    }
}
