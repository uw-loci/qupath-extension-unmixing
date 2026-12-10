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
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import qupath.ext.unmixing.inputs.InputCorrection;
import qupath.ext.unmixing.run.OutputPyramid;
import qupath.ext.unmixing.run.RunRecord;

/**
 * Settings of one unmixing run, parsed from the option map the scripting methods take. Unknown
 * keys and values are errors, so a mistyped option is never silently ignored.
 *
 * @param normalization "none", "L1" or "L2": how the references are scaled before the fit
 * @param residual "rms", "relative" or "none" (no residual channel)
 * @param nanPolicy "zero" or "nan": what pixels that cannot be fit become
 * @param planes "all" (every z-slice and time point) or "current" (plane {@code z}, {@code t})
 * @param z z-slice for {@code planes = "current"}
 * @param t time point for {@code planes = "current"}
 * @param region "image" or "annotations" (the annotations' bounding box, 0 outside them)
 * @param regionClass with {@code region = "annotations"}: use every area annotation of this class;
 *     empty = the selected annotations (one image only)
 * @param output "image" (a new image) or "measurements" (mean abundances on the annotations)
 * @param name name of the new image; {@code {image}}, {@code {refs}} and {@code {date}} are filled in
 * @param copyAnnotations copy the source's annotations to the new image
 * @param existing "update" (refresh an earlier output entry) or "add" (always a new entry)
 * @param workers Python processes; 0 = the preference
 * @param failOnWarnings stop when the data check has warnings
 * @param trigger what started the run, recorded in the run record
 * @param rerunOf the run this run replays (rerun.groovy, workflow steps), or empty; the record
 *     then says whether each image's fingerprint matches that run's
 * @param referencesSha256 SHA-256 the reference file must have, or empty for no check (generated
 *     scripts set it, so a set edited later stops the script instead of changing its result)
 * @param regionIds with {@code region = "annotations"}: IDs of the region annotations, found on
 *     the image at run time instead of the selection (workflow steps and reruns); empty = selection
 * @param exposures the images' exposures: "file" (read from the file or the project entry's
 *     metadata), "ignore" (treat as unknown), or milliseconds per channel, comma separated; the
 *     references are rescaled to them when the references record theirs
 * @param offset subtracted from every channel of the image before the fit (and recorded); empty =
 *     none
 * @param offsetClass class of background annotations whose per-channel median is the offset, measured
 *     on each image; empty = none
 * @param solver "nnls" (nonnegative least squares by LUMIC, the default) or "rl" (Richardson-Lucy,
 *     the Poisson maximum-likelihood estimate; the extension's own implementation)
 * @param rlIterations with {@code solver = "rl"}: most iterations per pixel
 * @param rlTolerance with {@code solver = "rl"}: a pixel stops after the first iteration whose L1
 *     change of its abundances is at most this fraction of their L1 norm; 0 = always run {@code
 *     rlIterations}
 */
public record UnmixingSettings(
        String normalization,
        String residual,
        String nanPolicy,
        String planes,
        int z,
        int t,
        String region,
        String regionClass,
        String output,
        String name,
        boolean copyAnnotations,
        String existing,
        int workers,
        boolean failOnWarnings,
        String trigger,
        String rerunOf,
        String referencesSha256,
        List<String> regionIds,
        String exposures,
        List<Double> offset,
        String offsetClass,
        String solver,
        int rlIterations,
        double rlTolerance) {

    /** Solver option value: nonnegative least squares by LUMIC (the default). */
    public static final String SOLVER_NNLS = "nnls";

    /** Solver option value: Richardson-Lucy (Poisson maximum likelihood). */
    public static final String SOLVER_RL = "rl";

    /**
     * Default most Richardson-Lucy iterations per pixel; {@code RL_DEFAULT_ITERATIONS} in {@code
     * init_unmixing.py}. Measured in 06p_rl.md: with the default tolerance, real 5-channel data stop
     * after about 70 iterations on average, a 32-band field after about 500.
     */
    public static final int RL_DEFAULT_ITERATIONS = 1000;

    /** Default Richardson-Lucy per-pixel stop; {@code RL_DEFAULT_TOLERANCE} in {@code init_unmixing.py}. */
    public static final double RL_DEFAULT_TOLERANCE = 1e-4;

    /** Most Richardson-Lucy iterations accepted. */
    public static final int RL_MAX_ITERATIONS = 100_000;

    /** Tile edge in pixels; QuPath's preferred size. */
    public static final int TILE_SIZE = OutputPyramid.TILE_SIZE;

    /** Default name of the new image (02_design: {@code <source> [unmixed: <refs>]}). */
    public static final String DEFAULT_NAME = "{image} [unmixed: {refs}]";

    static final List<String> NORMALIZATIONS = List.of("none", "L1", "L2");
    static final List<String> RESIDUALS = List.of("rms", "relative", "none");
    static final List<String> NAN_POLICIES = List.of("zero", "nan");
    static final List<String> PLANES = List.of("all", "current");
    static final List<String> REGIONS = List.of("image", "annotations");
    static final List<String> OUTPUTS = List.of("image", "measurements");
    static final List<String> EXISTING = List.of("update", "add");
    static final List<String> SOLVERS = List.of(SOLVER_NNLS, SOLVER_RL);
    static final List<String> TRIGGERS = List.of(
            RunRecord.TRIGGER_SCRIPT,
            RunRecord.TRIGGER_DIALOG,
            RunRecord.TRIGGER_GENERATED_SCRIPT,
            RunRecord.TRIGGER_RERUN);

    /** Every option key, in the order scripts list them. */
    public static final List<String> KEYS = List.of(
            "normalization",
            "residual",
            "nanPolicy",
            "planes",
            "z",
            "t",
            "region",
            "regionClass",
            "output",
            "name",
            "copyAnnotations",
            "existing",
            "workers",
            "failOnWarnings",
            "trigger",
            "rerunOf",
            "referencesSha256",
            "regionIds",
            "exposures",
            "offset",
            "offsetClass",
            "solver",
            "rlIterations",
            "rlTolerance");

    /** Validates every field. */
    public UnmixingSettings {
        check("normalization", normalization, NORMALIZATIONS);
        check("residual", residual, RESIDUALS);
        check("nanPolicy", nanPolicy, NAN_POLICIES);
        check("planes", planes, PLANES);
        check("region", region, REGIONS);
        check("output", output, OUTPUTS);
        check("existing", existing, EXISTING);
        check("trigger", trigger, TRIGGERS);
        if (z < 0 || t < 0) {
            throw new IllegalArgumentException("z and t must be 0 or more");
        }
        if (workers < 0) {
            throw new IllegalArgumentException("workers must be 0 (automatic) or more");
        }
        regionClass = regionClass == null ? "" : regionClass.strip();
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name must not be empty");
        }
        if ("measurements".equals(output) && !"annotations".equals(region)) {
            throw new IllegalArgumentException(
                    "output 'measurements' needs region 'annotations': the measurements go on the annotations");
        }
        rerunOf = rerunOf == null ? "" : rerunOf.strip();
        if (!rerunOf.isEmpty() && !qupath.ext.unmixing.run.UnmixingPaths.isRunId(rerunOf)) {
            throw new IllegalArgumentException(
                    "rerunOf must be a run ID such as 20261203-131834-d9ea99, not " + rerunOf);
        }
        referencesSha256 =
                referencesSha256 == null ? "" : referencesSha256.strip().toLowerCase(Locale.ROOT);
        if (!referencesSha256.isEmpty() && !referencesSha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("referencesSha256 must be 64 hex digits, not " + referencesSha256);
        }
        regionIds = regionIds == null ? List.of() : List.copyOf(regionIds);
        for (String id : regionIds) {
            try {
                java.util.UUID.fromString(id);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("regionIds must be annotation IDs (UUIDs), not " + id);
            }
        }
        if (!regionIds.isEmpty() && (!"annotations".equals(region) || !regionClass.isEmpty())) {
            throw new IllegalArgumentException("regionIds needs region 'annotations' without regionClass");
        }
        exposures = exposures == null || exposures.isBlank() ? "file" : exposures.strip();
        if (!"file".equalsIgnoreCase(exposures) && !"ignore".equalsIgnoreCase(exposures)) {
            double[] ms = InputCorrection.numbers(exposures, "exposures");
            for (double d : ms) {
                if (!(d > 0)) {
                    throw new IllegalArgumentException(
                            "exposures must be 'file', 'ignore' or positive milliseconds per " + "channel, not " + d);
                }
            }
            exposures = InputCorrection.joinExact(ms);
        } else {
            exposures = exposures.toLowerCase(Locale.ROOT);
        }
        offset = offset == null ? List.of() : List.copyOf(offset);
        if (offset.stream().allMatch(d -> d == 0)) {
            offset = List.of();
        }
        offsetClass = offsetClass == null ? "" : offsetClass.strip();
        if (!offset.isEmpty() && !offsetClass.isEmpty()) {
            throw new IllegalArgumentException(
                    "Give either offset (values) or offsetClass (background annotations), not both");
        }
        check("solver", solver, SOLVERS);
        if (rlIterations < 1 || rlIterations > RL_MAX_ITERATIONS) {
            throw new IllegalArgumentException(
                    "rlIterations must be from 1 to " + RL_MAX_ITERATIONS + ", not " + rlIterations);
        }
        if (!(rlTolerance >= 0 && rlTolerance < 1)) {
            throw new IllegalArgumentException("rlTolerance must be 0 or more and below 1, not " + rlTolerance);
        }
    }

    /** The defaults: L1, RMS residual, unfit pixels 0, every plane, whole image, new image, NNLS. */
    public static UnmixingSettings defaults() {
        return fromOptions(Map.of());
    }

    /**
     * Parses an option map. Values may be strings, numbers or booleans as a Groovy map gives them.
     *
     * @throws IllegalArgumentException for an unknown key or value
     */
    public static UnmixingSettings fromOptions(Map<String, ?> options) {
        Map<String, ?> o = options == null ? Map.of() : options;
        Set<String> unknown = new TreeSet<>(o.keySet());
        KEYS.forEach(unknown::remove);
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException(
                    "Unknown option(s): " + String.join(", ", unknown) + ". Known: " + String.join(", ", KEYS));
        }
        String solver = str(o, "solver", SOLVER_NNLS);
        if (!SOLVER_RL.equals(solver) && (o.get("rlIterations") != null || o.get("rlTolerance") != null)) {
            throw new IllegalArgumentException("rlIterations and rlTolerance need solver 'rl'");
        }
        return new UnmixingSettings(
                str(o, "normalization", "L1"),
                str(o, "residual", "rms"),
                str(o, "nanPolicy", "zero"),
                str(o, "planes", "all"),
                integer(o, "z", 0),
                integer(o, "t", 0),
                str(o, "region", "image"),
                str(o, "regionClass", ""),
                str(o, "output", "image"),
                str(o, "name", DEFAULT_NAME),
                bool(o, "copyAnnotations", true),
                str(o, "existing", "update"),
                integer(o, "workers", 0),
                bool(o, "failOnWarnings", false),
                str(o, "trigger", RunRecord.TRIGGER_SCRIPT),
                str(o, "rerunOf", ""),
                str(o, "referencesSha256", ""),
                stringList(o, "regionIds"),
                exposuresOption(o.get("exposures")),
                offsetOption(o.get("offset")),
                str(o, "offsetClass", ""),
                solver,
                integer(o, "rlIterations", RL_DEFAULT_ITERATIONS),
                decimal(o, "rlTolerance", RL_DEFAULT_TOLERANCE));
    }

    /**
     * @return these settings as an option map in {@link #KEYS} order; every key is present except
     *     {@code rerunOf}, {@code referencesSha256}, {@code regionIds}, {@code offset} and {@code
     *     offsetClass} when empty, {@code exposures} when "file", and the solver keys with the
     *     default solver (so NNLS runs read as they did before the solver option)
     */
    public Map<String, Object> toOptions() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("normalization", normalization);
        m.put("residual", residual);
        m.put("nanPolicy", nanPolicy);
        m.put("planes", planes);
        m.put("z", z);
        m.put("t", t);
        m.put("region", region);
        m.put("regionClass", regionClass);
        m.put("output", output);
        m.put("name", name);
        m.put("copyAnnotations", copyAnnotations);
        m.put("existing", existing);
        m.put("workers", workers);
        m.put("failOnWarnings", failOnWarnings);
        m.put("trigger", trigger);
        if (!rerunOf.isEmpty()) {
            m.put("rerunOf", rerunOf);
        }
        if (!referencesSha256.isEmpty()) {
            m.put("referencesSha256", referencesSha256);
        }
        if (!regionIds.isEmpty()) {
            m.put("regionIds", regionIds);
        }
        if (!"file".equals(exposures)) {
            m.put("exposures", exposures);
        }
        if (!offset.isEmpty()) {
            m.put("offset", offset);
        }
        if (!offsetClass.isEmpty()) {
            m.put("offsetClass", offsetClass);
        }
        if (richardsonLucy()) {
            m.put("solver", solver);
            m.put("rlIterations", rlIterations);
            m.put("rlTolerance", rlTolerance);
        }
        return m;
    }

    /** @return a copy with another trigger */
    public UnmixingSettings withTrigger(String newTrigger) {
        return with("trigger", newTrigger);
    }

    /** @return a copy with one option changed ({@code null} removes it) */
    public UnmixingSettings with(String key, Object value) {
        Map<String, Object> m = toOptions();
        if (value == null) {
            m.remove(key);
        } else {
            m.put(key, value);
        }
        return fromOptions(m);
    }

    /** @return true when the Richardson-Lucy solver runs */
    public boolean richardsonLucy() {
        return SOLVER_RL.equals(solver);
    }

    /**
     * @return the Richardson-Lucy stopping rule in words, e.g. "at most 1000 iterations per pixel,
     *     stopping when the abundances change by at most 0.0001 of their sum"; null for NNLS
     */
    public String rlStopText() {
        if (!richardsonLucy()) {
            return null;
        }
        return rlTolerance > 0
                ? String.format(
                        Locale.ROOT,
                        "at most %d iterations per pixel, stopping when the abundances change by at most %s of "
                                + "their sum",
                        rlIterations,
                        formatTolerance(rlTolerance))
                : String.format(Locale.ROOT, "%d iterations per pixel (no early stop)", rlIterations);
    }

    /** @return a tolerance as written in records and scripts, e.g. "0.0001" or "1e-07" */
    public static String formatTolerance(double t) {
        String plain = java.math.BigDecimal.valueOf(t).stripTrailingZeros().toPlainString();
        return plain.length() <= 8 ? plain : String.format(Locale.ROOT, "%.3g", t);
    }

    /** @return true when the region is every area annotation of {@link #regionClass} */
    public boolean regionByClass() {
        return "annotations".equals(region) && !regionClass.isEmpty();
    }

    /** @return true when a residual channel is written */
    public boolean hasResidual() {
        return !"none".equals(residual);
    }

    /** @return the residual mode sent to Python ("rms" when no channel is written) */
    public String pythonResidual() {
        return hasResidual() ? residual : "rms";
    }

    /**
     * Most components the optional GPU solver takes (its cost doubles with each one); above it LUMIC
     * solves on the CPU. Same value as {@code GPU_MAX_COMPONENTS} in {@code init_unmixing.py}.
     */
    public static final int GPU_MAX_COMPONENTS = 10;

    /** Largest GPU-vs-LUMIC difference accepted; {@code GPU_TOLERANCE} in {@code init_unmixing.py}. */
    public static final double GPU_TOLERANCE = 1e-8;

    /**
     * @return the solver as the fingerprint records it: {@link #solverFor} alone, or with {@code
     *     +gpu} when the GPU solver produced any tile (its output can differ from LUMIC's in the last
     *     bits)
     */
    public static String solverLabel(int k, boolean gpu) {
        return gpu ? solverFor(k) + "+gpu" : solverFor(k);
    }

    /**
     * @return the solver as the fingerprint and the run record name it: {@link #solverLabel} for
     *     NNLS; for Richardson-Lucy {@code rl(iterations=N,tolerance=T)}, with {@code +gpu} when the
     *     GPU produced any tile
     */
    public String runSolverLabel(int k, boolean gpu) {
        if (!richardsonLucy()) {
            return solverLabel(k, gpu);
        }
        String rl = "rl(iterations=" + rlIterations + ",tolerance=" + formatTolerance(rlTolerance) + ")";
        return gpu ? rl + "+gpu" : rl;
    }

    /** @return the LUMIC solver for {@code k} components, as {@code init_unmixing.solver_for} picks it */
    public static String solverFor(int k) {
        return k <= 6 ? "auto" : "nnls";
    }

    /**
     * The new image's name.
     *
     * @param image source image name
     * @param refs reference set name
     * @param date run date, e.g. {@code 2026-12-02}
     */
    public String outputName(String image, String refs, String date) {
        return name.replace("{image}", image).replace("{refs}", refs).replace("{date}", date);
    }

    /**
     * @return SHA-256 hex of these settings, the reference hash, the source and the clock, for run
     *     IDs (two runs started in the same second get different IDs)
     */
    public String hash(String referencesSha256, String source) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            String text = toOptions() + "|" + referencesSha256 + "|" + source + "|" + System.nanoTime();
            return HexFormat.of().formatHex(md.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void check(String key, String value, List<String> allowed) {
        if (value == null || !allowed.contains(value)) {
            throw new IllegalArgumentException(
                    "Option " + key + " must be one of " + String.join(", ", allowed) + ", not " + value);
        }
    }

    private static String str(Map<String, ?> o, String key, String dflt) {
        Object v = o.get(key);
        if (v == null) {
            return dflt;
        }
        String s = v.toString();
        return switch (key) {
            case "normalization" -> {
                String up = s.toUpperCase(Locale.ROOT);
                yield "NONE".equals(up) ? "none" : up;
            }
            case "name", "regionClass", "rerunOf", "referencesSha256", "offsetClass" -> s;
            default -> s.toLowerCase(Locale.ROOT);
        };
    }

    /** @return the exposures option as text: "file", "ignore", or numbers joined by commas */
    private static String exposuresOption(Object v) {
        if (v == null) {
            return "file";
        }
        if (v instanceof CharSequence cs) {
            return cs.toString();
        }
        return InputCorrection.joinExact(InputCorrection.numbers(v, "exposures"));
    }

    /** @return the offset option as numbers; empty for none */
    private static List<Double> offsetOption(Object v) {
        if (v == null || (v instanceof CharSequence cs && cs.toString().isBlank())) {
            return List.of();
        }
        return java.util.Arrays.stream(InputCorrection.numbers(v, "offset"))
                .boxed()
                .toList();
    }

    /** @return the offset as an array, or null for none */
    public double[] offsetValues() {
        return offset.isEmpty()
                ? null
                : offset.stream().mapToDouble(Double::doubleValue).toArray();
    }

    private static List<String> stringList(Map<String, ?> o, String key) {
        Object v = o.get(key);
        if (v == null) {
            return List.of();
        }
        if (v instanceof java.util.Collection<?> c) {
            return c.stream().map(String::valueOf).toList();
        }
        String s = v.toString().strip();
        return s.isEmpty() ? List.of() : List.of(s.split("\\s*,\\s*"));
    }

    private static double decimal(Map<String, ?> o, String key, double dflt) {
        Object v = o.get(key);
        if (v == null) {
            return dflt;
        }
        if (v instanceof Number n) {
            return n.doubleValue();
        }
        try {
            return Double.parseDouble(v.toString().strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Option " + key + " must be a number, not " + v);
        }
    }

    private static int integer(Map<String, ?> o, String key, int dflt) {
        Object v = o.get(key);
        if (v == null) {
            return dflt;
        }
        if (v instanceof Number n) {
            if (n.doubleValue() != Math.rint(n.doubleValue())) {
                throw new IllegalArgumentException("Option " + key + " must be a whole number, not " + v);
            }
            return n.intValue();
        }
        try {
            return Integer.parseInt(v.toString().strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Option " + key + " must be a whole number, not " + v);
        }
    }

    private static boolean bool(Map<String, ?> o, String key, boolean dflt) {
        Object v = o.get(key);
        if (v == null) {
            return dflt;
        }
        if (v instanceof Boolean b) {
            return b;
        }
        String s = v.toString().strip().toLowerCase(Locale.ROOT);
        if ("true".equals(s) || "false".equals(s)) {
            return Boolean.parseBoolean(s);
        }
        throw new IllegalArgumentException("Option " + key + " must be true or false, not " + v);
    }
}
