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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RunRecordTest {

    // Non-ASCII built from code points: the source stays ASCII (checkAsciiOnly).
    private static final String GRUEN_SLIDE = "Gr" + (char) 0xFC + "n slide";

    @TempDir
    Path tmp;

    private static RunRecord sample() {
        RunRecord r = RunRecord.start("20261201-142233-3fa9c1", RunRecord.KIND_UNMIX, RunRecord.TRIGGER_SCRIPT);
        r.software.extension = "0.1.0";
        r.software.lumic = "0.1.0";
        r.settings = new RunRecord.Settings();
        r.settings.normalization = "L1";
        r.settings.nanPolicy = "zero";
        r.settings.tileSize = 512;
        RunRecord.ImageResult im = new RunRecord.ImageResult();
        im.sourceName = GRUEN_SLIDE;
        im.sourceEntryId = "7";
        im.status = RunRecord.STATUS_COMPLETE;
        im.pixelSizeUm = 0.2;
        im.bvlsFallbackPixels = 3;
        r.images.add(im);
        r.preflight.add(new java.util.LinkedHashMap<>(
                java.util.Map.of("image", "x", "severity", "warning", "code", "W4", "message", "x: no pixel size.")));
        return r;
    }

    @Test
    void jsonKeysFollowTheSchema() {
        JsonObject o = JsonParser.parseString(sample().toJson()).getAsJsonObject();
        assertEquals(
                Set.of(
                        "schema",
                        "schema_version",
                        "run_id",
                        "kind",
                        "started_utc",
                        "finished_utc",
                        "status",
                        "trigger",
                        "rerun_of",
                        "software",
                        "project",
                        "references",
                        "components",
                        "settings",
                        "preflight",
                        "images",
                        "network",
                        "outputs",
                        "options",
                        "build"),
                o.keySet());
        assertEquals("qupath-unmixing-run", o.get("schema").getAsString());
        assertEquals(1, o.get("schema_version").getAsInt());
        assertTrue(o.get("finished_utc").isJsonNull());
        assertTrue(o.getAsJsonObject("software").has("scikit_learn"));
        assertEquals("zero", o.getAsJsonObject("settings").get("nan_policy").getAsString());
        JsonObject im = o.getAsJsonArray("images").get(0).getAsJsonObject();
        for (String key : List.of(
                "source_name",
                "source_entry_id",
                "pixel_size_um",
                "output_entry_id",
                "superseded_file",
                "bvls_fallback_pixels",
                "relative_residual",
                "remix_score")) {
            assertTrue(im.has(key), key);
        }
        assertTrue(o.getAsJsonObject("outputs").has("rerun_script"));
    }

    @Test
    void writesJsonAndTextAndReadsBack() throws IOException {
        UnmixingPaths paths = UnmixingPaths.forProjectFolder(tmp);
        RunRecord r = sample();
        r.finish(RunRecord.STATUS_COMPLETE);
        r.write(paths);

        RunRecord back = RunRecord.read(paths.runJson(r.runId));
        assertEquals(r.runId, back.runId);
        assertEquals("complete", back.status);
        assertEquals(GRUEN_SLIDE, back.images.get(0).sourceName);
        assertEquals(3, back.images.get(0).bvlsFallbackPixels);
        assertEquals("W4", back.preflight.get(0).get("code"));

        String text = Files.readString(paths.runText(r.runId), StandardCharsets.UTF_8);
        assertTrue(text.contains("[WARNING] x: no pixel size. (W4)"), text);
        assertTrue(text.contains(GRUEN_SLIDE + ": complete"), text);
        assertTrue(text.contains("LUMIC"), text);
        assertTrue(Files.list(paths.runDir(r.runId)).noneMatch(p -> p.toString().endsWith(".tmp")));
    }

    @Test
    void fpbaseDownloadsInTheSetAreCreditedInTheRecord() throws Exception {
        String json = Files.readString(
                Path.of(RunRecordTest.class
                        .getResource("/qupath/ext/unmixing/spectra/egfp_mcherry_980_32ch.json")
                        .toURI()),
                StandardCharsets.UTF_8);
        json = json.replaceFirst(
                "\"source\": \"lumic_bundled\"",
                "\"source\": \"fpbase_download\", \"fpbase_spectrum_id\": 18, "
                        + "\"url\": \"https://www.fpbase.org/spectra/?s=18\", "
                        + "\"retrieved_utc\": \"2026-12-02T20:06:00Z\", \"curve_sha256\": \"abc\", "
                        + "\"cache_dir\": \"/home/u/.qupath-unmixing/spectra-cache/fpbase\"");
        Path f = tmp.resolve("fpbase_set.json");
        Files.writeString(f, json, StandardCharsets.UTF_8);
        RunRecord r = RunRecord.start("20261202-120000-abcdef", "unmix", "dialog");
        r.setReferences(qupath.ext.unmixing.spectra.ReferenceSet.read(f), null);
        assertEquals(1, r.network.size());
        assertEquals(18, r.network.get(0).spectrumId);
        assertEquals("EGFP", r.network.get(0).name);
        assertEquals("https://www.fpbase.org/spectra/?s=18", r.network.get(0).url);
        assertTrue(r.toText().contains("Downloaded from fpbase.org (FPbase, Lambert 2019):"), r.toText());
        assertEquals("/home/u/.qupath-unmixing/spectra-cache/fpbase", r.network.get(0).cacheDir);
        assertTrue(r.toText().contains("cached in /home/u/.qupath-unmixing/spectra-cache/fpbase"), r.toText());
    }

    @Test
    void refusesOtherFilesAndNewerSchemas() {
        assertThrows(IOException.class, () -> RunRecord.fromJson("{\"schema\": \"something\"}"));
        assertThrows(
                IOException.class,
                () -> RunRecord.fromJson("{\"schema\": \"qupath-unmixing-run\", \"schema_version\": 2}"));
        assertThrows(IOException.class, () -> RunRecord.fromJson("not json"));
    }
}
