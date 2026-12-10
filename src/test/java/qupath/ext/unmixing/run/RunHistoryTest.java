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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RunHistoryTest {

    @TempDir
    Path tmp;

    private UnmixingPaths paths;

    private static final String COMPLETE = "20261201-090000-aaaaa1";
    private static final String PARTIAL = "20261201-100000-aaaaa2";
    private static final String CANCELED = "20261201-110000-aaaaa3";
    private static final String FAILED = "20261201-120000-aaaaa4";
    private static final String BROKEN = "20261201-130000-aaaaa5";
    private static final String NEWER = "20261201-140000-aaaaa6";
    private static final String MISSING = "20261201-150000-aaaaa7";

    @BeforeEach
    void setUp() throws IOException {
        paths = UnmixingPaths.forProjectFolder(tmp);
        writeRun(COMPLETE, RunRecord.STATUS_COMPLETE, "L1", image("a.tif", "id-a", "complete", "a [unmixed]"));
        writeRun(
                PARTIAL,
                RunRecord.STATUS_PARTIAL,
                "none",
                image("a.tif", "id-a", "complete", "a [unmixed]"),
                image("b.tif", "id-b", "complete", "b [unmixed]"),
                image("c.tif", "id-c", "skipped", null));
        writeRun(CANCELED, RunRecord.STATUS_CANCELED, "L1", image("b.tif", "id-b", "canceled", null));
        writeRun(
                FAILED,
                RunRecord.STATUS_FAILED,
                "L2",
                image("c.tif", "id-c", "failed", null),
                image("b.tif", "id-b", "failed", null));
        // A run.json that is not JSON.
        logOnly(BROKEN, RunRecord.STATUS_COMPLETE);
        Files.writeString(paths.runJson(BROKEN), "{ not json", StandardCharsets.UTF_8);
        // A record from a newer extension.
        writeRun(NEWER, RunRecord.STATUS_COMPLETE, "L1", image("a.tif", "id-a", "complete", "a [unmixed]"));
        String json = Files.readString(paths.runJson(NEWER), StandardCharsets.UTF_8)
                .replace("\"schema_version\": 1", "\"schema_version\": 99");
        Files.writeString(paths.runJson(NEWER), json, StandardCharsets.UTF_8);
        // An index line whose run folder lost its run.json.
        logOnly(MISSING, RunRecord.STATUS_COMPLETE);
    }

    private static RunRecord.ImageResult image(String name, String id, String status, String outputName) {
        RunRecord.ImageResult im = new RunRecord.ImageResult();
        im.sourceName = name;
        im.sourceEntryId = id;
        im.status = status;
        im.outputEntryName = outputName;
        im.outputEntryId = outputName == null ? null : "out-" + id;
        return im;
    }

    private void writeRun(String id, String status, String norm, RunRecord.ImageResult... images) throws IOException {
        RunRecord r = RunRecord.start(id, RunRecord.KIND_UNMIX, RunRecord.TRIGGER_DIALOG);
        r.software.lumic = "0.1.0";
        r.references = new RunRecord.References();
        r.references.name = "refs_" + norm;
        r.references.file = "unmixing/references/refs_" + norm + ".json";
        r.references.nComponents = 2;
        r.references.nChannels = 32;
        r.references.copy = "unmixing/runs/" + id + "/references.json";
        r.settings = new RunRecord.Settings();
        r.settings.normalization = norm;
        r.images.addAll(List.of(images));
        r.finish(status);
        r.write(paths);
        Files.writeString(paths.runReferencesCopy(id), "{}", StandardCharsets.UTF_8);
        Files.writeString(paths.rerunScript(id), "// rerun", StandardCharsets.UTF_8);
        logOnly(id, status);
    }

    /** Writes the run's index line with a start time taken from its ID. */
    private void logOnly(String id, String status) throws IOException {
        RunLog.open(paths, id, RunRecord.KIND_UNMIX).close(status, 1, "refs");
    }

    private Map<String, RunHistory.Row> byId() throws IOException {
        return RunHistory.read(paths).stream().collect(Collectors.toMap(RunHistory.Row::runId, r -> r));
    }

    @Test
    void everyIndexedRunIsListedNewestFirst() throws IOException {
        List<RunHistory.Row> rows = RunHistory.read(paths);
        assertEquals(
                List.of(MISSING, NEWER, BROKEN, FAILED, CANCELED, PARTIAL, COMPLETE),
                rows.stream().map(RunHistory.Row::runId).toList());
    }

    @Test
    void outcomesAreWords() throws IOException {
        Map<String, RunHistory.Row> rows = byId();
        assertEquals("Finished", rows.get(COMPLETE).outcome());
        assertEquals("Partial", rows.get(PARTIAL).outcome());
        assertEquals("Stopped", rows.get(CANCELED).outcome());
        assertEquals("Failed", rows.get(FAILED).outcome());
    }

    @Test
    void imagesWithSaturatedPixelsAreCountedInTheImagesColumnAndTheDetails() throws IOException {
        RunRecord.ImageResult hot = image("hot.tif", "11", RunRecord.STATUS_COMPLETE, "hot (unmixed)");
        hot.saturation = new RunRecord.Saturation();
        hot.saturation.warning = "WARNING: hot.tif has saturated pixels (value 255, the largest UINT8 value)";
        RunRecord.ImageResult cool = image("cool.tif", "12", RunRecord.STATUS_COMPLETE, "cool (unmixed)");
        cool.saturation = new RunRecord.Saturation();
        cool.saturation.value = "255, the largest UINT8 value";
        cool.saturation.processedPixels = 1000;
        writeRun("20261210-120000-aaaaaa", RunRecord.STATUS_COMPLETE, "L1", hot, cool);

        RunHistory.Row row = byId().get("20261210-120000-aaaaaa");

        assertEquals("2 ok, 1 saturated", row.images());
        assertTrue(row.details().contains(hot.saturation.warning), row.details());
        assertTrue(
                row.details()
                        .contains("Saturation: no saturated pixels (value 255, the largest UINT8 value) in any channel"
                                + " of the 1,000 pixels processed."),
                row.details());
    }

    @Test
    void aPreviewWithSaturatedPixelsSaysSoInTheImagesColumn() throws IOException {
        RunRecord r = RunRecord.start("20261210-130000-bbbbbb", RunRecord.KIND_PREVIEW, RunRecord.TRIGGER_DIALOG);
        r.build = new RunRecord.Build();
        r.build.imageName = "hot.tif";
        r.build.saturation = new RunRecord.Saturation();
        r.build.saturation.warning = "WARNING: This region has saturated pixels";
        r.finish(RunRecord.STATUS_COMPLETE);
        r.write(paths);
        logOnly("20261210-130000-bbbbbb", RunRecord.STATUS_COMPLETE);

        assertEquals("1 read, saturated", byId().get("20261210-130000-bbbbbb").images());
    }

    @Test
    void columnsComeFromTheRecord() throws IOException {
        RunHistory.Row p = byId().get(PARTIAL);
        assertEquals("2 ok, 1 skipped", p.images());
        assertEquals("refs_none", p.referenceSet());
        assertEquals("2", p.components());
        assertEquals("none", p.normalization());
        assertEquals("0.1.0", p.lumic());
        assertTrue(p.readable());
        assertTrue(p.details().contains("Spectral unmixing run " + PARTIAL), p.details());
        assertEquals(paths.runReferencesCopy(PARTIAL), p.referencesFile());
        assertEquals(paths.rerunScript(PARTIAL), p.rerunScript());
        assertEquals("2 failed", byId().get(FAILED).images());
        assertEquals("1 stopped", byId().get(CANCELED).images());
    }

    @Test
    void brokenNewerAndMissingRecordsAreUnreadableRowsWithTheReason() throws IOException {
        Map<String, RunHistory.Row> rows = byId();
        for (String id : List.of(BROKEN, NEWER, MISSING)) {
            RunHistory.Row r = rows.get(id);
            assertNotNull(r, id);
            assertFalse(r.readable(), id);
            assertEquals("Unreadable", r.outcome(), id);
            assertNull(r.referencesFile(), id);
        }
        assertTrue(
                rows.get(BROKEN).details().contains("not valid JSON"),
                rows.get(BROKEN).details());
        assertTrue(rows.get(NEWER).details().contains("newer"), rows.get(NEWER).details());
        assertTrue(
                rows.get(MISSING).details().contains("run.json"),
                rows.get(MISSING).details());
        // The index still gives the start time and the reference set.
        assertFalse(rows.get(MISSING).started().isBlank());
        assertEquals("refs", rows.get(MISSING).referenceSet());
    }

    @Test
    void noRunsFolderGivesNoRows() throws IOException {
        assertTrue(RunHistory.read(UnmixingPaths.forProjectFolder(tmp.resolve("empty")))
                .isEmpty());
    }

    @Test
    void textFilterMatchesAnyColumnIgnoringCase() throws IOException {
        List<RunHistory.Row> rows = RunHistory.read(paths);
        assertEquals(
                List.of(PARTIAL),
                RunHistory.filter(rows, "REFS_NONE", null, null).stream()
                        .map(RunHistory.Row::runId)
                        .toList());
        assertEquals(
                List.of(CANCELED),
                RunHistory.filter(rows, "stopped", null, null).stream()
                        .map(RunHistory.Row::runId)
                        .toList());
        assertEquals(rows.size(), RunHistory.filter(rows, "  ", null, null).size());
    }

    @Test
    void imageFilterMatchesSourceIdOutputIdOrOutputName() throws IOException {
        List<RunHistory.Row> rows = RunHistory.read(paths);
        assertEquals(List.of(FAILED, PARTIAL), ids(RunHistory.filter(rows, null, "id-c", "c.tif")));
        assertEquals(List.of(PARTIAL), ids(RunHistory.filter(rows, null, "out-id-b", "nothing")));
        assertEquals(List.of(PARTIAL), ids(RunHistory.filter(rows, null, "nothing", "b [unmixed]")));
        assertTrue(RunHistory.filter(rows, null, "nothing", "nothing").isEmpty());
        assertEquals(List.of(), ids(RunHistory.filter(rows, "stopped", "id-a", "a.tif")));
    }

    @Test
    void theImageFilterKeepsReferenceBuildsAndPreviewsOfThatImage() throws IOException {
        String measure = "20261201-160000-aaaaa8";
        RunRecord r = RunRecord.start(measure, RunRecord.KIND_REFERENCES_FROM_ANNOTATIONS, RunRecord.TRIGGER_DIALOG);
        r.build = new RunRecord.Build();
        r.build.imageName = "c.tif";
        r.build.imageEntryId = "id-c";
        r.finish(RunRecord.STATUS_COMPLETE);
        r.write(paths);
        RunLog.open(paths, measure, RunRecord.KIND_REFERENCES_FROM_ANNOTATIONS).close(RunRecord.STATUS_COMPLETE, 1, "");
        List<RunHistory.Row> rows = RunHistory.read(paths);
        assertEquals(List.of(measure, FAILED, PARTIAL), ids(RunHistory.filter(rows, null, "id-c", "c.tif")));
        assertEquals("1 read", byId().get(measure).images());
    }

    @Test
    void olderRecordsWithoutASetNameShowTheFileName() {
        RunRecord.References refs = new RunRecord.References();
        refs.file = "unmixing/references/liver-4dyes.json";
        assertEquals("liver-4dyes", RunHistory.setName(refs));
        refs.file = "unmixing/runs/20261202-134332-b4827a/references.json";
        assertEquals(refs.file, RunHistory.setName(refs));
        refs.name = "liver-4dyes";
        assertEquals("liver-4dyes", RunHistory.setName(refs));
    }

    private static List<String> ids(List<RunHistory.Row> rows) {
        return rows.stream().map(RunHistory.Row::runId).toList();
    }
}
