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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Reads the fixtures written by {@code harness/make_reference_fixtures.py}: valid ones were written
 * by LUMIC's own {@code save_json}; {@code fixtures.json} says which must be refused, and the same
 * manifest drives {@code test_reference_fixtures.py} against LUMIC's {@code load_json}.
 */
class ReferenceSetTest {

    // Non-ASCII built from code points: the source stays ASCII (checkAsciiOnly).
    private static final String GRUEN_DYE = "Gr" + (char) 0xFC + "n " + (char) 0xB5 + "-dye";
    private static final String CELL = new String(new char[] {(char) 0x7D30, (char) 0x80DE});

    private static Path fixture(String name) throws URISyntaxException {
        var url = ReferenceSetTest.class.getClassLoader().getResource("qupath/ext/unmixing/spectra/" + name);
        if (url == null) {
            throw new IllegalStateException("Missing fixture " + name);
        }
        return Path.of(url.toURI());
    }

    private static JsonObject json(String name) throws Exception {
        return JsonParser.parseString(Files.readString(fixture(name), StandardCharsets.UTF_8))
                .getAsJsonObject();
    }

    private static double[] hexRow(JsonArray a) {
        double[] out = new double[a.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = Double.parseDouble(a.get(i).getAsString());
        }
        return out;
    }

    private static void assertBitEqual(double[] expected, double[] actual) {
        assertEquals(expected.length, actual.length);
        for (int i = 0; i < expected.length; i++) {
            assertEquals(Double.doubleToLongBits(expected[i]), Double.doubleToLongBits(actual[i]), "index " + i);
        }
    }

    @Test
    void manifestValidityMatchesLumic() throws Exception {
        JsonArray manifest = JsonParser.parseString(Files.readString(fixture("fixtures.json")))
                .getAsJsonArray();
        assertTrue(manifest.size() >= 10);
        List<String> wrong = new ArrayList<>();
        for (JsonElement e : manifest) {
            String file = e.getAsJsonObject().get("file").getAsString();
            boolean valid = e.getAsJsonObject().get("valid").getAsBoolean();
            boolean read;
            try {
                ReferenceSet.read(fixture(file));
                read = true;
            } catch (ReferenceSet.InvalidReferenceSetException ex) {
                read = false;
            }
            if (read != valid) {
                wrong.add(file + (valid ? " was refused" : " was accepted"));
            }
        }
        assertEquals(List.of(), wrong);
    }

    @Test
    void valuesWavelengthsAndBandsReadBackBitForBit() throws Exception {
        for (String stem : List.of(
                "egfp_mcherry_980_32ch", "nonascii_null_wavelengths", "zero_row", "more_components_than_channels")) {
            ReferenceSet set = ReferenceSet.read(fixture(stem + ".json"));
            JsonObject expected = json(stem + ".expected.json");
            JsonArray rows = expected.getAsJsonArray("values_hex");
            assertEquals(rows.size(), set.nComponents(), stem);
            double[][] values = set.values();
            for (int i = 0; i < rows.size(); i++) {
                assertBitEqual(hexRow(rows.get(i).getAsJsonArray()), values[i]);
            }
            if (expected.get("wavelengths_hex").isJsonNull()) {
                assertNull(set.wavelengthsNm(), stem);
            } else {
                assertBitEqual(hexRow(expected.getAsJsonArray("wavelengths_hex")), set.wavelengthsNm());
            }
            if (expected.get("bands_hex").isJsonNull()) {
                assertNull(set.detectionBandsNm(), stem);
            } else {
                JsonArray bands = expected.getAsJsonArray("bands_hex");
                for (int c = 0; c < bands.size(); c++) {
                    assertBitEqual(hexRow(bands.get(c).getAsJsonArray()), set.detectionBandsNm()[c]);
                }
            }
            assertEquals(expected.get("sha256").getAsString(), set.sha256(), stem + " SHA-256");
        }
    }

    @Test
    void nonAsciiAndNullNamesSurvive() throws Exception {
        ReferenceSet set = ReferenceSet.read(fixture("nonascii_null_wavelengths.json"));
        assertEquals(GRUEN_DYE, set.names().get(0));
        assertNull(set.names().get(1));
        assertEquals("Component 2", set.displayName(1));
        assertEquals(CELL, set.displayName(2));
        assertEquals(3, set.nChannels());
        assertNull(set.wavelengthsNm());
        assertEquals("nonascii_null_wavelengths", set.name());
    }

    @Test
    void provenanceRecordsAreReadable() throws Exception {
        ReferenceSet set = ReferenceSet.read(fixture("egfp_mcherry_980_32ch.json"));
        assertEquals(List.of("EGFP", "mCherry"), set.names());
        assertEquals(32, set.nChannels());
        assertEquals("UINT16", set.recordedPixelType());
        assertEquals("415 nm", set.recordedChannelNames().get(0));
        assertEquals(32, set.recordedChannelNames().size());
        assertEquals("lumic_bundled", set.rowProvenance(0).get("source").getAsString());
        assertNull(ReferenceSet.read(fixture("zero_row.json")).recordedChannelNames());
    }

    @Test
    void allZeroComponentsAreFound() throws Exception {
        assertEquals(List.of(1), ReferenceSet.read(fixture("zero_row.json")).allZeroComponents());
        assertEquals(
                List.of(),
                ReferenceSet.read(fixture("egfp_mcherry_980_32ch.json")).allZeroComponents());
    }

    @Test
    void refusalsSayWhy() throws Exception {
        assertEquals(
                "expected a complete LUMIC spectrum collection JSON object",
                assertThrows(
                                ReferenceSet.InvalidReferenceSetException.class,
                                () -> ReferenceSet.read(fixture("bad_extra_key.json")))
                        .getMessage());
        assertEquals(
                "values must be finite",
                assertThrows(
                                ReferenceSet.InvalidReferenceSetException.class,
                                () -> ReferenceSet.read(fixture("bad_nonfinite.json")))
                        .getMessage());
        assertEquals(
                "detection_bands_nm must be stored as a shared axis",
                assertThrows(
                                ReferenceSet.InvalidReferenceSetException.class,
                                () -> ReferenceSet.read(fixture("bad_row_bands.json")))
                        .getMessage());
    }

    @Test
    void trailingTextAndMissingFilesAreDistinguished() throws Exception {
        Path dir = Files.createTempDirectory("refs");
        Path p = dir.resolve("t.json");
        Files.writeString(p, Files.readString(fixture("zero_row.json")) + " {}");
        assertThrows(ReferenceSet.InvalidReferenceSetException.class, () -> ReferenceSet.read(p));
        IOException missing = assertThrows(IOException.class, () -> ReferenceSet.read(dir.resolve("none.json")));
        assertTrue(!(missing instanceof ReferenceSet.InvalidReferenceSetException));
    }

    @Test
    void returnedArraysAreCopies() throws Exception {
        ReferenceSet set = ReferenceSet.read(fixture("zero_row.json"));
        set.values()[0][0] = -1;
        set.wavelengthsNm()[0] = -1;
        assertTrue(set.values()[0][0] > 0);
        assertArrayEquals(new double[] {500, 520, 540, 560}, set.wavelengthsNm());
    }
}
