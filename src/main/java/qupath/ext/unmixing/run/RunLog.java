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

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A run's event log, {@code runs/<runId>/run.log}: timestamped events plus the Python console
 * lines printed while the run is open. {@link #close(String, int, String)} appends the run's line
 * to {@code runs/index.tsv}.
 */
public final class RunLog implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger(RunLog.class);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT);
    private static final List<RunLog> OPEN = new CopyOnWriteArrayList<>();
    private static final Object INDEX_LOCK = new Object();

    /** Header line of {@code index.tsv}. */
    public static final String INDEX_HEADER = "run_id\tkind\tstarted\tfinished\tstatus\timages\treferences";

    private final UnmixingPaths paths;
    private final String runId;
    private final String kind;
    private final LocalDateTime started;
    private BufferedWriter out;

    private RunLog(UnmixingPaths paths, String runId, String kind, BufferedWriter out) {
        this.paths = paths;
        this.runId = runId;
        this.kind = kind;
        this.started = LocalDateTime.now();
        this.out = out;
    }

    /**
     * Opens (creating) the run folder and its {@code run.log}, and starts receiving Python console
     * lines.
     */
    public static RunLog open(UnmixingPaths paths, String runId, String kind) throws IOException {
        Path dir = paths.runDir(runId);
        Files.createDirectories(dir);
        BufferedWriter w = Files.newBufferedWriter(
                paths.runLog(runId), StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        RunLog log = new RunLog(paths, runId, kind, w);
        OPEN.add(log);
        log.event("Run %s (%s) started", runId, kind);
        return log;
    }

    /** @return this run's ID */
    public String runId() {
        return runId;
    }

    /** Appends a timestamped event; {@code fmt} uses {@link String#format} with the root locale. */
    public void event(String fmt, Object... args) {
        write(String.format(Locale.ROOT, fmt, args));
    }

    /** Appends one Python console line. */
    public void python(String line) {
        write("[python] " + line);
    }

    private synchronized void write(String text) {
        if (out == null) {
            return;
        }
        try {
            out.write(TIME.format(LocalDateTime.now()));
            out.write("  ");
            out.write(text.replace("\r", "").replace("\n", " | "));
            out.newLine();
            out.flush();
        } catch (IOException e) {
            logger.warn("Could not write to {}: {}", paths.runLog(runId), e.getMessage());
        }
    }

    /** Sends a Python console line to every open run log. */
    public static void forwardPython(String line) {
        for (RunLog log : OPEN) {
            log.python(line);
        }
    }

    /** @return the number of run logs receiving Python lines */
    public static int openCount() {
        return OPEN.size();
    }

    /**
     * Ends the run: writes a final event, stops receiving Python lines, closes {@code run.log} and
     * appends a line to {@code runs/index.tsv}.
     *
     * @param status final status, e.g. {@link RunRecord#STATUS_COMPLETE}
     * @param images images the run covered
     * @param references reference set name or path
     */
    public synchronized void close(String status, int images, String references) {
        if (out == null) {
            return;
        }
        event("Run %s finished: %s", runId, status);
        OPEN.remove(this);
        try {
            out.close();
        } catch (IOException e) {
            logger.warn("Could not close {}: {}", paths.runLog(runId), e.getMessage());
        }
        out = null;
        appendIndex(
                paths,
                runId,
                kind,
                TIME.format(started),
                TIME.format(LocalDateTime.now()),
                status,
                Integer.toString(images),
                references == null ? "" : references);
    }

    /** Closes as {@code failed} if {@link #close(String, int, String)} was not called. */
    @Override
    public void close() {
        close(RunRecord.STATUS_FAILED, 0, null);
    }

    private static void appendIndex(UnmixingPaths paths, String... fields) {
        synchronized (INDEX_LOCK) {
            Path index = paths.indexTsv();
            try {
                Files.createDirectories(index.getParent());
                StringBuilder sb = new StringBuilder();
                if (!Files.exists(index)) {
                    sb.append(INDEX_HEADER).append('\n');
                }
                for (int i = 0; i < fields.length; i++) {
                    sb.append(i == 0 ? "" : "\t").append(clean(fields[i]));
                }
                sb.append('\n');
                Files.writeString(
                        index,
                        sb.toString(),
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND);
            } catch (IOException e) {
                logger.warn("Could not update {}: {}", index, e.getMessage());
            }
        }
    }

    /** Tabs and line breaks inside a field would split the row. */
    private static String clean(String field) {
        return field.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ');
    }

    /**
     * @return the rows of {@code index.tsv} without the header, each split on tabs; empty when the
     *     file does not exist
     */
    public static List<String[]> readIndex(UnmixingPaths paths) throws IOException {
        Path index = paths.indexTsv();
        if (!Files.exists(index)) {
            return List.of();
        }
        return Files.readAllLines(index, StandardCharsets.UTF_8).stream()
                .skip(1)
                .filter(l -> !l.isBlank())
                .map(l -> l.split("\t", -1))
                .toList();
    }
}
