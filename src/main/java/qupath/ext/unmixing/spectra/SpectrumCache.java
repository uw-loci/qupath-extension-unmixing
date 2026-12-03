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

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Emission curves the reference builders can use: LUMIC's bundled curves, curves downloaded
 * from FPbase and the user's own CSV files. Cached curves are written in LUMIC's offline CSV
 * format under alphanumeric keys, so every source loads through LUMIC's
 * {@code load_offline_emission_spectrum(key, directory=...)}.
 */
public final class SpectrumCache {

    private static final Logger logger = LoggerFactory.getLogger(SpectrumCache.class);

    /** Header LUMIC's offline curves use (it skips the first line). */
    public static final String CSV_HEADER = "wavelength_nm,relative_emission";

    /** Byte-order mark some editors put at the start of a CSV file. */
    private static final char BOM = (char) 0xFEFF;

    public static final String SOURCE_BUNDLED = "lumic_bundled";
    public static final String SOURCE_FPBASE = "fpbase_download";
    public static final String SOURCE_USER = "user_csv";

    /** Date LUMIC 0.1.0's bundled curves were retrieved from FPbase. */
    public static final String BUNDLED_RETRIEVED = "2026-09-30";

    private static final Gson GSON =
            new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    /**
     * One curve.
     *
     * @param key LUMIC curve name (lowercase letters and digits)
     * @param displayName name shown to the user
     * @param source {@link #SOURCE_BUNDLED}, {@link #SOURCE_FPBASE} or {@link #SOURCE_USER}
     * @param directory folder holding {@code <key>_emission.csv}; null for LUMIC's own folder
     * @param provenance row-provenance entries for a reference built from this curve
     * @param note one line saying where the curve came from
     */
    public record Curve(
            String key,
            String displayName,
            String source,
            Path directory,
            Map<String, Object> provenance,
            String note) {}

    private final Path root;
    private final Clock clock;

    /** @param root cache folder; {@code fpbase/} and {@code user/} are created on first write */
    public SpectrumCache(Path root) {
        this(root, Clock.systemUTC());
    }

    SpectrumCache(Path root, Clock clock) {
        this.root = Objects.requireNonNull(root);
        this.clock = Objects.requireNonNull(clock);
    }

    public Path root() {
        return root;
    }

    public Path fpbaseDir() {
        return root.resolve("fpbase");
    }

    public Path userDir() {
        return root.resolve("user");
    }

    /** @return LUMIC 0.1.0's four bundled curves (FPbase snapshot of 2026-09-30) */
    public static List<Curve> bundled() {
        return List.of(
                bundledCurve("ebfp2", "EBFP2", 14, 400, 600),
                bundledCurve("egfp", "EGFP", 18, 463, 700),
                bundledCurve("mcherry", "mCherry", 80, 550, 800),
                bundledCurve("mneptune", "mNeptune", 104, 542, 763));
    }

    private static Curve bundledCurve(String key, String name, int id, int lo, int hi) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("fpbase_spectrum_id", id);
        p.put("url", "https://www.fpbase.org/protein/" + key + "/");
        p.put("retrieved_utc", BUNDLED_RETRIEVED);
        p.put("curve_range_nm", List.of(lo, hi));
        return new Curve(
                key, name, SOURCE_BUNDLED, null, Map.copyOf(p), "LUMIC bundled (FPbase, " + BUNDLED_RETRIEVED + ")");
    }

    /** @return bundled curves first, then cached downloads and user curves by display name */
    public List<Curve> list() throws IOException {
        List<Curve> cached = new ArrayList<>();
        cached.addAll(readSidecars(fpbaseDir(), "fpbase"));
        cached.addAll(readSidecars(userDir(), "user"));
        cached.sort(Comparator.comparing((Curve c) -> c.displayName().toLowerCase(Locale.ROOT))
                .thenComparing(Curve::key));
        List<Curve> out = new ArrayList<>(bundled());
        out.addAll(cached);
        return out;
    }

    /** @return the curve with this key, bundled or cached */
    public Optional<Curve> find(String key) throws IOException {
        for (Curve c : list()) {
            if (c.key().equals(key)) {
                return Optional.of(c);
            }
        }
        return Optional.empty();
    }

    /**
     * Copies a user's emission curve into the cache in LUMIC's format. The file is comma
     * separated, with wavelength and emission in its first two columns and an optional header
     * line (FPbase's CSV export works as is).
     *
     * @throws IOException naming the file and line when the curve is not usable
     */
    public Curve addUserCsv(Path csv) throws IOException {
        String fileName = String.valueOf(csv.getFileName());
        byte[] original = Files.readAllBytes(csv);
        List<String> lines =
                new String(original, StandardCharsets.UTF_8).lines().toList();
        List<double[]> rows = new ArrayList<>();
        List<Integer> lineNumbers = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (i == 0 && !line.isEmpty() && line.charAt(0) == BOM) {
                line = line.substring(1);
            }
            if (line.isBlank()) {
                continue;
            }
            double[] row = parseRow(line);
            if (row == null) {
                if (rows.isEmpty() && i == firstNonBlank(lines)) {
                    continue; // header
                }
                throw new IOException(String.format(
                        Locale.ROOT, "%s, line %d: expected wavelength and emission columns.", fileName, i + 1));
            }
            rows.add(row);
            lineNumbers.add(i + 1);
        }
        if (rows.size() < 2) {
            throw new IOException(String.format(
                    Locale.ROOT,
                    "%s: an emission curve needs at least two wavelength rows; found %d.",
                    fileName,
                    rows.size()));
        }
        double[] w = new double[rows.size()];
        double[] v = new double[rows.size()];
        for (int i = 0; i < w.length; i++) {
            w[i] = rows.get(i)[0];
            v[i] = rows.get(i)[1];
            if (!Double.isFinite(w[i]) || !Double.isFinite(v[i])) {
                throw new IOException(String.format(
                        Locale.ROOT,
                        "%s, line %d: wavelength and emission must be finite numbers.",
                        fileName,
                        lineNumbers.get(i)));
            }
            if (v[i] < 0) {
                throw new IOException(String.format(
                        Locale.ROOT,
                        "%s, line %d: emission cannot be negative (%s).",
                        fileName,
                        lineNumbers.get(i),
                        format(v[i])));
            }
            if (i > 0 && w[i] <= w[i - 1]) {
                throw new IOException(String.format(
                        Locale.ROOT,
                        "%s, line %d: wavelengths must increase from row to row (%s nm after %s nm).",
                        fileName,
                        lineNumbers.get(i),
                        format(w[i]),
                        format(w[i - 1])));
            }
        }
        String text = toCsv(w, v);
        String sha = sha256(text.getBytes(StandardCharsets.UTF_8));
        String key = "user" + sha.substring(0, 10);
        Path dir = userDir();
        Files.createDirectories(dir);
        writeAtomically(dir.resolve(key + "_emission.csv"), text);
        String name = fileName.toLowerCase(Locale.ROOT).endsWith(".csv")
                ? fileName.substring(0, fileName.length() - 4)
                : fileName;
        JsonObject side = new JsonObject();
        side.addProperty("key", key);
        side.addProperty("name", name);
        side.addProperty("source", SOURCE_USER);
        side.addProperty("original_path", csv.toAbsolutePath().toString());
        side.addProperty("original_sha256", sha256(original));
        side.addProperty("sha256", sha);
        side.add("curve_range_nm", range(w));
        side.addProperty("added_utc", now());
        writeAtomically(dir.resolve(key + ".json"), GSON.toJson(side));
        logger.info("Added user curve {} as {} ({} samples)", fileName, key, w.length);
        return fromSidecar(side, dir);
    }

    /** Writes a downloaded FPbase curve and its sidecar; returns the cached curve. */
    public Curve storeFpbase(FpbaseClient.Spectrum s) throws IOException {
        String problem = curveProblem(s.wavelengthsNm(), s.values());
        if (problem != null) {
            throw new IOException("Spectrum " + s.id() + " cannot be cached: " + problem);
        }
        String key = "fpbase" + s.id();
        String text = toCsv(s.wavelengthsNm(), s.values());
        Path dir = fpbaseDir();
        Files.createDirectories(dir);
        writeAtomically(dir.resolve(key + "_emission.csv"), text);
        JsonObject side = new JsonObject();
        side.addProperty("key", key);
        side.addProperty("name", s.name());
        side.addProperty("source", SOURCE_FPBASE);
        side.addProperty("fpbase_spectrum_id", s.id());
        side.addProperty("slug", s.slug());
        side.addProperty("category", s.category());
        side.addProperty("url", s.url());
        side.addProperty("retrieved_utc", s.retrievedUtc());
        side.addProperty("endpoint", FpbaseClient.ENDPOINT.toString());
        side.addProperty("sha256", sha256(text.getBytes(StandardCharsets.UTF_8)));
        side.add("curve_range_nm", range(s.wavelengthsNm()));
        writeAtomically(dir.resolve(key + ".json"), GSON.toJson(side));
        logger.info("Cached FPbase spectrum {} ({}) as {}", s.id(), s.name(), key);
        return fromSidecar(side, dir);
    }

    /** @return {@code fpbase/catalog.json} */
    public Path catalogFile() {
        return fpbaseDir().resolve("catalog.json");
    }

    /** Saves FPbase's spectrum list with the time and address it came from. */
    public void saveCatalog(List<FpbaseClient.Entry> entries) throws IOException {
        JsonObject o = new JsonObject();
        o.addProperty("endpoint", FpbaseClient.ENDPOINT.toString());
        o.addProperty("retrieved_utc", now());
        JsonArray arr = new JsonArray();
        for (FpbaseClient.Entry e : entries) {
            JsonObject j = new JsonObject();
            j.addProperty("id", e.id());
            j.addProperty("name", e.name());
            j.addProperty("category", e.category());
            j.addProperty("slug", e.slug());
            arr.add(j);
        }
        o.add("entries", arr);
        Files.createDirectories(fpbaseDir());
        writeAtomically(catalogFile(), GSON.toJson(o));
    }

    /** @return the saved spectrum list, or empty when none was saved or it cannot be read */
    public Optional<List<FpbaseClient.Entry>> loadCatalog() throws IOException {
        Path f = catalogFile();
        if (!Files.isRegularFile(f)) {
            return Optional.empty();
        }
        try {
            JsonObject o = JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            List<FpbaseClient.Entry> out = new ArrayList<>();
            for (JsonElement e : o.getAsJsonArray("entries")) {
                JsonObject j = e.getAsJsonObject();
                out.add(new FpbaseClient.Entry(
                        j.get("id").getAsInt(), j.get("name").getAsString(), str(j, "category"), str(j, "slug")));
            }
            return Optional.of(out);
        } catch (RuntimeException e) {
            logger.warn("Ignoring an unreadable FPbase list {}: {}", f, e.toString());
            return Optional.empty();
        }
    }

    /** @return null when LUMIC can load this curve, otherwise the reason it cannot */
    static String curveProblem(double[] w, double[] v) {
        if (w == null || v == null || w.length != v.length) {
            return "wavelengths and values differ in length";
        }
        if (w.length < 2) {
            return "fewer than two samples";
        }
        for (int i = 0; i < w.length; i++) {
            if (!Double.isFinite(w[i]) || !Double.isFinite(v[i])) {
                return "a value is not a finite number";
            }
            if (v[i] < 0) {
                return "a negative emission value";
            }
            if (i > 0 && w[i] <= w[i - 1]) {
                return "wavelengths do not increase";
            }
        }
        return null;
    }

    /** LUMIC's offline CSV: header, then one {@code wavelength,value} row per sample. */
    static String toCsv(double[] w, double[] v) {
        StringBuilder sb = new StringBuilder(CSV_HEADER).append('\n');
        for (int i = 0; i < w.length; i++) {
            sb.append(format(w[i])).append(',').append(format(v[i])).append('\n');
        }
        return sb.toString();
    }

    /** Shortest text that reads back as the same double; locale-independent. */
    static String format(double d) {
        if (d == Math.rint(d) && Math.abs(d) < 1e15) {
            return Long.toString((long) d);
        }
        return Double.toString(d);
    }

    private List<Curve> readSidecars(Path dir, String prefix) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        List<Curve> out = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : files.sorted().toList()) {
                String n = String.valueOf(f.getFileName());
                if (!n.startsWith(prefix) || !n.endsWith(".json")) {
                    continue;
                }
                try {
                    JsonObject side = JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8))
                            .getAsJsonObject();
                    Curve c = fromSidecar(side, dir);
                    if (!Files.isRegularFile(dir.resolve(c.key() + "_emission.csv"))) {
                        logger.warn("Curve file for {} is missing; skipped", c.key());
                        continue;
                    }
                    out.add(c);
                } catch (RuntimeException e) {
                    logger.warn("Skipping an unreadable curve description {}: {}", f, e.toString());
                }
            }
        }
        return out;
    }

    private static Curve fromSidecar(JsonObject side, Path dir) {
        String key = side.get("key").getAsString();
        if (!key.matches("[a-z0-9]+")) {
            throw new IllegalArgumentException("curve key is not lowercase alphanumeric: " + key);
        }
        String source = str(side, "source");
        Map<String, Object> p = new LinkedHashMap<>();
        if (SOURCE_FPBASE.equals(source)) {
            p.put("fpbase_spectrum_id", side.get("fpbase_spectrum_id").getAsInt());
            p.put("url", str(side, "url"));
            p.put("retrieved_utc", str(side, "retrieved_utc"));
        } else {
            p.put("original_path", str(side, "original_path"));
        }
        p.put("curve_sha256", str(side, "sha256"));
        JsonArray r = side.getAsJsonArray("curve_range_nm");
        if (r != null && r.size() == 2) {
            p.put("curve_range_nm", List.of(r.get(0).getAsDouble(), r.get(1).getAsDouble()));
        }
        p.values().removeIf(Objects::isNull);
        String note;
        if (SOURCE_FPBASE.equals(source)) {
            String when = str(side, "retrieved_utc");
            note = "Downloaded from fpbase.org, " + (when == null ? "date unknown" : when.substring(0, 10));
        } else {
            note = "Your file: " + str(side, "original_path");
        }
        return new Curve(key, str(side, "name"), source, dir, Map.copyOf(p), note);
    }

    private static JsonArray range(double[] w) {
        JsonArray a = new JsonArray();
        a.add(w[0]);
        a.add(w[w.length - 1]);
        return a;
    }

    private static double[] parseRow(String line) {
        String[] parts = line.split(",", -1);
        if (parts.length < 2) {
            return null;
        }
        try {
            return new double[] {Double.parseDouble(parts[0].strip()), Double.parseDouble(parts[1].strip())};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int firstNonBlank(List<String> lines) {
        for (int i = 0; i < lines.size(); i++) {
            String l = lines.get(i);
            if (!(i == 0 ? l.replace(String.valueOf(BOM), "") : l).isBlank()) {
                return i;
            }
        }
        return -1;
    }

    private static String str(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e == null || e.isJsonNull() ? null : e.getAsString();
    }

    private String now() {
        return Instant.now(clock).truncatedTo(ChronoUnit.SECONDS).toString();
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void writeAtomically(Path target, String text) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.writeString(tmp, text, StandardCharsets.UTF_8);
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
