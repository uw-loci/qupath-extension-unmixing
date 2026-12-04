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

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which detector channels a reference set is sampled on: a LUMIC detector profile by name, or
 * explicit channel centers in nm with where they came from.
 *
 * @param kind {@code "profile"} or {@code "centers"}
 * @param profileName LUMIC profile name (profile only)
 * @param centersNm channel centers in nm (centers only)
 * @param source {@code "ome"}, {@code "channel_names"} or {@code "typed"} (centers only)
 */
public record DetectorSpec(String kind, String profileName, double[] centersNm, String source) {

    /** Centers read from the image's OME emission wavelengths. */
    public static final String SOURCE_OME = "ome";
    /** Centers parsed from channel names such as "500 nm". */
    public static final String SOURCE_CHANNEL_NAMES = "channel_names";
    /** Centers typed in by the user. */
    public static final String SOURCE_TYPED = "typed";

    private static final Pattern NM = Pattern.compile("(?i)(\\d{3,4}(?:\\.\\d+)?)\\s*nm\\b");
    private static final Pattern EXCITATION = Pattern.compile("(?i)(?<![a-z])(ex|exc|excit[a-z]*|laser)(?![a-z])");

    public DetectorSpec {
        centersNm = centersNm == null ? null : centersNm.clone();
    }

    /** A LUMIC detector profile, e.g. {@code 980_32ch}. */
    public static DetectorSpec profile(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Detector profile name is empty");
        }
        return new DetectorSpec("profile", name, null, null);
    }

    /**
     * Explicit channel centers.
     *
     * @throws IllegalArgumentException if empty, not finite or not positive
     */
    public static DetectorSpec centers(double[] centersNm, String source) {
        if (centersNm == null || centersNm.length == 0) {
            throw new IllegalArgumentException("No channel centers");
        }
        for (double c : centersNm) {
            if (!Double.isFinite(c) || c <= 0) {
                throw new IllegalArgumentException("Channel centers must be positive numbers");
            }
        }
        return new DetectorSpec("centers", null, centersNm, source);
    }

    /**
     * Channel centers from names that each hold one wavelength followed by "nm" ("500 nm",
     * "Ch3-520nm"), or null when any name has none or more than one, or names an excitation
     * wavelength ("355 nm ex", "Ex 488 nm", "Laser 561 nm"), which is not a detector band.
     */
    public static double[] parseChannelNames(List<String> names) {
        if (names == null || names.isEmpty()) {
            return null;
        }
        double[] out = new double[names.size()];
        for (int i = 0; i < out.length; i++) {
            String n = names.get(i);
            if (n == null || EXCITATION.matcher(n).find()) {
                return null;
            }
            Matcher m = NM.matcher(n);
            if (!m.find()) {
                return null;
            }
            out[i] = Double.parseDouble(m.group(1));
            if (m.find()) {
                return null;
            }
        }
        return out;
    }

    /** @return the {@code provenance.detector} map of a reference set */
    public Map<String, Object> toProvenance() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", kind);
        if ("profile".equals(kind)) {
            m.put("name", profileName);
        } else {
            m.put("centers_nm", Arrays.stream(centersNm).boxed().toList());
            m.put("source", source);
        }
        return m;
    }

    /** @return one line for logs and the run record text */
    public String describe() {
        if ("profile".equals(kind)) {
            return "detector profile " + profileName;
        }
        return String.format(
                Locale.ROOT,
                "%d channel centers %.1f-%.1f nm (from %s)",
                centersNm.length,
                Arrays.stream(centersNm).min().orElse(0),
                Arrays.stream(centersNm).max().orElse(0),
                source);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof DetectorSpec d
                && kind.equals(d.kind)
                && java.util.Objects.equals(profileName, d.profileName)
                && Arrays.equals(centersNm, d.centersNm)
                && java.util.Objects.equals(source, d.source);
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(kind, profileName, Arrays.hashCode(centersNm), source);
    }

    @Override
    public double[] centersNm() {
        return centersNm == null ? null : centersNm.clone();
    }

    @Override
    public String toString() {
        return describe();
    }
}
