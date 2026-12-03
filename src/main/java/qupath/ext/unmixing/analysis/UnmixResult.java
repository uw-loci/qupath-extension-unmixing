/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.analysis;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The summary {@code unmix_region.py} returns for one region, and the measurements it becomes.
 *
 * @param names component names, in reference order
 * @param meanAbundance mean abundance per component over the region's pixels
 * @param pixels pixels unmixed
 * @param unresolvedPixels pixels LUMIC could not fit (NaN abundance)
 * @param relativeResidual ||X - A S|| / ||X|| over the region
 * @param lumicVersion LUMIC version that did the fit
 */
public record UnmixResult(
        List<String> names,
        List<Double> meanAbundance,
        int pixels,
        int unresolvedPixels,
        double relativeResidual,
        String lumicVersion) {

    /** Prefix of every measurement this extension writes. */
    public static final String PREFIX = "LUMIC: ";

    /**
     * Parses the script's JSON.
     *
     * @throws IllegalStateException carrying the script's error message when it reported one
     */
    public static UnmixResult parse(String json) {
        JsonObject o = JsonParser.parseString(json).getAsJsonObject();
        if (o.has("error")) {
            throw new IllegalStateException(o.get("error").getAsString());
        }
        List<String> names = new ArrayList<>();
        for (JsonElement e : o.getAsJsonArray("names")) {
            names.add(e.getAsString());
        }
        List<Double> means = new ArrayList<>();
        JsonArray arr = o.getAsJsonArray("mean_abundance");
        for (JsonElement e : arr) {
            means.add(e.isJsonNull() ? Double.NaN : e.getAsDouble());
        }
        if (names.size() != means.size()) {
            throw new IllegalStateException(
                    "LUMIC returned " + means.size() + " abundances for " + names.size() + " components");
        }
        return new UnmixResult(
                List.copyOf(names),
                List.copyOf(means),
                o.get("n_pixels").getAsInt(),
                o.get("nan_pixels").getAsInt(),
                asDouble(o.get("relative_residual")),
                o.has("lumic_version") ? o.get("lumic_version").getAsString() : "unknown");
    }

    private static double asDouble(JsonElement e) {
        if (e == null || e.isJsonNull()) {
            return Double.NaN;
        }
        // Python's json writes NaN as a bare token, which Gson reads as a number or a string.
        try {
            return e.getAsDouble();
        } catch (NumberFormatException ex) {
            return Double.NaN;
        }
    }

    /** @return measurement name to value, in display order */
    public Map<String, Double> measurements() {
        Map<String, Double> m = new LinkedHashMap<>();
        for (int i = 0; i < names.size(); i++) {
            m.put(PREFIX + names.get(i) + " mean abundance", meanAbundance.get(i));
        }
        m.put(PREFIX + "Relative residual", relativeResidual);
        m.put(PREFIX + "Unmixed pixels", (double) pixels);
        m.put(PREFIX + "Unresolved pixels", (double) unresolvedPixels);
        return m;
    }
}
