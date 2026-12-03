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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UnmixingPathsTest {

    // Non-ASCII built from code points: the source stays ASCII (checkAsciiOnly).
    private static final String GRUEN_DYE = "Gr" + (char) 0xFC + "n " + (char) 0xB5 + "-dye";

    @TempDir
    Path tmp;

    @Test
    void layoutFollowsTheDesign() {
        UnmixingPaths p = UnmixingPaths.forProjectFolder(tmp);
        String id = "20261201-142233-3fa9c1";
        assertEquals(tmp.resolve("unmixing"), p.root());
        assertEquals("unmixing/references/my refs.json", p.relative(p.referenceFile("my refs")));
        assertEquals("unmixing/runs/index.tsv", p.relative(p.indexTsv()));
        assertEquals("unmixing/runs/" + id + "/run.json", p.relative(p.runJson(id)));
        assertEquals("unmixing/runs/" + id + "/run.txt", p.relative(p.runText(id)));
        assertEquals("unmixing/runs/" + id + "/run.log", p.relative(p.runLog(id)));
        assertEquals("unmixing/runs/" + id + "/references.json", p.relative(p.runReferencesCopy(id)));
        assertEquals("unmixing/runs/" + id + "/rerun.groovy", p.relative(p.rerunScript(id)));
        assertEquals("unmixing/scripts/unmix_project_" + id + ".groovy", p.relative(p.projectScript(id)));
        assertEquals("unmixing/scripts/unmix_image_" + id + ".groovy", p.relative(p.imageScript(id)));
        assertEquals("unmixing/spectra-cache/fpbase", p.relative(p.fpbaseCache()));
        assertEquals("unmixing/.temp/" + id, p.relative(p.tempRun(id)));
        assertEquals(
                "unmixing/images/slide 1.czi__EGFP mCherry__" + id + ".ome.tif",
                p.relative(p.outputImage("slide 1.czi", "EGFP mCherry", id)));
    }

    @Test
    void runIdsAreWellFormedAndChecked() {
        String id = UnmixingPaths.newRunId(LocalDateTime.of(2026, 12, 1, 14, 22, 33), "3FA9C1deadbeef");
        assertEquals("20261201-142233-3fa9c1", id);
        assertTrue(UnmixingPaths.isRunId(id));
        assertEquals("20261201-142233-ab0000", UnmixingPaths.newRunId(LocalDateTime.of(2026, 12, 1, 14, 22, 33), "ab"));
        UnmixingPaths p = UnmixingPaths.forProjectFolder(tmp);
        assertThrows(IllegalArgumentException.class, () -> p.runDir("../escape"));
        assertThrows(IllegalArgumentException.class, () -> p.tempRun("20261201-142233"));
    }

    @Test
    void outputNamesAreSafeOnEveryPlatform() {
        assertEquals("CON_", UnmixingPaths.sanitize("CON", 60, "x"));
        assertEquals("aux_.txt", UnmixingPaths.sanitize("aux.txt", 60, "x"));
        assertEquals("COM10", UnmixingPaths.sanitize("COM10", 60, "x"));
        assertEquals("Gr_n _-dye", UnmixingPaths.sanitize(GRUEN_DYE, 60, "x"));
        assertEquals("ab", UnmixingPaths.sanitize("a/b", 60, "x"));
        assertEquals("name", UnmixingPaths.sanitize("name. . ", 60, "x"));
        assertEquals("fallback", UnmixingPaths.sanitize("///", 60, "fallback"));
        assertEquals(60, UnmixingPaths.sanitize("x".repeat(100), 60, "x").length());
        String id = "20261201-142233-3fa9c1";
        Path out = UnmixingPaths.forProjectFolder(tmp).outputImage("y".repeat(200), "z".repeat(200), id);
        String name = out.getFileName().toString();
        assertTrue(name.matches("y{51}~[0-9a-f]{8}__z{30}__" + id + "\\.ome\\.tif"), name);
        // Names that differ only past the cut give different files; short names are kept whole.
        Path a = UnmixingPaths.forProjectFolder(tmp).outputImage("x".repeat(70) + "a", "r", id);
        Path b = UnmixingPaths.forProjectFolder(tmp).outputImage("x".repeat(70) + "b", "r", id);
        assertNotEquals(a, b);
        assertEquals(
                "slide 1.czi__r__" + id + ".ome.tif",
                UnmixingPaths.forProjectFolder(tmp)
                        .outputImage("slide 1.czi", "r", id)
                        .getFileName()
                        .toString());
    }

    @Test
    void uniqueOutputNamesAddACounterForTakenOrExistingFiles() throws IOException {
        String id = "20261201-142233-3fa9c1";
        UnmixingPaths p = UnmixingPaths.forProjectFolder(tmp);
        java.util.Set<Path> taken = new java.util.HashSet<>();
        Path first = p.uniqueOutputImage("same.tif", "r", id, taken);
        Path second = p.uniqueOutputImage("same.tif", "r", id, taken);
        assertEquals("same.tif__r__" + id + "-2.ome.tif", second.getFileName().toString());
        Files.createDirectories(first.getParent());
        Files.writeString(first.resolveSibling("other.tif__r__" + id + ".ome.tif"), "x");
        assertEquals(
                "other.tif__r__" + id + "-2.ome.tif",
                p.uniqueOutputImage("other.tif", "r", id, new java.util.HashSet<>())
                        .getFileName()
                        .toString());
    }

    @Test
    void referencesResolveAgainstTheReferencesFolderThenTheProject() throws IOException {
        UnmixingPaths p = UnmixingPaths.forProjectFolder(tmp);
        p.createFolders();
        Files.writeString(p.references().resolve("a.json"), "{}");
        Files.writeString(tmp.resolve("b.json"), "{}");
        assertEquals(p.references().resolve("a.json"), p.resolveReferences("a.json"));
        assertEquals(tmp.resolve("b.json"), p.resolveReferences("b.json"));
        assertEquals(p.references().resolve("c.json"), p.resolveReferences("c.json"));
        Path abs = tmp.resolve("elsewhere.json").toAbsolutePath();
        assertEquals(abs, p.resolveReferences(abs.toString()));
    }

    @Test
    void aSetNameWithoutJsonFindsItsFile() throws Exception {
        UnmixingPaths p = UnmixingPaths.forProjectFolder(tmp.resolve("project"));
        java.nio.file.Files.createDirectories(p.references());
        java.nio.file.Files.writeString(p.references().resolve("liver 4dyes.json"), "{}");
        assertEquals(p.references().resolve("liver 4dyes.json"), p.resolveReferences("liver 4dyes"));
        assertEquals(p.references().resolve("missing"), p.resolveReferences("missing"));
    }

    @Test
    void relativeKeepsOutsidePathsAbsolute() {
        UnmixingPaths p = UnmixingPaths.forProjectFolder(tmp.resolve("project"));
        Path outside = tmp.resolve("other/file.json").toAbsolutePath();
        assertEquals(outside.toString(), p.relative(outside));
        assertFalse(p.relative(p.indexTsv()).contains("\\"));
    }

    @Test
    void freeBytesIsKnownForARealFolder() {
        assertTrue(
                UnmixingPaths.forProjectFolder(tmp.resolve("not/yet/created")).freeBytes() > 0);
    }
}
