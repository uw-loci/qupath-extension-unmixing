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
import com.google.gson.reflect.TypeToken;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import qupath.ext.unmixing.LumicCredits;
import qupath.ext.unmixing.spectra.ReferenceSet;

/**
 * A reference set being built: components from any builder, plus the set-level wavelengths,
 * detector bands, detector and image descriptions that go into the saved file's provenance.
 * Not thread-safe; the Reference Spectra window edits it on the FX thread.
 */
public final class ReferenceDraft {

    /** Method names recorded in the set's provenance. */
    public static final String METHOD_ANNOTATIONS = "annotations";

    public static final String METHOD_LIBRARY = "library";
    public static final String METHOD_CANDIDATES = "candidates_mcr_als";
    public static final String METHOD_LOADED = "loaded";

    private static final Pattern SET_NAME = Pattern.compile("[A-Za-z0-9 _.()+\\-]+");
    private static final Set<String> WINDOWS_RESERVED = Set.of(
            "CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9", "LPT1",
            "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

    /** One row: a dye, protein or autofluorescence. */
    public static final class Component {
        private String name;
        private final double[] values;
        private final Map<String, Object> provenance;
        private final String sourceLabel;
        private boolean included;

        /**
         * @param values raw values, one per channel
         * @param provenance row provenance (02c section 9 keys); copied
         * @param sourceLabel short text for the Source column
         */
        public Component(
                String name, double[] values, Map<String, Object> provenance, String sourceLabel, boolean included) {
            this.name = name;
            this.values = values.clone();
            this.provenance = new LinkedHashMap<>(provenance == null ? Map.of() : provenance);
            this.sourceLabel = sourceLabel;
            this.included = included;
        }

        public String name() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public double[] values() {
            return values.clone();
        }

        public Map<String, Object> provenance() {
            return new LinkedHashMap<>(provenance);
        }

        /** Adds or replaces one provenance key (e.g. the run that built the component). */
        public void putProvenance(String key, Object value) {
            provenance.put(key, value);
        }

        public String sourceLabel() {
            return sourceLabel;
        }

        public boolean included() {
            return included;
        }

        public void setIncluded(boolean included) {
            this.included = included;
        }

        /** @return the provenance {@code source}, e.g. {@code annotation} */
        public String source() {
            Object s = provenance.get("source");
            return s == null ? "" : s.toString();
        }
    }

    private final List<Component> components = new ArrayList<>();
    private final Set<String> methods = new LinkedHashSet<>();
    private double[] wavelengthsNm;
    private double[][] bandsNm;
    private Map<String, Object> detector;
    private Map<String, Object> image;
    /** Every source image seen, by {@link #imageKey}, in the order they were added. */
    private final Map<String, Map<String, Object>> images = new LinkedHashMap<>();

    /** Row provenance key: the image a component was measured on ({@code name}, {@code entry_id}). */
    public static final String KEY_IMAGE = "image";

    /** @return a draft holding every row of a saved set, all included */
    public static ReferenceDraft from(ReferenceSet set) {
        ReferenceDraft d = new ReferenceDraft();
        double[][] values = set.values();
        Gson gson = new Gson();
        java.lang.reflect.Type mapType = new TypeToken<Map<String, Object>>() {}.getType();
        Map<String, Object> prov = gson.fromJson(set.provenance(), mapType);
        Object method = prov == null ? null : prov.get("method");
        for (String m : String.valueOf(method == null ? METHOD_LOADED : method).split("\\+")) {
            d.methods.add(m);
        }
        d.wavelengthsNm = set.wavelengthsNm();
        d.bandsNm = set.detectionBandsNm();
        d.detector = asMap(prov == null ? null : prov.get("detector"));
        d.image = asMap(prov == null ? null : prov.get("image"));
        d.remember(d.image);
        if (prov != null && prov.get("images") instanceof List<?> list) {
            list.forEach(m -> d.remember(asMap(m)));
        }
        for (int i = 0; i < values.length; i++) {
            Map<String, Object> row = gson.fromJson(set.rowProvenance(i), mapType);
            d.components.add(new Component(set.displayName(i), values[i], row, sourceLabel(row), true));
        }
        return d;
    }

    /**
     * Adds components from one builder. The first builder to give wavelengths, bands or a detector
     * sets them for the set. Each component added with an image is stamped with that image
     * ({@link #KEY_IMAGE}), so a set merged from several images records all of them.
     *
     * @throws IllegalArgumentException if the components have another channel count than the set
     */
    public void add(
            List<Component> added,
            String method,
            double[] wavelengths,
            double[][] bands,
            Map<String, Object> detectorProvenance,
            Map<String, Object> imageProvenance) {
        int c = nChannels();
        for (Component comp : added) {
            int n = comp.values.length;
            if (c >= 0 && n != c) {
                throw new IllegalArgumentException(String.format(
                        Locale.ROOT,
                        "%s has %d channels but the set has %d. Every component needs the same channels.",
                        comp.name,
                        n,
                        c));
            }
            c = n;
        }
        if (imageProvenance != null) {
            remember(imageProvenance);
            Map<String, Object> ref = new LinkedHashMap<>();
            ref.put("name", imageProvenance.get("name"));
            ref.put("entry_id", imageProvenance.get("entry_id"));
            for (Component comp : added) {
                if (!comp.provenance.containsKey(KEY_IMAGE)) {
                    comp.provenance.put(KEY_IMAGE, ref);
                }
            }
        }
        components.addAll(added);
        methods.add(method);
        if (wavelengthsNm == null && wavelengths != null) {
            wavelengthsNm = wavelengths.clone();
        }
        if (bandsNm == null && bands != null) {
            bandsNm = bands.clone();
        }
        if (detector == null && detectorProvenance != null) {
            detector = new LinkedHashMap<>(detectorProvenance);
        }
    }

    /** @return the components, in order (live list: the window reorders and removes rows) */
    public List<Component> components() {
        return components;
    }

    /** @return included components, in order */
    public List<Component> included() {
        return components.stream().filter(Component::included).toList();
    }

    /** @return channels per component, or -1 when empty */
    public int nChannels() {
        return components.isEmpty() ? -1 : components.get(0).values.length;
    }

    public double[] wavelengthsNm() {
        return wavelengthsNm == null ? null : wavelengthsNm.clone();
    }

    public double[][] bandsNm() {
        return bandsNm == null ? null : bandsNm.clone();
    }

    /** Replaces the channel centers (Edit wavelengths...); bands no longer apply and are dropped. */
    public void setWavelengths(double[] wavelengths, Map<String, Object> detectorProvenance) {
        wavelengthsNm = wavelengths == null ? null : wavelengths.clone();
        bandsNm = null;
        detector = detectorProvenance == null ? null : new LinkedHashMap<>(detectorProvenance);
    }

    /** Empties the draft. */
    public void clear() {
        components.clear();
        methods.clear();
        wavelengthsNm = null;
        bandsNm = null;
        detector = null;
        image = null;
        images.clear();
    }

    /**
     * Problems that stop a save, as the window shows them (empty when it can be saved).
     *
     * @param setName the name typed for the set
     */
    public List<String> problems(String setName) {
        List<String> out = new ArrayList<>();
        String nameProblem = setNameProblem(setName);
        if (nameProblem != null) {
            out.add(nameProblem);
        }
        List<Component> inc = included();
        Set<String> seen = new HashSet<>();
        for (Component c : inc) {
            String n = c.name == null ? "" : c.name.strip();
            if (n.isEmpty()) {
                out.add("Every component needs a name.");
            } else if (n.equalsIgnoreCase("Residual")) {
                out.add("\"Residual\" is the name of the residual channel; rename that component.");
            } else if (!seen.add(n.toLowerCase(Locale.ROOT))) {
                out.add("Two components are named " + n + "; names must differ.");
            }
        }
        if (inc.size() < 2) {
            out.add("Check at least two components.");
        }
        return out;
    }

    /** @return why {@code name} cannot name a reference file, or null when it can */
    public static String setNameProblem(String name) {
        String n = name == null ? "" : name.strip();
        if (n.isEmpty()) {
            return "Name the reference set.";
        }
        if (!SET_NAME.matcher(n).matches()) {
            return "Use only letters, digits, spaces and - _ . ( ) + in the set name.";
        }
        String base = n.contains(".") ? n.substring(0, n.indexOf('.')) : n;
        if (WINDOWS_RESERVED.contains(base.strip().toUpperCase(Locale.ROOT))) {
            return n + " is reserved by Windows; choose another name.";
        }
        if (n.endsWith(".")) {
            return "The set name cannot end with a period.";
        }
        if (n.length() > 80) {
            return "Use at most 80 characters for the set name.";
        }
        return null;
    }

    /**
     * The set's provenance map (02c section 9).
     *
     * @param createdUtc ISO-8601 time
     * @param extensionVersion this extension's version
     */
    public Map<String, Object> provenance(String createdUtc, String extensionVersion) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("created_by", "qupath-extension-unmixing " + extensionVersion);
        p.put("lumic_version", LumicCredits.LUMIC_VERSION);
        p.put("created_utc", createdUtc);
        Set<String> used = new LinkedHashSet<>();
        for (Component c : included()) {
            used.add(methodOf(c.source()));
        }
        p.put("method", String.join("+", used.isEmpty() ? methods : used));
        if (detector != null) {
            p.put("detector", detector);
        }
        List<Map<String, Object>> sources = sourceImages();
        if (!sources.isEmpty()) {
            p.put("image", sources.get(0));
        } else if (image != null) {
            p.put("image", image);
        }
        if (sources.size() > 1) {
            p.put("images", sources);
        }
        return p;
    }

    /** @return the full image maps of the images the included rows were measured on, in order */
    private List<Map<String, Object>> sourceImages() {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (Component c : included()) {
            Map<String, Object> ref = asMap(c.provenance.get(KEY_IMAGE));
            String key = imageKey(ref);
            if (key != null && !out.containsKey(key)) {
                out.put(key, images.getOrDefault(key, ref));
            }
        }
        return new ArrayList<>(out.values());
    }

    private void remember(Map<String, Object> imageMap) {
        String key = imageKey(imageMap);
        if (key != null) {
            images.putIfAbsent(key, new LinkedHashMap<>(imageMap));
        }
        if (image == null && imageMap != null) {
            image = new LinkedHashMap<>(imageMap);
        }
    }

    /** The project entry ID when known, else the image name; null for no image. */
    private static String imageKey(Map<String, Object> imageMap) {
        if (imageMap == null) {
            return null;
        }
        Object id = imageMap.get("entry_id");
        if (id != null) {
            return "id:" + id;
        }
        Object name = imageMap.get("name");
        return name == null ? null : "name:" + name;
    }

    /** Short text for the Source column, from a row's provenance. */
    public static String sourceLabel(Map<String, Object> row) {
        Object s = row == null ? null : row.get("source");
        String source = s == null ? "" : s.toString();
        return switch (source) {
            case "annotation" -> {
                Object ids = row.get("annotation_ids");
                int n = ids instanceof List<?> l ? l.size() : 1;
                yield "Annotations (" + n + ")";
            }
            case "lumic_bundled" -> "LUMIC bundled";
            case "fpbase_download" -> "FPbase";
            case "user_csv" -> "Your file";
            case "mcr_als" -> "MCR-ALS";
            case "candidate" -> "Candidate";
            default -> source.isEmpty() ? "Loaded" : source;
        };
    }

    private static String methodOf(String source) {
        return switch (source) {
            case "annotation" -> METHOD_ANNOTATIONS;
            case "lumic_bundled", "fpbase_download", "user_csv" -> METHOD_LIBRARY;
            case "mcr_als", "candidate" -> METHOD_CANDIDATES;
            default -> METHOD_LOADED;
        };
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return o instanceof Map<?, ?> m ? new LinkedHashMap<>((Map<String, Object>) m) : null;
    }

    @Override
    public String toString() {
        return "ReferenceDraft" + components.stream().map(c -> c.name).toList() + " "
                + Arrays.toString(methods.toArray());
    }
}
