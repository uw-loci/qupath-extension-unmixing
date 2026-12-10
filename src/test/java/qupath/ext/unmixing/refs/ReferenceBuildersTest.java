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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import qupath.ext.unmixing.spectra.DetectorSpec;
import qupath.ext.unmixing.spectra.SpectrumCache;
import qupath.lib.images.ImageData;

class ReferenceBuildersTest {

    @TempDir
    Path dir;

    /** library_references.py stand-in for two curves on 32 channels; save_references as CopyRunner. */
    static final class LibraryRunner implements ScriptRunner {
        final ReferenceWriterTest.CopyRunner save = new ReferenceWriterTest.CopyRunner();

        @Override
        public com.google.gson.JsonObject run(
                String script, Map<String, Object> inputs, java.util.function.BiConsumer<Long, Long> p)
                throws IOException {
            if ("save_references".equals(script)) {
                return save.run(script, inputs, p);
            }
            com.google.gson.JsonObject r = new com.google.gson.JsonObject();
            com.google.gson.JsonArray values = new com.google.gson.JsonArray();
            com.google.gson.JsonArray centers = new com.google.gson.JsonArray();
            com.google.gson.JsonArray edges = new com.google.gson.JsonArray();
            for (int k = 0; k < 2; k++) {
                com.google.gson.JsonArray row = new com.google.gson.JsonArray();
                for (int c = 0; c < 32; c++) {
                    row.add(k == 0 ? Math.exp(-Math.pow(c - 8, 2) / 8.0) : Math.exp(-Math.pow(c - 20, 2) / 8.0));
                }
                values.add(row);
            }
            for (int c = 0; c < 32; c++) {
                centers.add(415 + 10 * c);
            }
            for (int c = 0; c <= 32; c++) {
                edges.add(410 + 10 * c);
            }
            com.google.gson.JsonArray coverage = new com.google.gson.JsonArray();
            coverage.add(1.0);
            coverage.add(1.0);
            com.google.gson.JsonArray ranges = new com.google.gson.JsonArray();
            for (int k = 0; k < 2; k++) {
                com.google.gson.JsonArray rg = new com.google.gson.JsonArray();
                rg.add(400);
                rg.add(700);
                ranges.add(rg);
            }
            r.add("values", values);
            r.add("coverage", coverage);
            r.add("curve_range_nm", ranges);
            r.add("centers", centers);
            r.add("edges", edges);
            return r;
        }
    }

    @Test
    void aLibraryBuildFromAScriptWritesARunRecord() throws IOException {
        Files.createDirectories(dir.resolve("p"));
        var project = qupath.lib.projects.Projects.createProject(
                dir.resolve("p").toFile(), java.awt.image.BufferedImage.class);
        LibraryRunner runner = new LibraryRunner();

        Path saved = ReferenceBuilders.fromLibrary(
                runner, project, List.of("bundled:EGFP", "bundled:mCherry"), "profile:980_32ch", "lib_set", null, null);

        var paths = qupath.ext.unmixing.run.UnmixingPaths.forProject(project);
        List<String[]> index = qupath.ext.unmixing.run.RunLog.readIndex(paths);
        assertEquals(1, index.size(), "no run row for the build");
        assertEquals(qupath.ext.unmixing.run.RunRecord.KIND_REFERENCES_FROM_LIBRARY, index.get(0)[1]);
        assertEquals("complete", index.get(0)[4]);
        String runId = index.get(0)[0];
        var rec = qupath.ext.unmixing.run.RunRecord.read(paths.runJson(runId));
        assertEquals("unmixing/references/lib_set.json", rec.outputs.referencesFile);
        assertEquals(qupath.ext.unmixing.spectra.ReferenceSet.read(saved).sha256(), rec.outputs.referencesSha256);
        assertEquals(
                List.of("EGFP", "mCherry"),
                rec.build.components.stream().map(c -> c.name).toList());
        assertTrue(Files.isRegularFile(paths.runReferencesCopy(runId)), "no copy of the saved set");
        assertTrue(Files.readString(paths.runText(runId)).contains("Saved: unmixing/references/lib_set.json"));
        // Curves are exposure-free, and the saved rows say so.
        assertTrue(
                runner.save.calls.get(0).toString().contains("\"exposure_free\":true"),
                runner.save.calls.get(0).toString());
        // Each saved row names the run that made it.
        assertTrue(
                runner.save.calls.get(0).toString().contains("\"run_id\":\"" + runId + "\""),
                runner.save.calls.get(0).toString());
    }

    @Test
    void savingAReferenceSetNeedsAProject() {
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> ReferenceBuilders.target(null, dir.resolve("refs.json").toString()));
        assertTrue(e.getMessage().startsWith("Open a project first"), e.getMessage());
        assertThrows(
                IllegalArgumentException.class,
                () -> ReferenceBuilders.fromLibrary(
                        (script, inputs, progress) -> {
                            throw new AssertionError("ran without a project");
                        },
                        null,
                        List.of("bundled:EGFP"),
                        "profile:980_32ch",
                        dir.resolve("refs.json").toString(),
                        null,
                        null));
    }

    @Test
    void curveStringsResolveToBundledCachedAndUserCurves() throws Exception {
        SpectrumCache cache = new SpectrumCache(dir);
        Path csv = dir.resolve("mydye.csv");
        Files.writeString(csv, "wavelength,emission\n500,0.1\n510,1\n520,0.2\n");
        var curves = ReferenceBuilders.resolveCurves(cache, List.of("bundled:EGFP", "BUNDLED:mcherry", "csv:" + csv));
        assertEquals(
                List.of("egfp", "mcherry"),
                curves.subList(0, 2).stream().map(SpectrumCache.Curve::key).toList());
        assertEquals(SpectrumCache.SOURCE_USER, curves.get(2).source());
    }

    @Test
    void anFpbaseCurveThatIsNotCachedIsNotDownloadedByAScript() {
        var e = assertThrows(
                IOException.class,
                () -> ReferenceBuilders.resolveCurves(new SpectrumCache(dir), List.of("fpbase:223")));
        assertTrue(e.getMessage().contains("never connect"), e.getMessage());
        assertThrows(
                IllegalArgumentException.class,
                () -> ReferenceBuilders.resolveCurves(new SpectrumCache(dir), List.of("EGFP")));
        assertThrows(
                IllegalArgumentException.class,
                () -> ReferenceBuilders.resolveCurves(new SpectrumCache(dir), List.of("bundled:Alexa568")));
    }

    @Test
    void detectorStrings() {
        assertEquals(DetectorSpec.profile("980_32ch"), ReferenceBuilders.resolveDetector("profile:980_32ch", null));
        DetectorSpec typed = ReferenceBuilders.resolveDetector("centers: 500, 510.5 ,520", null);
        assertArrayEquals(new double[] {500, 510.5, 520}, typed.centersNm(), 0);
        ImageData<java.awt.image.BufferedImage> img = AnnotationReferencesTest.image();
        assertArrayEquals(
                new double[] {500, 520, 540, 560},
                ReferenceBuilders.resolveDetector("image", img).centersNm(),
                0);
        assertThrows(IllegalArgumentException.class, () -> ReferenceBuilders.resolveDetector("lsm980", null));
    }

    @Test
    void namesBecomeFilesInTheProjectsReferencesFolder() throws IOException {
        Files.createDirectories(dir.resolve("p"));
        var project = qupath.lib.projects.Projects.createProject(
                dir.resolve("p").toFile(), java.awt.image.BufferedImage.class);
        assertEquals(
                dir.resolve("p/unmixing/references/refs.json").toAbsolutePath(),
                ReferenceBuilders.target(project, "refs").toAbsolutePath());
        var e = assertThrows(IllegalArgumentException.class, () -> ReferenceBuilders.target(null, "refs"));
        assertTrue(e.getMessage().contains("Open a project"), e.getMessage());
    }

    @Test
    void unknownOptionsAndBadValuesAreErrors() {
        var e = assertThrows(
                IllegalArgumentException.class,
                () -> new ReferenceBuilders.Opts(Map.of("skipSaturate", true), "skipSaturated"));
        assertTrue(e.getMessage().contains("skipSaturate"), e.getMessage());
        assertThrows(
                IllegalArgumentException.class,
                () -> new ReferenceBuilders.Opts(Map.of("npc", 4.5), "npc").integer("npc", 4));
        assertEquals(9, new ReferenceBuilders.Opts(Map.of("npc", 9), "npc").integer("npc", 4));
    }

    /** region_spectrum as AnnotationReferencesTest's fake, save_references as CopyRunner. */
    static final class AnnotationRunner implements ScriptRunner {
        final AnnotationReferencesTest.FakeRegionRunner region = new AnnotationReferencesTest.FakeRegionRunner();
        final ReferenceWriterTest.CopyRunner save = new ReferenceWriterTest.CopyRunner();

        @Override
        public com.google.gson.JsonObject run(
                String script, Map<String, Object> inputs, java.util.function.BiConsumer<Long, Long> p)
                throws IOException {
            return "save_references".equals(script) ? save.run(script, inputs, p) : region.run(script, inputs, p);
        }
    }

    private qupath.lib.projects.Project<java.awt.image.BufferedImage> project() throws IOException {
        Files.createDirectories(dir.resolve("p"));
        return qupath.lib.projects.Projects.createProject(
                dir.resolve("p").toFile(), java.awt.image.BufferedImage.class);
    }

    /** A synthetic image whose metadata name is {@code name}, with the given annotations. */
    private static ImageData<java.awt.image.BufferedImage> control(
            String name, qupath.lib.objects.PathObject... annotations) {
        ImageData<java.awt.image.BufferedImage> d = AnnotationReferencesTest.image();
        var md = new qupath.lib.images.servers.ImageServerMetadata.Builder(
                        d.getServer().getMetadata())
                .name(name)
                .build();
        d.updateServerMetadata(md);
        d.getHierarchy().addObjects(List.of(annotations));
        return d;
    }

    @Test
    void singleStainControlsOnSeparateImagesMakeOneSet() throws IOException {
        var project = project();
        AnnotationRunner runner = new AnnotationRunner();
        var dapi = control(
                "DAPI.im3",
                AnnotationReferencesTest.rect(10, 10, 10, 10, null, null),
                AnnotationReferencesTest.rect(20, 25, 5, 5, null, null));
        var cd8 = control("CD8 540.im3", AnnotationReferencesTest.rect(60, 10, 20, 20, null, null));
        Map<Object, java.util.Collection<qupath.lib.objects.PathObject>> byImage = new java.util.LinkedHashMap<>();
        byImage.put(dapi, null);
        byImage.put(cd8, null);

        Path saved =
                ReferenceBuilders.fromImages(runner, project, byImage, "controls", Map.of("grouping", "image"), null);

        assertEquals(project.getPath().getParent().resolve("unmixing/references/controls.json"), saved);
        var call = runner.save.calls.get(0);
        assertEquals(List.of("DAPI", "CD8 540"), call.get("names"), "one component per image, named after it");
        String prov = (String) call.get("provenance_json");
        assertTrue(prov.contains("\"images\":[{\"name\":\"DAPI.im3\""), prov);
        assertTrue(prov.contains("\"name\":\"CD8 540.im3\""), prov);
        // The window's records: one measure run per image, then one save run.
        var paths = qupath.ext.unmixing.run.UnmixingPaths.forProject(project);
        List<String> kinds = qupath.ext.unmixing.run.RunLog.readIndex(paths).stream()
                .map(r -> r[1])
                .toList();
        // index.tsv counts the image each measure run read.
        assertEquals(
                List.of("1", "1", "0"),
                qupath.ext.unmixing.run.RunLog.readIndex(paths).stream()
                        .map(r -> r[5])
                        .toList());
        assertEquals(
                List.of(
                        qupath.ext.unmixing.run.RunRecord.KIND_REFERENCES_FROM_ANNOTATIONS,
                        qupath.ext.unmixing.run.RunRecord.KIND_REFERENCES_FROM_ANNOTATIONS,
                        qupath.ext.unmixing.run.RunRecord.KIND_REFERENCES_SAVED),
                kinds);
    }

    @Test
    void scriptErrorsUseScriptWording() throws IOException {
        var project = project();
        // One class on one image: one component.
        var one = control("only.tif", AnnotationReferencesTest.rect(10, 10, 10, 10, "Dye", null));
        var e = assertThrows(
                IllegalArgumentException.class,
                () -> ReferenceBuilders.fromAnnotations(
                        new AnnotationRunner(), project, one, one.getHierarchy().getAnnotationObjects(), "one", null));
        assertTrue(
                e.getMessage().startsWith("A reference set needs at least two components; this call made 1."),
                e.getMessage());
        assertTrue(!e.getMessage().contains("Check at least"), e.getMessage());

        // The same class name on two images.
        Map<Object, java.util.Collection<qupath.lib.objects.PathObject>> byImage = new java.util.LinkedHashMap<>();
        byImage.put(control("a.tif", AnnotationReferencesTest.rect(10, 10, 10, 10, "Dye", null)), null);
        byImage.put(control("b.tif", AnnotationReferencesTest.rect(60, 10, 10, 10, "Dye", null)), null);
        var dup = assertThrows(
                IllegalArgumentException.class,
                () -> ReferenceBuilders.fromImages(new AnnotationRunner(), project, byImage, "dup", null, null));
        assertTrue(dup.getMessage().contains("Two components are named Dye (from a.tif and b.tif)"), dup.getMessage());
        assertTrue(dup.getMessage().contains("grouping: 'image'"), dup.getMessage());

        // An image without area annotations is named before anything is measured.
        AnnotationRunner runner = new AnnotationRunner();
        Map<Object, java.util.Collection<qupath.lib.objects.PathObject>> empty = new java.util.LinkedHashMap<>();
        empty.put(control("a.tif", AnnotationReferencesTest.rect(10, 10, 10, 10, null, null)), null);
        empty.put(control("bare.tif"), null);
        var none = assertThrows(
                IllegalArgumentException.class,
                () -> ReferenceBuilders.fromImages(runner, project, empty, "none", null, null));
        assertEquals("bare.tif has no area annotations to measure.", none.getMessage());
        assertTrue(runner.region.calls.isEmpty(), "measured before the check");

        var grouping = assertThrows(
                IllegalArgumentException.class,
                () -> ReferenceBuilders.fromImages(runner, project, empty, "g", Map.of("grouping", "slide"), null));
        assertTrue(grouping.getMessage().startsWith("grouping must be"), grouping.getMessage());
        assertTrue(runner.region.calls.isEmpty(), "measured before the grouping check");
    }
}
