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
}
