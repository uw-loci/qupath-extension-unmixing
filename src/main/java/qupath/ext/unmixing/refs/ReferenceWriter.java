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

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.apposed.appose.NDArray;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.unmixing.service.ApposeArrays;
import qupath.ext.unmixing.spectra.ReferenceSet;

/**
 * Saves a {@link ReferenceDraft} with LUMIC's own writer ({@code save_references.py}), so every
 * reference file is exactly LUMIC's format. Never overwrites silently.
 */
public final class ReferenceWriter {

    private static final Logger logger = LoggerFactory.getLogger(ReferenceWriter.class);

    private ReferenceWriter() {}

    /**
     * Writes the draft's included components to {@code target}: a temporary file in the same
     * folder first, moved into place, then read back.
     *
     * @param overwrite replace an existing file
     * @param withoutNames leave image names, file locations and annotation names out of the
     *     provenance (see {@link #withoutNames(Object)}), for a set that will be shared
     * @return the set as read back from {@code target}
     * @throws FileAlreadyExistsException if the file exists and {@code overwrite} is false
     * @throws IllegalArgumentException if the draft cannot be saved ({@link ReferenceDraft#problems})
     */
    public static ReferenceSet save(
            ScriptRunner runner,
            ReferenceDraft draft,
            Path target,
            boolean overwrite,
            boolean withoutNames,
            Clock clock)
            throws IOException {
        String setName = stripJson(target.getFileName().toString());
        List<String> problems = draft.problems(setName);
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException(String.join(" ", problems));
        }
        if (Files.exists(target) && !overwrite) {
            throw new FileAlreadyExistsException(
                    target.toString(),
                    null,
                    "A reference set named " + setName + " already exists. Choose another name, or replace it.");
        }
        Files.createDirectories(target.toAbsolutePath().getParent());
        List<ReferenceDraft.Component> inc = draft.included();
        int k = inc.size();
        int c = draft.nChannels();
        double[][] values = new double[k][];
        List<String> names = new ArrayList<>();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < k; i++) {
            ReferenceDraft.Component comp = inc.get(i);
            values[i] = comp.values();
            names.add(comp.name().strip());
            rows.add(withoutNames ? withoutNames(comp.provenance()) : comp.provenance());
        }
        String created = Instant.now(clock).truncatedTo(ChronoUnit.SECONDS).toString();
        Gson gson = new Gson();
        Path temp = target.resolveSibling(
                "." + setName + ".saving-" + UUID.randomUUID().toString().substring(0, 8) + ".json");
        NDArray valuesArray = ApposeArrays.float64Matrix(values, k, c);
        try {
            Map<String, Object> inputs = new LinkedHashMap<>();
            inputs.put("values", valuesArray);
            inputs.put("names", names);
            inputs.put("wavelengths_nm", toList(draft.wavelengthsNm()));
            inputs.put("bands_nm", bandsList(draft.bandsNm()));
            inputs.put("row_provenance_json", gson.toJson(rows));
            Map<String, Object> provenance = draft.provenance(created, extensionVersion());
            if (withoutNames) {
                provenance = withoutNames(provenance);
                provenance.put(NAMES_LEFT_OUT, true);
            }
            inputs.put("provenance_json", gson.toJson(provenance));
            inputs.put("path", temp.toAbsolutePath().toString());
            JsonObject r = runner.run("save_references", inputs, null);
            String sha = r.get("sha256").getAsString();
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            ReferenceSet back = ReferenceSet.read(target);
            if (!back.sha256().equals(sha)) {
                throw new IOException("The saved reference set changed after it was written: " + target);
            }
            logger.info("Saved reference set {} ({} components, SHA-256 {})", target, k, sha);
            return back;
        } finally {
            ApposeArrays.closeQuietly(valuesArray);
            Files.deleteIfExists(temp);
        }
    }

    /** Top-level provenance flag written when names and paths were left out. */
    public static final String NAMES_LEFT_OUT = "names_and_paths_left_out";

    /** Keys removed at any depth: file locations and annotation names. */
    private static final Set<String> IDENTIFYING_KEYS = Set.of("uri", "annotation_names", "cache_dir");

    /**
     * A deep copy of a provenance map without the values that can identify a sample or a person:
     * {@code uri}, {@code annotation_names} and {@code cache_dir} at any depth, and each image's
     * {@code name} (under {@code image} or {@code images}). Entry IDs, pixel counts, settings and component names stay.
     */
    @SuppressWarnings("unchecked")
    static <T> T withoutNames(T value) {
        if (value instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                String key = String.valueOf(e.getKey());
                if (IDENTIFYING_KEYS.contains(key)) {
                    continue;
                }
                Object v = withoutNames(e.getValue());
                if ("image".equals(key) && v instanceof Map<?, ?> image) {
                    ((Map<String, Object>) image).remove("name");
                }
                if ("images".equals(key) && v instanceof List<?> list) {
                    for (Object o : list) {
                        if (o instanceof Map<?, ?> image) {
                            ((Map<String, Object>) image).remove("name");
                        }
                    }
                }
                out.put(key, v);
            }
            return (T) out;
        }
        if (value instanceof List<?> l) {
            List<Object> out = new ArrayList<>();
            for (Object o : l) {
                out.add(withoutNames(o));
            }
            return (T) out;
        }
        return value;
    }

    /** @return this extension's version, or {@code dev} when run from classes */
    public static String extensionVersion() {
        Package p = ReferenceWriter.class.getPackage();
        String v = p == null ? null : p.getImplementationVersion();
        return v == null || v.isBlank() ? "dev" : v;
    }

    static String stripJson(String fileName) {
        return fileName.toLowerCase(java.util.Locale.ROOT).endsWith(".json")
                ? fileName.substring(0, fileName.length() - 5)
                : fileName;
    }

    private static List<Double> toList(double[] v) {
        return v == null ? null : Arrays.stream(v).boxed().toList();
    }

    private static List<List<Double>> bandsList(double[][] bands) {
        if (bands == null) {
            return null;
        }
        List<List<Double>> out = new ArrayList<>();
        for (double[] b : bands) {
            out.add(List.of(b[0], b[1]));
        }
        return out;
    }
}
