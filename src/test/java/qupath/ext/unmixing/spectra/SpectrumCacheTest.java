/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.spectra;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SpectrumCacheTest {

    @TempDir
    Path dir;

    private SpectrumCache cache() {
        return new SpectrumCache(dir.resolve("spectra-cache"), FpbaseClientTest.CLOCK);
    }

    private static FpbaseClient.Spectrum egfp() throws IOException {
        return new FpbaseClient(new FpbaseClientTest.Recorded("spectrum_18_response.json"), FpbaseClientTest.CLOCK)
                .fetchEmission(18);
    }

    private static double[][] readCsv(Path csv) throws IOException {
        List<String> lines = Files.readAllLines(csv, StandardCharsets.UTF_8);
        assertEquals(SpectrumCache.CSV_HEADER, lines.get(0));
        double[][] out = new double[2][lines.size() - 1];
        for (int i = 1; i < lines.size(); i++) {
            String[] p = lines.get(i).split(",");
            out[0][i - 1] = Double.parseDouble(p[0]);
            out[1][i - 1] = Double.parseDouble(p[1]);
        }
        return out;
    }

    @Test
    void downloadedCurveReadsBackExactly() throws IOException {
        FpbaseClient.Spectrum s = egfp();
        SpectrumCache.Curve c = cache().storeFpbase(s);
        assertEquals("fpbase18", c.key());
        assertEquals("EGFP", c.displayName());
        assertEquals(SpectrumCache.SOURCE_FPBASE, c.source());
        assertEquals(dir.resolve("spectra-cache/fpbase"), c.directory());
        assertEquals("Downloaded from fpbase.org, 2026-12-02", c.note());
        double[][] back = readCsv(c.directory().resolve("fpbase18_emission.csv"));
        assertArrayEquals(s.wavelengthsNm(), back[0]);
        assertArrayEquals(s.values(), back[1]);
        assertEquals(18, c.provenance().get("fpbase_spectrum_id"));
        assertEquals("https://www.fpbase.org/spectra/?s=18", c.provenance().get("url"));
        assertEquals("2026-12-02T14:00:00Z", c.provenance().get("retrieved_utc"));
        assertEquals(List.of(463.0, 700.0), c.provenance().get("curve_range_nm"));
        String sha = SpectrumCache.sha256(Files.readAllBytes(c.directory().resolve("fpbase18_emission.csv")));
        assertEquals(sha, c.provenance().get("curve_sha256"));
    }

    @Test
    void downloadedCurveMatchesTheCommittedLumicFixtureByteForByte() throws IOException {
        // The pytest test_spectrum_cache_format.py loads this same fixture with LUMIC.
        SpectrumCache.Curve c = cache().storeFpbase(egfp());
        assertEquals(
                FpbaseClientTest.fixture("fpbase18_emission.csv"),
                Files.readString(c.directory().resolve("fpbase18_emission.csv"), StandardCharsets.UTF_8));
    }

    @Test
    void listPutsBundledFirstAndFindsCachedCurves() throws IOException {
        SpectrumCache cache = cache();
        cache.storeFpbase(egfp());
        Path csv = dir.resolve("Aardvark dye.csv");
        Files.writeString(csv, "500,1\n510,2\n");
        SpectrumCache.Curve user = cache.addUserCsv(csv);
        List<String> keys = cache.list().stream().map(SpectrumCache.Curve::key).toList();
        assertEquals(List.of("ebfp2", "egfp", "mcherry", "mneptune", user.key(), "fpbase18"), keys);
        assertEquals("EGFP", cache.find("fpbase18").orElseThrow().displayName());
        assertTrue(cache.find("egfp").isPresent());
        assertTrue(cache.find("nope").isEmpty());
    }

    @Test
    void bundledCurvesAreLumics() {
        List<SpectrumCache.Curve> b = SpectrumCache.bundled();
        assertEquals(
                List.of("EBFP2", "EGFP", "mCherry", "mNeptune"),
                b.stream().map(SpectrumCache.Curve::displayName).toList());
        SpectrumCache.Curve egfp = b.get(1);
        assertNull(egfp.directory());
        assertEquals(18, egfp.provenance().get("fpbase_spectrum_id"));
        assertEquals("LUMIC bundled (FPbase, 2026-09-30)", egfp.note());
    }

    @Test
    void everyKeyIsLowercaseAlphanumeric() throws IOException {
        SpectrumCache cache = cache();
        cache.storeFpbase(egfp());
        Path csv = dir.resolve("My Dye (v2).csv");
        Files.writeString(csv, "500,1\n510,2\n");
        cache.addUserCsv(csv);
        for (SpectrumCache.Curve c : cache.list()) {
            assertTrue(c.key().matches("[a-z0-9]+"), c.key());
        }
    }

    @Test
    void userCsvWithHeaderAndBomIsCached() throws IOException {
        Path csv = dir.resolve("mydye.csv");
        Files.writeString(csv, (char) 0xFEFF + "wavelength,MyDye em,extra\n\n500, 0.5 ,x\n501,1\n502,0\n");
        SpectrumCache.Curve c = cache().addUserCsv(csv);
        assertTrue(c.key().matches("user[0-9a-f]{10}"), c.key());
        assertEquals("mydye", c.displayName());
        assertEquals(SpectrumCache.SOURCE_USER, c.source());
        assertEquals("Your file: " + csv.toAbsolutePath(), c.note());
        assertEquals(csv.toAbsolutePath().toString(), c.provenance().get("original_path"));
        assertEquals(
                "wavelength_nm,relative_emission\n500,0.5\n501,1\n502,0\n",
                Files.readString(c.directory().resolve(c.key() + "_emission.csv")));
        assertFalse(c.provenance().containsKey("url"));
    }

    @Test
    void sameCurveGivesTheSameKey() throws IOException {
        Path a = dir.resolve("a.csv");
        Path b = dir.resolve("b.csv");
        Files.writeString(a, "500,1\n510,2\n");
        Files.writeString(b, "w,e\n500.0,1.0\n510,2\n");
        assertEquals(cache().addUserCsv(a).key(), cache().addUserCsv(b).key());
    }

    @Test
    void badUserCsvNamesTheLine() throws IOException {
        Map<String, String> cases = Map.of(
                "500,1\n510,2\nfive hundred,3\n", "bad.csv, line 3: expected wavelength and emission columns.",
                "w,e\n500\n510,2\n", "bad.csv, line 2: expected wavelength and emission columns.",
                "500,1\n510,2\n505,3\n",
                        "bad.csv, line 3: wavelengths must increase from row to row (505 nm after 510 nm).",
                "500,1\n510,-0.5\n", "bad.csv, line 2: emission cannot be negative (-0.5).",
                "500,1\n510,NaN\n", "bad.csv, line 2: wavelength and emission must be finite numbers.",
                "w,e\n500,1\n", "bad.csv: an emission curve needs at least two wavelength rows; found 1.");
        for (var e : cases.entrySet()) {
            Path csv = dir.resolve("bad.csv");
            Files.writeString(csv, e.getKey());
            IOException ex = assertThrows(IOException.class, () -> cache().addUserCsv(csv), e.getKey());
            assertEquals(e.getValue(), ex.getMessage());
        }
        assertFalse(Files.exists(dir.resolve("spectra-cache/user")), "nothing cached from a bad file");
    }

    @Test
    void catalogRoundTrip() throws IOException {
        SpectrumCache cache = cache();
        assertTrue(cache.loadCatalog().isEmpty());
        List<FpbaseClient.Entry> cat = new FpbaseClient(
                        new FpbaseClientTest.Recorded("catalog_response.json"), FpbaseClientTest.CLOCK)
                .catalog();
        cache.saveCatalog(cat);
        assertEquals(cat, cache.loadCatalog().orElseThrow());
        String text = Files.readString(cache.catalogFile());
        assertTrue(text.contains("\"retrieved_utc\": \"2026-12-02T14:00:00Z\""), text);
        assertTrue(text.contains("\"endpoint\": \"https://www.fpbase.org/graphql/\""), text);
        Files.writeString(cache.catalogFile(), "{broken");
        assertTrue(cache.loadCatalog().isEmpty());
    }

    @Test
    void brokenOrOrphanedSidecarsAreSkipped() throws IOException {
        SpectrumCache cache = cache();
        SpectrumCache.Curve c = cache.storeFpbase(egfp());
        Files.writeString(c.directory().resolve("fpbase99.json"), "{not json");
        assertEquals(5, cache.list().size());
        Files.delete(c.directory().resolve("fpbase18_emission.csv"));
        assertEquals(4, cache.list().size());
    }

    @Test
    void numbersAreWrittenWithoutLocale() {
        assertEquals("463", SpectrumCache.format(463.0));
        assertEquals("0.0027000000700354576", SpectrumCache.format(0.0027000000700354576));
        assertEquals("1.0E-7", SpectrumCache.format(1e-7));
    }
}
