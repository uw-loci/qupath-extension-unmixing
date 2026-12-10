/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.run;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The Run History table: one row per run in {@code runs/index.tsv}, joined with its {@code
 * run.json}, plus run folders whose run never reached the index. Rows whose record cannot be read
 * are kept and say why.
 */
public final class RunHistory {

    /** Outcome shown for a run whose record cannot be read. */
    public static final String UNREADABLE = "Unreadable";

    private RunHistory() {}

    /**
     * One run.
     *
     * @param started local start time, {@code yyyy-MM-dd HH:mm:ss}
     * @param images per-status image counts, e.g. "2 ok, 1 skipped"
     * @param readable false when the record is missing, broken or too new
     * @param details run.txt, the record as text, or why it could not be read
     * @param referencesFile the run's copy of its reference set, or null
     * @param rerunScript the run's rerun.groovy, or null
     */
    public record Row(
            String runId,
            String kind,
            String started,
            String images,
            String referenceSet,
            String components,
            String normalization,
            String lumic,
            String outcome,
            boolean readable,
            String details,
            Path runDir,
            Path referencesFile,
            Path rerunScript,
            Set<String> entryIds,
            Set<String> outputNames) {

        /** @return every displayed column, for the text filter */
        String searchText() {
            return String.join(
                            "\n", runId, kind, started, images, referenceSet, components, normalization, lumic, outcome)
                    .toLowerCase(Locale.ROOT);
        }
    }

    /**
     * Reads the project's runs, newest first.
     *
     * @return the rows; empty when the project has no runs
     */
    public static List<Row> read(UnmixingPaths paths) throws IOException {
        Map<String, String[]> indexed = new LinkedHashMap<>();
        for (String[] f : RunLog.readIndex(paths)) {
            if (f.length > 0 && UnmixingPaths.isRunId(f[0])) {
                indexed.put(f[0], f);
            }
        }
        Set<String> ids = new LinkedHashSet<>(indexed.keySet());
        if (Files.isDirectory(paths.runs())) {
            try (Stream<Path> dirs = Files.list(paths.runs())) {
                dirs.filter(d -> Files.isRegularFile(d.resolve("run.json")))
                        .map(d -> d.getFileName().toString())
                        .filter(UnmixingPaths::isRunId)
                        .sorted()
                        .forEach(ids::add);
            }
        }
        List<Row> rows = new ArrayList<>();
        for (String id : ids) {
            rows.add(row(paths, id, indexed.get(id)));
        }
        rows.sort(Comparator.comparing(Row::started).thenComparing(Row::runId).reversed());
        return rows;
    }

    /**
     * Rows matching a text and, optionally, one image.
     *
     * @param text text any column must contain (ignoring case); null or blank matches all
     * @param entryId project entry ID of the image, or null for every image
     * @param entryName the image's name, matched against output entry names
     */
    public static List<Row> filter(List<Row> rows, String text, String entryId, String entryName) {
        String needle = text == null ? "" : text.strip().toLowerCase(Locale.ROOT);
        boolean byImage = entryId != null || entryName != null;
        List<Row> out = new ArrayList<>();
        for (Row r : rows) {
            if (!needle.isEmpty() && !r.searchText().contains(needle)) {
                continue;
            }
            if (byImage
                    && !(entryId != null && r.entryIds().contains(entryId))
                    && !(entryName != null && r.outputNames().contains(entryName))) {
                continue;
            }
            out.add(r);
        }
        return out;
    }

    /** @return Finished, Partial, Stopped, Failed, Nothing run or Not finished for a record status */
    public static String outcomeWord(String status) {
        if (status == null) {
            return UNREADABLE;
        }
        return switch (status) {
            case RunRecord.STATUS_COMPLETE -> "Finished";
            case RunRecord.STATUS_PARTIAL -> "Partial";
            case RunRecord.STATUS_CANCELED -> "Stopped";
            case RunRecord.STATUS_FAILED -> "Failed";
            case RunRecord.STATUS_SKIPPED -> "Nothing run";
            case RunRecord.STATUS_RUNNING -> "Not finished";
            default -> status;
        };
    }

    private static Row row(UnmixingPaths paths, String id, String[] index) {
        Path dir = paths.runDir(id);
        String started = index != null && index.length > 2 ? trimMillis(index[2]) : "";
        String kind = index != null && index.length > 1 ? index[1] : "";
        String indexRefs = index != null && index.length > 6 ? index[6] : "";
        RunRecord rec;
        try {
            Path json = paths.runJson(id);
            if (!Files.isRegularFile(json)) {
                throw new IOException("run.json is missing from " + dir);
            }
            rec = RunRecord.read(json);
        } catch (IOException | RuntimeException e) {
            String why = "Could not read run " + id + ": " + e.getMessage();
            return new Row(
                    id,
                    kind,
                    started.isEmpty() ? startedFromId(id) : started,
                    "",
                    indexRefs,
                    "",
                    "",
                    "",
                    UNREADABLE,
                    false,
                    why,
                    dir,
                    null,
                    null,
                    Set.of(),
                    Set.of());
        }
        Set<String> entryIds = new LinkedHashSet<>();
        Set<String> outputNames = new LinkedHashSet<>();
        for (RunRecord.ImageResult im : rec.images) {
            addIfSet(entryIds, im.sourceEntryId);
            addIfSet(entryIds, im.outputEntryId);
            addIfSet(outputNames, im.outputEntryName);
        }
        // Reference builds and Preview read one image, recorded under build rather than images.
        boolean readOne = rec.images.isEmpty()
                && rec.build != null
                && (rec.build.imageEntryId != null || rec.build.imageName != null);
        if (readOne) {
            addIfSet(entryIds, rec.build.imageEntryId);
        }
        String details;
        try {
            Path txt = paths.runText(id);
            details = Files.isRegularFile(txt) ? Files.readString(txt, StandardCharsets.UTF_8) : rec.toText();
        } catch (IOException e) {
            details = rec.toText();
        }
        RunRecord.References refs = rec.references;
        Path copy = paths.runReferencesCopy(id);
        Path rerun = paths.rerunScript(id);
        return new Row(
                id,
                rec.kind == null ? kind : rec.kind,
                started.isEmpty() ? startedFromId(id) : started,
                readOne
                        ? "1 read"
                                + (rec.build.saturation != null && rec.build.saturation.warning != null
                                        ? ", saturated"
                                        : "")
                        : imagesSummary(rec.images),
                refs == null ? indexRefs : setName(refs),
                refs == null ? "" : Integer.toString(refs.nComponents),
                rec.settings == null || rec.settings.normalization == null ? "" : rec.settings.normalization,
                rec.software == null || rec.software.lumic == null ? "" : rec.software.lumic,
                outcomeWord(rec.status),
                true,
                details,
                dir,
                Files.isRegularFile(copy) ? copy : null,
                Files.isRegularFile(rerun) ? rerun : null,
                entryIds,
                outputNames);
    }

    /** @return e.g. "2 ok, 1 skipped, 1 saturated" (images with saturated pixels) */
    static String imagesSummary(List<RunRecord.ImageResult> images) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String word : List.of("ok", "skipped", "failed", "stopped", "not finished")) {
            counts.put(word, 0);
        }
        for (RunRecord.ImageResult im : images) {
            String word =
                    switch (im.status == null ? "" : im.status) {
                        case RunRecord.STATUS_COMPLETE -> "ok";
                        case RunRecord.STATUS_SKIPPED -> "skipped";
                        case RunRecord.STATUS_FAILED -> "failed";
                        case RunRecord.STATUS_CANCELED -> "stopped";
                        default -> "not finished";
                    };
            counts.merge(word, 1, Integer::sum);
        }
        List<String> parts = new ArrayList<>();
        counts.forEach((word, n) -> {
            if (n > 0) {
                parts.add(n + " " + word);
            }
        });
        long saturated = images.stream()
                .filter(im -> im.saturation != null && im.saturation.warning != null)
                .count();
        if (saturated > 0) {
            parts.add(saturated + " saturated");
        }
        return String.join(", ", parts);
    }

    /** The set's name; older records lack it, so the file name stands in (a run copy keeps its path). */
    public static String setName(RunRecord.References refs) {
        if (refs.name != null && !refs.name.isBlank()) {
            return refs.name;
        }
        if (refs.file == null) {
            return "";
        }
        String file = refs.file.replace('\\', '/');
        String stem = file.substring(file.lastIndexOf('/') + 1);
        stem = stem.endsWith(".json") ? stem.substring(0, stem.length() - 5) : stem;
        return "references".equals(stem) ? refs.file : stem;
    }

    private static void addIfSet(Set<String> set, String value) {
        if (value != null && !value.isBlank()) {
            set.add(value);
        }
    }

    /** {@code yyyy-MM-dd HH:mm:ss.SSS} without the milliseconds. */
    private static String trimMillis(String time) {
        int dot = time.lastIndexOf('.');
        return dot > 0 ? time.substring(0, dot) : time;
    }

    /** Local start time from a run ID ({@code yyyyMMdd-HHmmss-xxxxxx}). */
    private static String startedFromId(String id) {
        return String.format(
                Locale.ROOT,
                "%s-%s-%s %s:%s:%s",
                id.substring(0, 4),
                id.substring(4, 6),
                id.substring(6, 8),
                id.substring(9, 11),
                id.substring(11, 13),
                id.substring(13, 15));
    }
}
