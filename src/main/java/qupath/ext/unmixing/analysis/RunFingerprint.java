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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Everything that determines an unmixed image, as named parts and one SHA-256 over them.
 * "Update" refreshes an earlier output entry in place only when its fingerprint equals the new
 * one; otherwise the run adds a new entry and leaves the earlier one alone.
 *
 * <p>Parts: {@code source} (SHA-256 of the source values unmixed, inside the region, plus the
 * size and pixel calibration), {@code region} (SHA-256 of the bounds, planes and annotation
 * geometry), {@code references} (the reference file's SHA-256), {@code settings} (normalization,
 * residual, unfit pixels, planes, tile size, solver), {@code lumic} and {@code extension}
 * versions. Not included because they do not change the pixels: the number of Python processes
 * (output hashes are equal for 1 and 4), the output name, copying annotations.
 *
 * @param parts the parts, in a fixed order
 * @param sha256 SHA-256 hex of the parts
 */
public record RunFingerprint(Map<String, String> parts, String sha256) {

    /** Part keys, in order. */
    public static final List<String> KEYS = List.of("source", "region", "references", "settings", "lumic", "extension");

    /** @return a fingerprint over these parts */
    public static RunFingerprint of(Map<String, String> parts) {
        Map<String, String> ordered = new LinkedHashMap<>();
        for (String k : KEYS) {
            ordered.put(k, Objects.toString(parts.get(k), ""));
        }
        return new RunFingerprint(Map.copyOf(ordered), sha256(serialize(ordered)));
    }

    /**
     * @param inputSha256 SHA-256 of the source values unmixed
     * @param sourceShape size and calibration, e.g. {@code 600 x 530 px, 0.2 x 0.2 um}
     * @param regionSha256 SHA-256 of the region
     * @param referencesSha256 the reference file's SHA-256
     * @param settings result-changing settings as text
     * @param lumic LUMIC version
     * @param extension extension version
     */
    public static RunFingerprint of(
            String inputSha256,
            String sourceShape,
            String regionSha256,
            String referencesSha256,
            String settings,
            String lumic,
            String extension) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("source", inputSha256 + " (" + sourceShape + ")");
        m.put("region", regionSha256);
        m.put("references", referencesSha256);
        m.put("settings", settings);
        m.put("lumic", lumic);
        m.put("extension", extension);
        return of(m);
    }

    /** @return the result-changing settings as one line, for a run on LUMIC alone */
    public static String settingsText(UnmixingSettings s, int components) {
        return settingsText(s, components, false);
    }

    /**
     * @param gpu true when the optional GPU solver produced any tile
     * @return the result-changing settings as one line
     */
    public static String settingsText(UnmixingSettings s, int components, boolean gpu) {
        String planes = "current".equals(s.planes()) ? "current (z " + s.z() + ", t " + s.t() + ")" : s.planes();
        return String.format(
                Locale.ROOT,
                "normalization=%s residual=%s unfit=%s planes=%s tile=%d solver=%s",
                s.normalization(),
                s.residual(),
                s.nanPolicy(),
                planes,
                UnmixingSettings.TILE_SIZE,
                UnmixingSettings.solverLabel(components, gpu));
    }

    /** @return the parts in {@link #KEYS} order */
    public Map<String, String> orderedParts() {
        Map<String, String> ordered = new LinkedHashMap<>();
        KEYS.forEach(k -> ordered.put(k, parts.get(k)));
        return ordered;
    }

    /** @return the parts in order, {@code key=value} joined by {@code "; "} (entry metadata) */
    public String partsText() {
        Map<String, String> ordered = new LinkedHashMap<>();
        KEYS.forEach(k -> ordered.put(k, parts.get(k)));
        return serialize(ordered);
    }

    /** Parses {@link #partsText()}; unknown text gives an empty map. */
    public static Map<String, String> parseParts(String text) {
        Map<String, String> m = new LinkedHashMap<>();
        if (text == null) {
            return m;
        }
        for (String item : text.split("; ")) {
            int eq = item.indexOf('=');
            if (eq > 0) {
                m.put(item.substring(0, eq), item.substring(eq + 1));
            }
        }
        return m;
    }

    /**
     * @return what differs between an earlier fingerprint's parts and these, for people (e.g.
     *     {@code settings: normalization=L1 -> normalization=none}); empty when they agree
     */
    public List<String> differencesFrom(Map<String, String> earlier) {
        List<String> out = new ArrayList<>();
        if (earlier == null || earlier.isEmpty()) {
            out.add("the earlier output has no fingerprint (made before fingerprints were recorded)");
            return out;
        }
        for (String k : KEYS) {
            String was = earlier.getOrDefault(k, "");
            String now = parts.getOrDefault(k, "");
            if (was.equals(now)) {
                continue;
            }
            out.add(
                    switch (k) {
                        case "source" ->
                            "source pixels differ (SHA-256 " + shortHash(was) + " -> " + shortHash(now) + ")";
                        case "region" -> "region differs";
                        case "references" ->
                            "reference values differ (SHA-256 " + shortHash(was) + " -> " + shortHash(now) + ")";
                        case "settings" -> "settings differ (" + changedTokens(was, now) + ")";
                        case "lumic" -> "LUMIC " + was + " -> " + now;
                        default -> k + " " + was + " -> " + now;
                    });
        }
        return out;
    }

    private static String changedTokens(String was, String now) {
        Map<String, String> a = tokens(was);
        Map<String, String> b = tokens(now);
        List<String> diff = new ArrayList<>();
        for (var e : b.entrySet()) {
            String old = a.get(e.getKey());
            if (!Objects.equals(old, e.getValue())) {
                diff.add(e.getKey() + " " + (old == null ? "-" : old) + " -> " + e.getValue());
            }
        }
        return diff.isEmpty() ? was + " -> " + now : String.join(", ", diff);
    }

    private static Map<String, String> tokens(String s) {
        Map<String, String> m = new LinkedHashMap<>();
        // "planes=current (z 0, t 0)" holds spaces: split on " key=" boundaries only.
        for (String tok : s.split(" (?=[a-zA-Z]+=)")) {
            int eq = tok.indexOf('=');
            if (eq > 0) {
                m.put(tok.substring(0, eq), tok.substring(eq + 1));
            }
        }
        return m;
    }

    private static String shortHash(String s) {
        return s.length() > 12 ? s.substring(0, 12) : s;
    }

    private static String serialize(Map<String, String> parts) {
        StringBuilder sb = new StringBuilder();
        parts.forEach((k, v) -> {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(k).append('=').append(v.replace("; ", ", "));
        });
        return sb.toString();
    }

    /** @return SHA-256 hex of the UTF-8 text */
    public static String sha256(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
