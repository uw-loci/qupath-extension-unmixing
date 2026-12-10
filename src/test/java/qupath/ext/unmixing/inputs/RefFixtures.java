/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.inputs;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Reference sets for tests: the EGFP/mCherry fixture, with per-component exposures added. */
public final class RefFixtures {

    public static final String FIXTURE = "/qupath/ext/unmixing/spectra/egfp_mcherry_980_32ch.json";

    private RefFixtures() {}

    /**
     * Writes the fixture to {@code target}, each component's row provenance holding {@code
     * exposures_ms} = {@code perComponent[j]} repeated for every channel (null leaves a row without).
     */
    public static Path egfpMcherry(Path target, Double... perComponent) throws IOException {
        return write(target, false, perComponent);
    }

    /** As {@link #egfpMcherry}, with every row's source "annotation" (measured, so not exposure-free). */
    public static Path measured(Path target, Double... perComponent) throws IOException {
        return write(target, true, perComponent);
    }

    private static Path write(Path target, boolean measured, Double... perComponent) throws IOException {
        String text;
        try (InputStream in = RefFixtures.class.getResourceAsStream(FIXTURE)) {
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        JsonObject root = JsonParser.parseString(text).getAsJsonObject();
        int c = root.getAsJsonObject("values")
                .getAsJsonArray("data")
                .get(0)
                .getAsJsonArray()
                .size();
        JsonArray comps = root.getAsJsonArray("components");
        if (measured) {
            for (JsonElement comp : comps) {
                comp.getAsJsonObject().getAsJsonObject("provenance").addProperty("source", "annotation");
            }
        }
        for (int j = 0; j < perComponent.length && j < comps.size(); j++) {
            if (perComponent[j] == null) {
                continue;
            }
            JsonArray e = new JsonArray();
            for (int ch = 0; ch < c; ch++) {
                e.add(perComponent[j]);
            }
            JsonElement prov = comps.get(j).getAsJsonObject().get("provenance");
            prov.getAsJsonObject().add("exposures_ms", e);
        }
        Gson gson = new GsonBuilder().create();
        Files.createDirectories(target.toAbsolutePath().getParent());
        Files.writeString(target, gson.toJson(root));
        return target;
    }
}
