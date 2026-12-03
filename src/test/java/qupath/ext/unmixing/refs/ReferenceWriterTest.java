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
        var set = ReferenceWriter.save(runner, draft(), target, false, CLOCK);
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
    void anExistingSetIsNeverReplacedSilently() throws Exception {
        Path target = dir.resolve("refs.json");
        Files.writeString(target, "keep");
        CopyRunner runner = new CopyRunner();
        var e = assertThrows(
                FileAlreadyExistsException.class, () -> ReferenceWriter.save(runner, draft(), target, false, CLOCK));
        assertTrue(e.getMessage().contains("already exists"), e.getMessage());
        assertEquals(0, runner.calls.size());
        assertEquals("keep", Files.readString(target));
        ReferenceWriter.save(runner, draft(), target, true, CLOCK);
        assertTrue(Files.readString(target).contains("lumic-spectrum-collection"));
    }

    @Test
    void aFailedWriteLeavesNoFileBehind() throws Exception {
        CopyRunner runner = new CopyRunner();
        runner.fail = "values must be finite";
        Path target = dir.resolve("refs.json");
        var e = assertThrows(IOException.class, () -> ReferenceWriter.save(runner, draft(), target, false, CLOCK));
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
                () -> ReferenceWriter.save(runner, d, dir.resolve("refs.json"), false, CLOCK));
        assertEquals(0, runner.calls.size());
    }
}
