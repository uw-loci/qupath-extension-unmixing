/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.run;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RunLogTest {

    @TempDir
    Path tmp;

    @Test
    void recordsEventsAndPythonLinesOnlyWhileOpen() throws IOException {
        UnmixingPaths paths = UnmixingPaths.forProjectFolder(tmp);
        String id = "20261201-142233-3fa9c1";
        RunLog.forwardPython("before the run");
        RunLog log = RunLog.open(paths, id, RunRecord.KIND_UNMIX);
        log.event("Image %d of %d", 1, 2);
        RunLog.forwardPython("[Unmixing Python w1] Unmixed 8000 pixels");
        log.close(RunRecord.STATUS_COMPLETE, 2, "refs.json");
        RunLog.forwardPython("after the run");

        List<String> lines = Files.readAllLines(paths.runLog(id), StandardCharsets.UTF_8);
        assertEquals(4, lines.size(), String.join("\n", lines));
        assertTrue(lines.get(0).endsWith("Run " + id + " (unmix) started"), lines.get(0));
        assertTrue(lines.get(1).endsWith("Image 1 of 2"));
        assertTrue(lines.get(2).endsWith("[python] [Unmixing Python w1] Unmixed 8000 pixels"));
        assertTrue(lines.get(3).endsWith("finished: complete"));
        assertFalse(String.join("\n", lines).contains("before the run"));
        assertFalse(String.join("\n", lines).contains("after the run"));
    }

    @Test
    void indexGetsAHeaderAndOneCleanLinePerRun() throws IOException {
        UnmixingPaths paths = UnmixingPaths.forProjectFolder(tmp);
        RunLog.open(paths, "20261201-142233-3fa9c1", RunRecord.KIND_UNMIX)
                .close(RunRecord.STATUS_PARTIAL, 3, "my\trefs\n.json");
        try (RunLog second = RunLog.open(paths, "20261201-150000-000001", RunRecord.KIND_UNMIX)) {
            second.event("nothing");
        }

        List<String> raw = Files.readAllLines(paths.indexTsv(), StandardCharsets.UTF_8);
        assertEquals(RunLog.INDEX_HEADER, raw.get(0));
        assertEquals(3, raw.size());
        List<String[]> rows = RunLog.readIndex(paths);
        assertEquals(2, rows.size());
        assertEquals(7, rows.get(0).length);
        assertArrayEquals(
                new String[] {"20261201-142233-3fa9c1", "unmix", "partial", "3", "my refs .json"},
                new String[] {rows.get(0)[0], rows.get(0)[1], rows.get(0)[4], rows.get(0)[5], rows.get(0)[6]});
        assertEquals("failed", rows.get(1)[4], "closed without a status counts as failed");
        assertEquals(0, RunLog.openCount());
    }

    @Test
    void readIndexOfANewProjectIsEmpty() throws IOException {
        assertEquals(List.of(), RunLog.readIndex(UnmixingPaths.forProjectFolder(tmp)));
    }
}
