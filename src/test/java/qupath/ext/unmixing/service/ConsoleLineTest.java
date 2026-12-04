/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Line shapes copied from a QuPath log of Appose 0.12.0 debug output (2026-12-01). */
class ConsoleLineTest {

    @Test
    void taggedRequestAndResponseEnvelopesAreDropped() {
        assertNull(ApposeUnmixingService.consoleLine("[SERVICE-2] {\"task\":\"7c92d8c7\",\"requestType\":\"EXECUTE\","
                + "\"inputs\":{},\"script\":\"import os\\n\",\"queue\":null}"));
        assertNull(
                ApposeUnmixingService.consoleLine("[SERVICE-2] {\"task\":\"7c92d8c7\",\"responseType\":\"LAUNCH\"}"));
        assertNull(ApposeUnmixingService.consoleLine(
                "{\"outputs\":{\"pid\":1},\"task\":\"x\",\"responseType\":\"COMPLETION\"}"));
    }

    @Test
    void pythonStderrIsKeptWithoutTheApposeTag() {
        assertEquals(
                "2026-12-01 12:40:30,830 - unmixing.appose - INFO - LUMIC 0.1.0 loaded (numpy 2.5.5)",
                ApposeUnmixingService.consoleLine("[WORKER-2] 2026-12-01 12:40:30,830 - unmixing.appose - INFO - "
                        + "LUMIC 0.1.0 loaded (numpy 2.5.5)"));
        assertEquals("plain line", ApposeUnmixingService.consoleLine("plain line"));
    }

    @Test
    void longLinesAreCut() {
        String line = ApposeUnmixingService.consoleLine("[WORKER-1] " + "x".repeat(5000));
        assertTrue(line.endsWith("... [truncated]"));
        assertEquals(2000 + "... [truncated]".length(), line.length());
    }

    @Test
    void nullIsDropped() {
        assertNull(ApposeUnmixingService.consoleLine(null));
    }

    @Test
    void apposeLifecycleNoticesSayPythonProcess() {
        assertEquals("<Python process stdout closed>", ApposeUnmixingService.consoleLine("<worker stdout closed>"));
        assertEquals(
                "<Python process termination detected>",
                ApposeUnmixingService.consoleLine("<worker process termination detected>"));
    }

    @Test
    void logLinesAreAsciiOnly() {
        // pixi's install line, logged on every start before this was fixed.
        assertEquals(
                "[OK] The default environment has been installed.",
                ApposeUnmixingService.asciiLogLine("\u2714 The default environment has been installed."));
        assertEquals(
                "[FAIL] x -> y ... 5 um", ApposeUnmixingService.asciiLogLine("\u2718 x \u2192 y \u2026 5 \u00b5m"));
        assertEquals("Gr?n", ApposeUnmixingService.asciiLogLine("Gr\u00fcn"));
        assertEquals("plain", ApposeUnmixingService.asciiLogLine("plain"));
        assertNull(ApposeUnmixingService.asciiLogLine(null));
    }
}
