/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.refs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReferenceWriterTest {

    @TempDir
    Path dir;

    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-02T12:00:00Z"), ZoneOffset.UTC);

    /** Stands in for save_references.py: copies a LUMIC-written fixture to the path it is given. */
    static final class CopyRunner implements ScriptRunner {
        final List<Map<String, Object>> calls = new ArrayList<>();
        String fail;

        @Override
        public JsonObject run(String script, Map<String, Object> inputs, java.util.function.BiConsumer<Long, Long> p)
                throws IOException {
            calls.add(new java.util.HashMap<>(inputs));
            Path out = Path.of((String) inputs.get("path"));
            if (fail != null) {
                Files.writeString(out, "partial");
                throw new IOException(fail);
            }
            try {
                Path src = Path.of(getClass()
                        .getResource("/qupath/ext/unmixing/spectra/egfp_mcherry_980_32ch.json")
                        .toURI());
                byte[] b = Files.readAllBytes(src);
                Files.write(out, b);
                JsonObject r = new JsonObject();
                r.addProperty("path", out.toString());
                r.addProperty(
                        "sha256",
                        HexFormat.of()
                                .formatHex(MessageDigest.getInstance("SHA-256").digest(b)));
                return r;
            } catch (Exception e) {
                throw new IOException(e);
            }
        }
    }

    static ReferenceDraft draft() {
        ReferenceDraft d = new ReferenceDraft();
        double[] a = new double[32];
        double[] b = new double[32];
        a[3] = 1;
        b[20] = 2;
        d.add(
                List.of(
                        new ReferenceDraft.Component(" EGFP ", a, Map.of("source", "lumic_bundled"), "x", true),
                        new ReferenceDraft.Component("mCherry", b, Map.of("source", "lumic_bundled"), "x", true),
                        new ReferenceDraft.Component("Off", b, Map.of("source", "lumic_bundled"), "x", false)),
                ReferenceDraft.METHOD_LIBRARY,
                null,
                null,
                Map.of("kind", "profile", "name", "980_32ch"),
                null);
        return d;
    }

    @Test
    void savesOnlyIncludedRowsThroughATemporaryFileAndReadsItBack() throws Exception {
        CopyRunner runner = new CopyRunner();
        Path target = dir.resolve("refs.json");
        var set = ReferenceWriter.save(runner, draft(), target, false, false, CLOCK);
        assertEquals(2, set.nComponents());
        Map<String, Object> in = runner.calls.get(0);
        assertEquals(List.of("EGFP", "mCherry"), in.get("names"));
        Path temp = Path.of((String) in.get("path"));
        assertTrue(temp.getFileName().toString().startsWith(".refs.saving-"), temp.toString());
        assertFalse(Files.exists(temp), "temporary file left behind");
        JsonObject prov =
                JsonParser.parseString((String) in.get("provenance_json")).getAsJsonObject();
        assertEquals("library", prov.get("method").getAsString());
        assertEquals("2026-12-02T12:00:00Z", prov.get("created_utc").getAsString());
        assertEquals("980_32ch", prov.getAsJsonObject("detector").get("name").getAsString());
        assertEquals(
                2,
                JsonParser.parseString((String) in.get("row_provenance_json"))
                        .getAsJsonArray()
                        .size());
    }

    @Test
    void withoutNamesLeavesImageNamesPathsAndAnnotationNamesOut() throws Exception {
        ReferenceDraft d = new ReferenceDraft();
        double[] a = new double[32];
        a[3] = 1;
        double[] b = new double[32];
        b[20] = 2;
        Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("source", "annotation");
        row.put("annotation_ids", List.of("id-1"));
        row.put("annotation_names", List.of("S26-001234 tumor region"));
        row.put("pixels", 400);
        Map<String, Object> image = new java.util.LinkedHashMap<>();
        image.put("name", "S26-001234_A1.tif");
        image.put("entry_id", "7");
        image.put("uri", "file:/home/someone/slides/S26-001234_A1.tif");
        image.put("pixel_size_um", 0.5);
        d.add(
                List.of(
                        new ReferenceDraft.Component("EGFP", a, row, "x", true),
                        new ReferenceDraft.Component("mCherry", b, row, "x", true)),
                ReferenceDraft.METHOD_ANNOTATIONS,
                null,
                null,
                Map.of("kind", "centers"),
                image);
        CopyRunner runner = new CopyRunner();
        ReferenceWriter.save(runner, d, dir.resolve("shared.json"), false, true, CLOCK);
        Map<String, Object> in = runner.calls.get(0);
        String prov = (String) in.get("provenance_json");
        String rows = (String) in.get("row_provenance_json");
        assertFalse(prov.contains("S26-001234"), prov);
        assertFalse(prov.contains("someone"), prov);
        assertFalse(rows.contains("S26-001234"), rows);
        JsonObject p = JsonParser.parseString(prov).getAsJsonObject();
        assertTrue(p.get(ReferenceWriter.NAMES_LEFT_OUT).getAsBoolean());
        assertEquals("7", p.getAsJsonObject("image").get("entry_id").getAsString());
        assertEquals(0.5, p.getAsJsonObject("image").get("pixel_size_um").getAsDouble());
        assertTrue(rows.contains("\"annotation_ids\":[\"id-1\"]"), rows);
        assertTrue(rows.contains("\"pixels\":400"), rows);

        CopyRunner kept = new CopyRunner();
        ReferenceWriter.save(kept, d, dir.resolve("local.json"), false, false, CLOCK);
        assertTrue(((String) kept.calls.get(0).get("provenance_json")).contains("S26-001234_A1.tif"));
        assertFalse(((String) kept.calls.get(0).get("provenance_json")).contains(ReferenceWriter.NAMES_LEFT_OUT));
    }

    @Test
    void anExistingSetIsNeverReplacedSilently() throws Exception {
        Path target = dir.resolve("refs.json");
        Files.writeString(target, "keep");
        CopyRunner runner = new CopyRunner();
        var e = assertThrows(
                FileAlreadyExistsException.class,
                () -> ReferenceWriter.save(runner, draft(), target, false, false, CLOCK));
        assertTrue(e.getMessage().contains("already exists"), e.getMessage());
        assertEquals(0, runner.calls.size());
        assertEquals("keep", Files.readString(target));
        ReferenceWriter.save(runner, draft(), target, true, false, CLOCK);
        assertTrue(Files.readString(target).contains("lumic-spectrum-collection"));
    }

    @Test
    void aFailedWriteLeavesNoFileBehind() throws Exception {
        CopyRunner runner = new CopyRunner();
        runner.fail = "values must be finite";
        Path target = dir.resolve("refs.json");
        var e = assertThrows(
                IOException.class, () -> ReferenceWriter.save(runner, draft(), target, false, false, CLOCK));
        assertEquals("values must be finite", e.getMessage());
        try (var files = Files.list(dir)) {
            assertEquals(List.of(), files.toList());
        }
    }

    @Test
    void anInvalidDraftIsRefusedBeforePythonRuns() {
        ReferenceDraft d = draft();
        d.components().get(1).setName("egfp");
        CopyRunner runner = new CopyRunner();
        assertThrows(
                IllegalArgumentException.class,
                () -> ReferenceWriter.save(runner, d, dir.resolve("refs.json"), false, false, CLOCK));
        assertEquals(0, runner.calls.size());
    }

    @Test
    void saveAndFailedStepsAreRecorded() throws Exception {
        Files.createDirectories(dir.resolve("p"));
        var project = qupath.lib.projects.Projects.createProject(
                dir.resolve("p").toFile(), java.awt.image.BufferedImage.class);
        var paths = qupath.ext.unmixing.run.UnmixingPaths.forProject(project);
        Path target = paths.references().resolve("mine.json");

        var set = ReferenceRuns.save(project, "dialog", new CopyRunner(), draft(), target, false, false, CLOCK);

        List<String[]> index = qupath.ext.unmixing.run.RunLog.readIndex(paths);
        assertEquals(qupath.ext.unmixing.run.RunRecord.KIND_REFERENCES_SAVED, index.get(0)[1]);
        var rec = qupath.ext.unmixing.run.RunRecord.read(paths.runJson(index.get(0)[0]));
        assertEquals(set.sha256(), rec.outputs.referencesSha256);
        assertEquals(false, rec.options.get("replaced"));

        IllegalStateException e = assertThrows(
                IllegalStateException.class,
                () -> ReferenceRuns.record(project, "candidate_spectra", "dialog", Map.of("npc", 4), run -> {
                    throw new IllegalStateException("no pixels");
                }));
        assertEquals("no pixels", e.getMessage());
        index = qupath.ext.unmixing.run.RunLog.readIndex(paths);
        assertEquals("failed", index.get(1)[4]);
        var failed = qupath.ext.unmixing.run.RunRecord.read(paths.runJson(index.get(1)[0]));
        assertTrue(failed.build.result.contains("no pixels"), failed.build.result);
    }
}
