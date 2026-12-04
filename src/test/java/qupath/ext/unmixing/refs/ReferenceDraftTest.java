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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import qupath.ext.unmixing.spectra.ReferenceSet;

class ReferenceDraftTest {

    static ReferenceDraft.Component comp(String name, String source, double... v) {
        return new ReferenceDraft.Component(name, v, Map.of("source", source), source, true);
    }

    @Test
    void setNamesMustBeSafeFileNames() {
        assertNull(ReferenceDraft.setNameProblem("liver-4dyes (v2)"));
        for (String bad : List.of("", "  ", "a/b", "a:b", "CON", "nul.json", "dots.", "Gr\u00fcn")) {
            assertTrue(ReferenceDraft.setNameProblem(bad) != null, "accepted: " + bad);
        }
    }

    @Test
    void problemsListEveryReasonASaveIsRefused() {
        ReferenceDraft d = new ReferenceDraft();
        d.add(
                List.of(
                        comp("GFP", "annotation", 1, 2),
                        comp("gfp", "annotation", 2, 1),
                        comp("Residual", "annotation", 1, 1)),
                ReferenceDraft.METHOD_ANNOTATIONS,
                null,
                null,
                null,
                null);
        List<String> p = d.problems("ok");
        assertTrue(p.stream().anyMatch(s -> s.contains("Two components are named gfp")), p.toString());
        assertTrue(p.stream().anyMatch(s -> s.contains("Residual")), p.toString());
        // Three components on two channels can be saved; the data check reports it as W8.
        assertFalse(p.stream().anyMatch(s -> s.contains("channels")), p.toString());
        d.components().get(1).setIncluded(false);
        d.components().get(2).setIncluded(false);
        assertEquals(List.of("Check at least two components."), d.problems("ok"));
    }

    @Test
    void componentsMustShareTheChannelCount() {
        ReferenceDraft d = new ReferenceDraft();
        d.add(List.of(comp("A", "annotation", 1, 2, 3)), ReferenceDraft.METHOD_ANNOTATIONS, null, null, null, null);
        var e = assertThrows(
                IllegalArgumentException.class,
                () -> d.add(
                        List.of(comp("B", "lumic_bundled", 1, 2)),
                        ReferenceDraft.METHOD_LIBRARY,
                        null,
                        null,
                        null,
                        null));
        assertTrue(e.getMessage().contains("B has 2 channels but the set has 3"), e.getMessage());
        assertEquals(1, d.components().size());
    }

    @Test
    void methodNamesTheBuildersOfTheIncludedRowsOnly() {
        ReferenceDraft d = new ReferenceDraft();
        d.add(List.of(comp("A", "annotation", 1, 2, 3)), ReferenceDraft.METHOD_ANNOTATIONS, null, null, null, null);
        d.add(
                List.of(comp("B", "lumic_bundled", 3, 2, 1), comp("C", "mcr_als", 1, 1, 1)),
                ReferenceDraft.METHOD_LIBRARY,
                null,
                null,
                null,
                null);
        assertEquals(
                "annotations+library+candidates_mcr_als", d.provenance("t", "v").get("method"));
        d.components().get(2).setIncluded(false);
        Map<String, Object> p = d.provenance("2026-12-02T00:00:00Z", "0.1.0");
        assertEquals("annotations+library", p.get("method"));
        assertEquals("qupath-extension-unmixing 0.1.0", p.get("created_by"));
        assertEquals("0.1.0", p.get("lumic_version"));
    }

    static Map<String, Object> image(String name, String id) {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("name", name);
        m.put("entry_id", id);
        m.put("uri", "file:/data/" + name);
        m.put("channel_names", List.of("c1", "c2"));
        return m;
    }

    @Test
    void aSetMergedFromSeveralImagesRecordsEveryImage() {
        ReferenceDraft d = new ReferenceDraft();
        d.add(
                List.of(comp("DAPI", "annotation", 1, 2)),
                ReferenceDraft.METHOD_ANNOTATIONS,
                null,
                null,
                null,
                image("DAPI.im3", "1"));
        d.add(
                List.of(comp("CD8", "annotation", 2, 1)),
                ReferenceDraft.METHOD_ANNOTATIONS,
                null,
                null,
                null,
                image("CD8 540.im3", "2"));
        d.add(List.of(comp("EGFP", "lumic_bundled", 1, 1)), ReferenceDraft.METHOD_LIBRARY, null, null, null, null);

        Map<String, Object> p = d.provenance("t", "v");
        assertEquals("DAPI.im3", ((Map<?, ?>) p.get("image")).get("name"), "the first image stays under image");
        List<?> images = (List<?>) p.get("images");
        assertEquals(
                List.of("DAPI.im3", "CD8 540.im3"),
                images.stream().map(m -> ((Map<?, ?>) m).get("name")).toList());
        // Each row says which image it came from; a curve came from none.
        assertEquals(
                Map.of("name", "CD8 540.im3", "entry_id", "2"),
                d.components().get(1).provenance().get("image"));
        assertNull(d.components().get(2).provenance().get("image"));

        // Only the images of the included rows count.
        d.components().get(0).setIncluded(false);
        Map<String, Object> p2 = d.provenance("t", "v");
        assertEquals("CD8 540.im3", ((Map<?, ?>) p2.get("image")).get("name"));
        assertNull(p2.get("images"), "one source image needs no list");

        // Names come out of both when the set is saved without names.
        d.components().get(0).setIncluded(true);
        Map<String, Object> anon = ReferenceWriter.withoutNames(d.provenance("t", "v"));
        assertEquals(
                List.of("1", "2"),
                ((List<?>) anon.get("images"))
                        .stream().map(m -> ((Map<?, ?>) m).get("entry_id")).toList());
        assertFalse(anon.toString().contains("im3"), anon.toString());
    }

    @Test
    void aLoadedSetKeepsValuesNamesAxesAndRowProvenance() throws Exception {
        Path f = Path.of(ReferenceDraftTest.class
                .getResource("/qupath/ext/unmixing/spectra/egfp_mcherry_980_32ch.json")
                .toURI());
        ReferenceSet set = ReferenceSet.read(f);
        ReferenceDraft d = ReferenceDraft.from(set);
        assertEquals(
                List.of("EGFP", "mCherry"),
                d.components().stream().map(ReferenceDraft.Component::name).toList());
        assertArrayEquals(set.values()[1], d.components().get(1).values(), 0);
        assertArrayEquals(set.wavelengthsNm(), d.wavelengthsNm(), 0);
        assertEquals(set.detectionBandsNm().length, d.bandsNm().length);
        assertTrue(d.problems("x").isEmpty(), d.problems("x").toString());
    }
}
