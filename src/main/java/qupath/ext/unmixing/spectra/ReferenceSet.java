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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Read-only view of a LUMIC {@code SpectrumCollection} version 1 JSON file (the reference set):
 * K components x C channels, with optional wavelengths and detection bands.
 *
 * <p>Validation follows LUMIC's own {@code SpectrumCollection.load_json} (LUMIC 0.1.0,
 * {@code lumic/spectra.py}), so a file this class reads is a file LUMIC reads. An all-zero row or
 * more components than channels is loadable here, as in LUMIC; {@code Preflight} refuses the former
 * and warns about the latter.
 */
public final class ReferenceSet {

    /** A reference file that cannot be used; the message says why, for the user. */
    public static final class InvalidReferenceSetException extends IOException {
        private static final long serialVersionUID = 1L;

        InvalidReferenceSetException(String message) {
            super(message);
        }

        InvalidReferenceSetException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private static final Set<String> TOP_LEVEL_KEYS =
            Set.of("format", "version", "values", "wavelengths_nm", "detection_bands_nm", "components", "provenance");
    private static final String FORMAT = "lumic-spectrum-collection";

    private final Path path;
    private final String sha256;
    private final List<String> names;
    private final double[][] values;
    private final double[] wavelengths;
    private final double[][] bands;
    private final JsonObject provenance;
    private final List<JsonObject> rowProvenance;

    private ReferenceSet(
            Path path,
            String sha256,
            List<String> names,
            double[][] values,
            double[] wavelengths,
            double[][] bands,
            JsonObject provenance,
            List<JsonObject> rowProvenance) {
        this.path = path;
        this.sha256 = sha256;
        this.names = names;
        this.values = values;
        this.wavelengths = wavelengths;
        this.bands = bands;
        this.provenance = provenance;
        this.rowProvenance = rowProvenance;
    }

    /**
     * Reads and validates a reference file.
     *
     * @throws InvalidReferenceSetException if the file is not a LUMIC version 1 collection
     * @throws IOException if the file cannot be read
     */
    public static ReferenceSet read(Path path) throws IOException {
        byte[] bytes = Files.readAllBytes(path);
        return parse(path, bytes);
    }

    static ReferenceSet parse(Path path, byte[] bytes) throws InvalidReferenceSetException {
        JsonElement root;
        try {
            JsonReader reader = new JsonReader(new StringReader(new String(bytes, StandardCharsets.UTF_8)));
            // LUMIC writes allow_nan=False; Python's json still reads 1e999 as infinity, so
            // overflow is caught below as a nonfinite value rather than as a syntax error.
            reader.setStrictness(Strictness.STRICT);
            root = JsonParser.parseReader(reader);
            if (reader.peek() != com.google.gson.stream.JsonToken.END_DOCUMENT) {
                throw new InvalidReferenceSetException("not valid JSON (text after the end)");
            }
        } catch (InvalidReferenceSetException e) {
            throw e;
        } catch (IOException e) {
            throw new InvalidReferenceSetException("not valid JSON (" + e.getMessage() + ")", e);
        } catch (JsonParseException | IllegalStateException e) {
            throw new InvalidReferenceSetException("not valid JSON (" + e.getMessage() + ")", e);
        }
        if (!root.isJsonObject() || !root.getAsJsonObject().keySet().equals(TOP_LEVEL_KEYS)) {
            throw new InvalidReferenceSetException("expected a complete LUMIC spectrum collection JSON object");
        }
        JsonObject o = root.getAsJsonObject();
        JsonElement format = o.get("format");
        JsonElement version = o.get("version");
        if (!isString(format, FORMAT) || !isIntegerOne(version)) {
            throw new InvalidReferenceSetException("unsupported LUMIC spectrum collection format or version");
        }

        double[][] values = matrix(o.get("values"), "values");
        int k = values.length;
        int c = values[0].length;
        double[] wavelengths = null;
        if (!o.get("wavelengths_nm").isJsonNull()) {
            wavelengths = vector(o.get("wavelengths_nm"), "wavelengths_nm");
            if (wavelengths.length != c) {
                throw new InvalidReferenceSetException("wavelengths_nm must have one value per channel");
            }
            for (double w : wavelengths) {
                if (!(w > 0)) {
                    throw new InvalidReferenceSetException("wavelengths_nm must be positive");
                }
            }
        }
        double[][] bands = null;
        if (!o.get("detection_bands_nm").isJsonNull()) {
            bands = matrix(o.get("detection_bands_nm"), "detection_bands_nm");
            if (bands.length != c || bands[0].length != 2) {
                throw new InvalidReferenceSetException(
                        "detection_bands_nm must hold one [lower, upper] pair per channel");
            }
            for (double[] b : bands) {
                if (!(b[0] > 0) || !(b[1] > 0) || b[1] < b[0]) {
                    throw new InvalidReferenceSetException(
                            "detection_bands_nm must be positive with upper bounds >= lower bounds");
                }
            }
        }

        JsonElement comps = o.get("components");
        if (!comps.isJsonArray() || comps.getAsJsonArray().size() != k) {
            throw new InvalidReferenceSetException("components must contain one object per values row");
        }
        if (!o.get("provenance").isJsonObject()) {
            throw new InvalidReferenceSetException("provenance must be a JSON object");
        }
        List<String> names = new ArrayList<>(k);
        List<JsonObject> rows = new ArrayList<>(k);
        for (JsonElement e : comps.getAsJsonArray()) {
            if (!e.isJsonObject() || !e.getAsJsonObject().keySet().equals(Set.of("name", "provenance"))) {
                throw new InvalidReferenceSetException("each component must contain a name and provenance");
            }
            JsonElement name = e.getAsJsonObject().get("name");
            if (!name.isJsonNull()
                    && !(name.isJsonPrimitive() && name.getAsJsonPrimitive().isString())) {
                throw new InvalidReferenceSetException("component name must be a string or null");
            }
            JsonElement row = e.getAsJsonObject().get("provenance");
            if (!row.isJsonObject()) {
                throw new InvalidReferenceSetException("component provenance must be a JSON object");
            }
            if (row.getAsJsonObject().has("detection_bands_nm")) {
                throw new InvalidReferenceSetException("detection_bands_nm must be stored as a shared axis");
            }
            names.add(name.isJsonNull() ? null : name.getAsString());
            rows.add(row.getAsJsonObject().deepCopy());
        }
        return new ReferenceSet(
                path,
                sha256(bytes),
                Collections.unmodifiableList(names),
                values,
                wavelengths,
                bands,
                o.get("provenance").getAsJsonObject().deepCopy(),
                Collections.unmodifiableList(rows));
    }

    private static boolean isString(JsonElement e, String expected) {
        return e != null
                && e.isJsonPrimitive()
                && e.getAsJsonPrimitive().isString()
                && expected.equals(e.getAsString());
    }

    private static boolean isIntegerOne(JsonElement e) {
        // Python's type(v) is int: a JSON "1.0" or true is rejected.
        return e != null
                && e.isJsonPrimitive()
                && e.getAsJsonPrimitive().isNumber()
                && "1".equals(e.getAsJsonPrimitive().getAsString());
    }

    /** {@code {"dtype": "<f8", "data": [...]}} as a nonempty rectangular matrix. */
    private static double[][] matrix(JsonElement e, String field) throws InvalidReferenceSetException {
        JsonArray rows = data(e, field);
        if (rows.isEmpty() || !rows.get(0).isJsonArray()) {
            throw new InvalidReferenceSetException(field + " must be a nonempty two-dimensional array");
        }
        int cols = rows.get(0).getAsJsonArray().size();
        if (cols == 0) {
            throw new InvalidReferenceSetException(field + " must be a nonempty two-dimensional array");
        }
        double[][] out = new double[rows.size()][];
        for (int i = 0; i < rows.size(); i++) {
            if (!rows.get(i).isJsonArray() || rows.get(i).getAsJsonArray().size() != cols) {
                throw new InvalidReferenceSetException(field + " rows must all have the same length");
            }
            out[i] = numbers(rows.get(i).getAsJsonArray(), field);
        }
        return out;
    }

    private static double[] vector(JsonElement e, String field) throws InvalidReferenceSetException {
        JsonArray arr = data(e, field);
        if (arr.isEmpty()) {
            throw new InvalidReferenceSetException(field + " must not be empty");
        }
        return numbers(arr, field);
    }

    private static JsonArray data(JsonElement e, String field) throws InvalidReferenceSetException {
        if (e == null || !e.isJsonObject()) {
            throw new InvalidReferenceSetException(field + " must be an object with dtype and data");
        }
        JsonObject o = e.getAsJsonObject();
        if (!o.keySet().equals(Set.of("dtype", "data"))
                || !o.get("dtype").isJsonPrimitive()
                || !o.get("data").isJsonArray()) {
            throw new InvalidReferenceSetException(field + " must be an object with dtype and data");
        }
        String dtype = o.get("dtype").getAsString();
        // NumPy dtype.str: byte order, kind, item size; LUMIC accepts u, i and f up to 8 bytes.
        if (!dtype.matches("[<>|=]?[uif][1248]")) {
            throw new InvalidReferenceSetException(field + " has unsupported dtype " + dtype);
        }
        return o.get("data").getAsJsonArray();
    }

    private static double[] numbers(JsonArray arr, String field) throws InvalidReferenceSetException {
        double[] out = new double[arr.size()];
        for (int i = 0; i < out.length; i++) {
            JsonElement v = arr.get(i);
            if (!v.isJsonPrimitive() || !v.getAsJsonPrimitive().isNumber()) {
                throw new InvalidReferenceSetException(field + " must hold only numbers");
            }
            double d = Double.parseDouble(v.getAsJsonPrimitive().getAsString());
            if (!Double.isFinite(d)) {
                throw new InvalidReferenceSetException(field + " must be finite");
            }
            out[i] = d;
        }
        return out;
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** @return the file this set was read from */
    public Path path() {
        return path;
    }

    /** @return the file name without {@code .json}, used in output names */
    public String name() {
        String f = path.getFileName().toString();
        return f.toLowerCase(Locale.ROOT).endsWith(".json") ? f.substring(0, f.length() - 5) : f;
    }

    /** @return SHA-256 of the file bytes, lowercase hex */
    public String sha256() {
        return sha256;
    }

    /** @return number of components (K) */
    public int nComponents() {
        return values.length;
    }

    /** @return number of channels (C) */
    public int nChannels() {
        return values[0].length;
    }

    /** @return component names as stored; an entry may be null */
    public List<String> names() {
        return names;
    }

    /** @return the name of component {@code i}, or "Component i+1" when unnamed */
    public String displayName(int i) {
        String n = names.get(i);
        return n == null || n.isBlank() ? "Component " + (i + 1) : n;
    }

    /** @return a copy of the K x C values, raw (not normalized) */
    public double[][] values() {
        double[][] copy = new double[values.length][];
        for (int i = 0; i < values.length; i++) {
            copy[i] = values[i].clone();
        }
        return copy;
    }

    /** @return channel centers in nm, or null when unknown */
    public double[] wavelengthsNm() {
        return wavelengths == null ? null : wavelengths.clone();
    }

    /** @return C x 2 detection bands in nm, or null when unknown */
    public double[][] detectionBandsNm() {
        if (bands == null) {
            return null;
        }
        double[][] copy = new double[bands.length][];
        for (int i = 0; i < bands.length; i++) {
            copy[i] = bands[i].clone();
        }
        return copy;
    }

    /** @return indices of components whose every value is 0 */
    public List<Integer> allZeroComponents() {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < values.length; i++) {
            boolean zero = true;
            for (double v : values[i]) {
                if (v != 0) {
                    zero = false;
                    break;
                }
            }
            if (zero) {
                out.add(i);
            }
        }
        return out;
    }

    /** @return a copy of the collection provenance */
    public JsonObject provenance() {
        return provenance.deepCopy();
    }

    /** @return a copy of component {@code i}'s provenance */
    public JsonObject rowProvenance(int i) {
        return rowProvenance.get(i).deepCopy();
    }

    /** Row provenance key: the exposure of each channel in ms when the component was measured. */
    public static final String KEY_EXPOSURES = "exposures_ms";

    /** Row provenance key: the offset subtracted from each channel before the component was measured. */
    public static final String KEY_OFFSET = "offset";

    /**
     * @return K rows of C exposures in ms ({@link #KEY_EXPOSURES}); a row is null when that
     *     component's exposures are not recorded, or not one positive number per channel (sets
     *     saved before exposures were recorded load with every row null)
     */
    public double[][] componentExposuresMs() {
        double[][] out = new double[values.length][];
        for (int i = 0; i < out.length; i++) {
            double[] v = rowNumbers(i, KEY_EXPOSURES);
            boolean ok = v != null;
            for (int c = 0; ok && c < v.length; c++) {
                ok = v[c] > 0;
            }
            out[i] = ok ? v : null;
        }
        return out;
    }

    /** Row provenance key: true for a component without an exposure (a library curve: signal per unit time). */
    public static final String KEY_EXPOSURE_FREE = "exposure_free";

    /** Row {@code source} values of library curves, exposure-free when no exposures are recorded. */
    private static final Set<String> LIBRARY_SOURCES = Set.of("lumic_bundled", "fpbase_download", "user_csv");

    /**
     * @return per component, true when it is exposure-free: {@link #KEY_EXPOSURE_FREE} is true, or
     *     it has no recorded exposures and its {@code source} is a library curve (sets saved before
     *     the flag existed)
     */
    public boolean[] componentExposureFree() {
        double[][] recorded = componentExposuresMs();
        boolean[] out = new boolean[values.length];
        for (int i = 0; i < out.length; i++) {
            JsonObject row = rowProvenance.get(i);
            JsonElement flag = row.get(KEY_EXPOSURE_FREE);
            if (flag != null
                    && flag.isJsonPrimitive()
                    && flag.getAsJsonPrimitive().isBoolean()) {
                out[i] = flag.getAsBoolean();
            } else {
                JsonElement src = row.get("source");
                out[i] = recorded[i] == null
                        && src != null
                        && src.isJsonPrimitive()
                        && LIBRARY_SOURCES.contains(src.getAsString());
            }
        }
        return out;
    }

    /** @return the offset subtracted from component {@code i} before it was measured, or null when none is recorded */
    public double[] componentOffset(int i) {
        return rowNumbers(i, KEY_OFFSET);
    }

    /** @return C finite numbers under {@code key} in row {@code i}'s provenance, or null */
    private double[] rowNumbers(int i, String key) {
        JsonElement e = rowProvenance.get(i).get(key);
        if (e == null || !e.isJsonArray() || e.getAsJsonArray().size() != nChannels()) {
            return null;
        }
        double[] v = new double[nChannels()];
        for (int c = 0; c < v.length; c++) {
            JsonElement x = e.getAsJsonArray().get(c);
            if (!x.isJsonPrimitive() || !x.getAsJsonPrimitive().isNumber()) {
                return null;
            }
            v[c] = x.getAsDouble();
            if (!Double.isFinite(v[c])) {
                return null;
            }
        }
        return v;
    }

    /** @return channel names recorded in {@code provenance.image.channel_names}, or null */
    public List<String> recordedChannelNames() {
        JsonObject image = recordedImage();
        if (image == null
                || !image.has("channel_names")
                || !image.get("channel_names").isJsonArray()) {
            return null;
        }
        List<String> out = new ArrayList<>();
        for (JsonElement e : image.getAsJsonArray("channel_names")) {
            out.add(e.isJsonNull() ? null : e.getAsString());
        }
        return out;
    }

    /** @return pixel type recorded in {@code provenance.image.pixel_type}, or null */
    public String recordedPixelType() {
        JsonObject image = recordedImage();
        if (image == null
                || !image.has("pixel_type")
                || !image.get("pixel_type").isJsonPrimitive()) {
            return null;
        }
        return image.get("pixel_type").getAsString();
    }

    private JsonObject recordedImage() {
        JsonElement image = provenance.get("image");
        return image != null && image.isJsonObject() ? image.getAsJsonObject() : null;
    }
}
