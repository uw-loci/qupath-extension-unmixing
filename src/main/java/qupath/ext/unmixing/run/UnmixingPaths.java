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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import qupath.lib.common.GeneralTools;
import qupath.lib.projects.Project;

/**
 * Every path the extension writes, under {@code <project>/unmixing/}:
 *
 * <pre>
 * references/&lt;name&gt;.json        reference sets
 * images/&lt;src&gt;__&lt;refs&gt;__&lt;runId&gt;.ome.tif
 * runs/index.tsv                one line per finished run
 * runs/&lt;runId&gt;/run.json, run.txt, run.log, references.json, rerun.groovy
 * scripts/unmix_project_&lt;runId&gt;.groovy, unmix_image_&lt;runId&gt;.groovy
 * spectra-cache/fpbase/, spectra-cache/user/
 * .temp/&lt;runId&gt;/                pass-1 files
 * </pre>
 *
 * Every unmixing run and reference build needs an open project ({@link #requireProject}).
 */
public final class UnmixingPaths {

    /** Name of the extension's folder inside a project. */
    public static final String FOLDER = "unmixing";
    /** Longest image-name part of an output file name. */
    public static final int MAX_SOURCE_PART = 60;
    /** Longest reference-set part of an output file name. */
    public static final int MAX_REFS_PART = 30;
    /** Longest output path the data check accepts (rule E6). */
    public static final int MAX_PATH = 240;

    private static final DateTimeFormatter RUN_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT);
    private static final Pattern RUN_ID = Pattern.compile("\\d{8}-\\d{6}-[0-9a-f]{6}");
    private static final Set<String> WINDOWS_RESERVED = Set.of(
            "CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9", "LPT1",
            "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

    private final Path baseDir;
    private final Path root;

    private UnmixingPaths(Path baseDir) {
        this.baseDir = baseDir.toAbsolutePath().normalize();
        this.root = this.baseDir.resolve(FOLDER);
    }

    /** Paths inside a project's folder. */
    public static UnmixingPaths forProject(Project<?> project) {
        Path qpproj = requireProject(project).getPath();
        return new UnmixingPaths(Files.isDirectory(qpproj) ? qpproj : qpproj.getParent());
    }

    /** Paths inside a project folder (the folder that holds {@code project.qpproj}). */
    public static UnmixingPaths forProjectFolder(Path folder) {
        return new UnmixingPaths(folder);
    }

    /** Message for an action that needs a project. */
    public static final String NEEDS_PROJECT = "Open a project first: unmixing and reference builds save their "
            + "images, reference sets and records (run.json, run.txt, run.log) in the project folder.";

    /**
     * @return the project, never null
     * @throws IllegalArgumentException with {@link #NEEDS_PROJECT} when there is none
     */
    public static <T extends Project<?>> T requireProject(T project) {
        if (project == null) {
            throw new IllegalArgumentException(NEEDS_PROJECT);
        }
        return project;
    }

    /** @return the project folder that holds {@code unmixing/} */
    public Path baseDir() {
        return baseDir;
    }

    /** @return {@code <base>/unmixing} */
    public Path root() {
        return root;
    }

    public Path references() {
        return root.resolve("references");
    }

    /** @return {@code references/<name>.json}, the name made safe for a file */
    public Path referenceFile(String name) {
        return references().resolve(sanitize(name, 80, "references") + ".json");
    }

    public Path images() {
        return root.resolve("images");
    }

    /**
     * {@code images/<src>__<refs>__<runId>.ome.tif}, each part made safe and capped. A source name
     * longer than {@link #MAX_SOURCE_PART} keeps its start and ends in {@code ~} plus 8 hex digits
     * of its SHA-256, so names that differ only past the cut still give different files.
     */
    public Path outputImage(String sourceName, String referencesName, String runId) {
        return images().resolve(sourcePart(sourceName) + "__" + sanitize(referencesName, MAX_REFS_PART, "references")
                + "__" + runId + ".ome.tif");
    }

    /**
     * {@link #outputImage} made unique: when that file exists or is in {@code taken}, {@code -2},
     * {@code -3}, ... is added before {@code .ome.tif}. The path returned is added to {@code taken}.
     *
     * @param taken output files already chosen in this run
     */
    public Path uniqueOutputImage(String sourceName, String referencesName, String runId, Set<Path> taken) {
        Path first = outputImage(sourceName, referencesName, runId);
        String stem = first.getFileName().toString().replaceFirst("\\.ome\\.tif$", "");
        Path p = first;
        for (int n = 2; taken.contains(p.toAbsolutePath().normalize()) || Files.exists(p); n++) {
            p = first.resolveSibling(stem + "-" + n + ".ome.tif");
        }
        taken.add(p.toAbsolutePath().normalize());
        return p;
    }

    private static String sourcePart(String sourceName) {
        String whole = sanitize(sourceName, Integer.MAX_VALUE, "image");
        if (whole.length() <= MAX_SOURCE_PART) {
            return whole;
        }
        String hash = sha256Hex(sourceName == null ? "" : sourceName).substring(0, 8);
        String start = sanitize(sourceName, MAX_SOURCE_PART - 9, "image");
        return start + "~" + hash;
    }

    private static String sha256Hex(String text) {
        try {
            return java.util.HexFormat.of()
                    .formatHex(java.security.MessageDigest.getInstance("SHA-256")
                            .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public Path runs() {
        return root.resolve("runs");
    }

    public Path indexTsv() {
        return runs().resolve("index.tsv");
    }

    public Path runDir(String runId) {
        return runs().resolve(checkRunId(runId));
    }

    public Path runJson(String runId) {
        return runDir(runId).resolve("run.json");
    }

    public Path runText(String runId) {
        return runDir(runId).resolve("run.txt");
    }

    public Path runLog(String runId) {
        return runDir(runId).resolve("run.log");
    }

    public Path runReferencesCopy(String runId) {
        return runDir(runId).resolve("references.json");
    }

    public Path rerunScript(String runId) {
        return runDir(runId).resolve("rerun.groovy");
    }

    public Path scripts() {
        return root.resolve("scripts");
    }

    public Path projectScript(String runId) {
        return scripts().resolve("unmix_project_" + checkRunId(runId) + ".groovy");
    }

    public Path imageScript(String runId) {
        return scripts().resolve("unmix_image_" + checkRunId(runId) + ".groovy");
    }

    public Path spectraCache() {
        return root.resolve("spectra-cache");
    }

    public Path fpbaseCache() {
        return spectraCache().resolve("fpbase");
    }

    public Path userCurveCache() {
        return spectraCache().resolve("user");
    }

    public Path temp() {
        return root.resolve(".temp");
    }

    public Path tempRun(String runId) {
        return temp().resolve(checkRunId(runId));
    }

    /**
     * Where a reference set named in a script or dialog lives: an absolute path as given, else
     * {@code references/<ref>} if it exists, else {@code <base>/<ref>} if it exists, else {@code
     * references/<ref>.json} for a set name without {@code .json}, else {@code references/<ref>}
     * (which the caller then fails to read, naming that path).
     */
    public Path resolveReferences(String ref) {
        Path p = Path.of(ref);
        if (p.isAbsolute()) {
            return p.normalize();
        }
        Path inRefs = references().resolve(ref).normalize();
        if (Files.exists(inRefs)) {
            return inRefs;
        }
        Path inBase = baseDir.resolve(ref).normalize();
        if (Files.exists(inBase)) {
            return inBase;
        }
        Path named = references().resolve(ref + ".json").normalize();
        if (!ref.toLowerCase(Locale.ROOT).endsWith(".json") && Files.isRegularFile(named)) {
            return named;
        }
        return inRefs;
    }

    /** @return {@code p} relative to the base folder with {@code /} separators, or absolute when outside it */
    public String relative(Path p) {
        Path abs = p.toAbsolutePath().normalize();
        if (!abs.startsWith(baseDir)) {
            return abs.toString();
        }
        return baseDir.relativize(abs).toString().replace('\\', '/');
    }

    /** Creates {@code unmixing/} and its standard subfolders. */
    public void createFolders() throws IOException {
        Files.createDirectories(references());
        Files.createDirectories(images());
        Files.createDirectories(runs());
        Files.createDirectories(scripts());
    }

    /** @return usable bytes on the volume that holds the base folder, or -1 when unknown */
    public long freeBytes() {
        try {
            Path p = baseDir;
            while (p != null && !Files.exists(p)) {
                p = p.getParent();
            }
            return p == null ? -1 : Files.getFileStore(p).getUsableSpace();
        } catch (IOException | RuntimeException e) {
            return -1;
        }
    }

    /**
     * A new run ID, {@code yyyyMMdd-HHmmss-<6 hex>}, local time.
     *
     * @param settingsHash hex digest of the run settings; its first 6 characters are used
     */
    public static String newRunId(LocalDateTime time, String settingsHash) {
        String hex = settingsHash == null
                ? ""
                : settingsHash.toLowerCase(Locale.ROOT).replaceAll("[^0-9a-f]", "");
        hex = (hex + "000000").substring(0, 6);
        return RUN_TIME.format(time) + "-" + hex;
    }

    /** @return true for a well-formed run ID */
    public static boolean isRunId(String s) {
        return s != null && RUN_ID.matcher(s).matches();
    }

    private static String checkRunId(String runId) {
        if (!isRunId(runId)) {
            throw new IllegalArgumentException("Not a run ID: " + runId);
        }
        return runId;
    }

    /**
     * Makes text safe as part of a file name on every platform: invalid characters removed,
     * non-ASCII replaced by {@code _}, trailing dots and spaces dropped, Windows reserved device
     * names suffixed with {@code _}, capped at {@code max} characters.
     *
     * @param fallback used when nothing is left
     */
    public static String sanitize(String text, int max, String fallback) {
        String s = text == null ? "" : GeneralTools.stripInvalidFilenameChars(text);
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            sb.append(ch < 0x20 || ch > 0x7E ? '_' : ch);
        }
        s = sb.toString().strip();
        if (s.length() > max) {
            s = s.substring(0, max);
        }
        s = s.replaceAll("[. ]+$", "");
        if (s.isEmpty()) {
            s = fallback;
        }
        int dot = s.indexOf('.');
        String stem = (dot < 0 ? s : s.substring(0, dot)).strip().toUpperCase(Locale.ROOT);
        if (WINDOWS_RESERVED.contains(stem)) {
            s = (dot < 0 ? s : s.substring(0, dot)) + "_" + (dot < 0 ? "" : s.substring(dot));
        }
        return s;
    }
}
