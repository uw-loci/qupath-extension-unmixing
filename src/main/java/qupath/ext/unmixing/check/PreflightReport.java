/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.check;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Result of the data check: one row per finding. Codes (E1, W3, I2, ...) go into run records and
 * logs; the words Refused / Warning / Note are what users read (design decision D6).
 */
public final class PreflightReport {

    /** How a finding affects a run. */
    public enum Severity {
        /** The image is skipped. */
        ERROR("Refused", "[REFUSED]"),
        /** The image runs; the result needs checking. */
        WARNING("Warning", "[WARNING]"),
        /** Information only. */
        INFO("Note", "[NOTE]");

        private final String word;
        private final String tag;

        Severity(String word, String tag) {
            this.word = word;
            this.tag = tag;
        }

        /** @return the word users read */
        public String word() {
            return word;
        }

        /** @return the text prefix, e.g. {@code [REFUSED]} */
        public String tag() {
            return tag;
        }

        /** @return lowercase name used in run records: error, warning, info */
        public String recordName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * One finding.
     *
     * @param image the image it concerns, or null when it concerns every image (the reference set)
     * @param severity how it affects the run
     * @param code rule code, e.g. {@code E3}
     * @param message the sentence users read
     */
    public record Row(String image, Severity severity, String code, String message) {
        /** @return {@code [TAG] message} */
        public String toText() {
            return severity.tag() + " " + message;
        }
    }

    private final List<Row> rows;
    private final List<String> imageNames;

    PreflightReport(List<Row> rows, List<String> imageNames) {
        this.rows = List.copyOf(rows);
        this.imageNames = List.copyOf(imageNames);
    }

    /** @return every finding, in check order */
    public List<Row> rows() {
        return rows;
    }

    /** @return the images checked, in order */
    public List<String> imageNames() {
        return imageNames;
    }

    /** @return findings with this code */
    public List<Row> rows(String code) {
        return rows.stream().filter(r -> r.code().equals(code)).toList();
    }

    /** @return true when any finding refuses an image */
    public boolean hasErrors() {
        return rows.stream().anyMatch(r -> r.severity() == Severity.ERROR);
    }

    /** @return true when any warning needs acknowledging */
    public boolean hasWarnings() {
        return rows.stream().anyMatch(r -> r.severity() == Severity.WARNING);
    }

    /** @return true when {@code image} is skipped: an error names it, or concerns every image */
    public boolean isRefused(String image) {
        return rows.stream()
                .anyMatch(r -> r.severity() == Severity.ERROR
                        && (r.image() == null || r.image().equals(image)));
    }

    /** @return the checked images that would run, in order */
    public List<String> imagesToRun() {
        return imageNames.stream().filter(n -> !isRefused(n)).toList();
    }

    /** @return the checked images that are refused, in order */
    public List<String> refusedImages() {
        return imageNames.stream().filter(this::isRefused).toList();
    }

    /** @return the codes found, in first-seen order */
    public Set<String> codes() {
        Set<String> s = new LinkedHashSet<>();
        rows.forEach(r -> s.add(r.code()));
        return Collections.unmodifiableSet(s);
    }

    /**
     * @return the report as text: findings that concern every image first, then by image; an
     *     {@code [OK]} line counts the images with no finding at all
     */
    public String toText() {
        List<String> lines = new ArrayList<>();
        rows.stream().filter(r -> r.image() == null).forEach(r -> lines.add(r.toText()));
        int clean = 0;
        for (String image : imageNames) {
            List<Row> mine = rows.stream().filter(r -> image.equals(r.image())).toList();
            if (mine.isEmpty()) {
                clean++;
            }
            mine.forEach(r -> lines.add(r.toText()));
        }
        boolean global = rows.stream().anyMatch(r -> r.image() == null && r.severity() != Severity.INFO);
        if (clean > 0 && !global) {
            lines.add(String.format(
                    Locale.ROOT,
                    "[OK] %d image%s pass%s every check.",
                    clean,
                    clean == 1 ? "" : "s",
                    clean == 1 ? "es" : ""));
        }
        return String.join("\n", lines);
    }

    /** @return the rows as run-record entries: image, severity, code, message */
    public List<Map<String, Object>> toRecord() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Row r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("image", r.image());
            m.put("severity", r.severity().recordName());
            m.put("code", r.code());
            m.put("message", r.message());
            out.add(m);
        }
        return out;
    }

    @Override
    public String toString() {
        return toText();
    }
}
