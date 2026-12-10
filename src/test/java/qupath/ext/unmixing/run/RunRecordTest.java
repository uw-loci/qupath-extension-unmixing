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
    void richardsonLucySettingsAndCountsAreInTheTextAndSurviveJson() throws Exception {
        RunRecord r = sample();
        r.settings.solver = "rl";
        r.settings.richardsonLucy = new RunRecord.RichardsonLucy();
        r.settings.richardsonLucy.method = "Poisson maximum likelihood (test)";
        r.settings.richardsonLucy.maxIterations = 1000;
        r.settings.richardsonLucy.tolerance = 1e-4;
        r.settings.richardsonLucy.stopRule = "at most 1000 iterations per pixel";
        RunRecord.ImageResult im = r.images.get(0);
        im.richardsonLucy = new RunRecord.RichardsonLucyResult();
        im.richardsonLucy.pixels = 12;
        im.richardsonLucy.summary = "Richardson-Lucy on 12 pixels: (test)";
        String text = r.toText();
        assertTrue(
                text.contains("Richardson-Lucy: Poisson maximum likelihood (test); at most 1000 iterations per pixel"),
                text);
        assertTrue(text.contains("    Richardson-Lucy on 12 pixels: (test)"), text);
        assertTrue(text.contains("Abundances by the Poisson solver (Richardson-Lucy"), text);
        assertFalse(sample().toText().contains("Poisson solver"));
        RunRecord back = RunRecord.fromJson(r.toJson());
        assertEquals(1000, back.settings.richardsonLucy.maxIterations);
        assertEquals(12, back.images.get(0).richardsonLucy.pixels);
        assertEquals(null, back.images.get(0).richardsonLucy.gpuTiles);
    }

    @Test
    void componentChecksFlagAComponentThatMatchesAMix() {
        RunRecord r = sample();
        double[][] s = {
            {0.14, 4.49, 0.00, 0.05, 0.00},
            {0.87, 2.40, 6.51, 0.00, 0.15},
            {0.29, 1.10, 12.05, 7.38, 0.00},
            {0.49, 0.00, 6.01, 32.45, 0.82},
            {0.08, 0.19, 0.30, 3.71, 3.90},
            {0.16, 0.06, 0.29, 1.21, 3.39},
            {7.42, 0.00, 0.00, 0.00, 0.00},
            {2.21, 2.12, 1.02, 1.28, 0.04},
        };
        r.setComponentChecks(qupath.ext.unmixing.check.Identifiability.coneTest(
                s, List.of("PD-L1", "CD8", "FoxP3", "CD68", "PD-1", "CK", "DAPI", "Autofluorescence")));
        RunRecord.ComponentCheck af = r.components.get(7);
        assertEquals(7, af.channel);
        assertEquals("matches a mix of the others", af.verdict);
        assertEquals("0.61 DAPI + 0.59 PD-L1 + 0.30 FoxP3 + 0.21 CD68", af.nearestMix);
        assertTrue(af.note.startsWith("The pixel values alone cannot tell"), af.note);
        assertEquals("separable", r.components.get(0).verdict);
        assertEquals(null, r.components.get(0).note);
        String text = r.toText();
        assertTrue(
                text.contains("FLAGGED channel Autofluorescence: The pixel values alone cannot tell this component's "
                        + "light from 0.61 DAPI + 0.59 PD-L1 + 0.30 FoxP3 + 0.21 CD68"),
                text);
        assertTrue(text.contains("FoxP3 0.205 (close to a mix of the others: 0.73 CD8 + 0.54 CD68)"), text);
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
