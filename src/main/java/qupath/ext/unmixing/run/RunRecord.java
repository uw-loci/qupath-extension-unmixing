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

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import qupath.ext.unmixing.check.Identifiability;
import qupath.ext.unmixing.check.PreflightReport;
import qupath.ext.unmixing.spectra.ReferenceSet;

/**
 * The run record, {@code runs/<runId>/run.json} (schema {@code qupath-unmixing-run} version 1,
 * 02c section 8), and its readable twin {@code run.txt}. Field names become snake_case JSON keys.
 */
public final class RunRecord {

    /** Value of {@link #schema}. */
    public static final String SCHEMA = "qupath-unmixing-run";
    /** Current {@link #schemaVersion}. */
    public static final int SCHEMA_VERSION = 1;

    /** Run kinds. */
    public static final String KIND_UNMIX = "unmix";

    public static final String KIND_REFERENCES_FROM_ANNOTATIONS = "references_from_annotations";
    public static final String KIND_REFERENCES_FROM_LIBRARY = "references_from_library";
    public static final String KIND_CANDIDATE_SPECTRA = "candidate_spectra";
    public static final String KIND_MCR_ALS = "references_mcr_als";
    public static final String KIND_REFERENCES_SAVED = "references_saved";
    public static final String KIND_FPBASE_DOWNLOAD = "fpbase_download";
    public static final String KIND_PREVIEW = "preview";
    /** Linear virtual channels added as a project entry (no file). */
    public static final String KIND_LINEAR_CHANNELS = "linear_channels";

    /** Run and image statuses. */
    public static final String STATUS_RUNNING = "running";

    public static final String STATUS_COMPLETE = "complete";
    public static final String STATUS_PARTIAL = "partial";
    public static final String STATUS_FAILED = "failed";
    public static final String STATUS_CANCELED = "canceled";
    public static final String STATUS_SKIPPED = "skipped";

    /** Triggers. */
    public static final String TRIGGER_DIALOG = "dialog";

    public static final String TRIGGER_SCRIPT = "script";
    public static final String TRIGGER_GENERATED_SCRIPT = "generated_script";
    public static final String TRIGGER_RERUN = "rerun";

    private static final Gson GSON = new GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
            .serializeNulls()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create();

    public String schema = SCHEMA;
    public int schemaVersion = SCHEMA_VERSION;
    public String runId;
    public String kind;
    public String startedUtc;
    public String finishedUtc;
    public String status = STATUS_RUNNING;
    public String trigger;
    /** The run this run replays (rerun.groovy, workflow steps), or null. */
    public String rerunOf;

    public Software software = new Software();
    public ProjectInfo project;
    public References references;
    /** One entry per output component (the channel's record entry): the cone test of its reference. */
    public List<ComponentCheck> components;

    public Settings settings;
    public List<Map<String, Object>> preflight = new ArrayList<>();
    public List<ImageResult> images = new ArrayList<>();
    public List<NetworkUse> network = new ArrayList<>();
    public Outputs outputs = new Outputs();
    /** Options of a reference build or Preview, as given; null for unmixing runs. */
    public Map<String, Object> options;
    /** What a reference build or Preview read and made; null for unmixing runs. */
    public Build build;

    /** Software versions. */
    public static final class Software {
        public String extension;
        public String lumic;
        public String qupath;
        public String java = System.getProperty("java.version");
        public String python;
        public String numpy;
        public String scipy;
        public String scikitLearn;
        public String os = System.getProperty("os.name") + " " + System.getProperty("os.version") + " "
                + System.getProperty("os.arch");
    }

    /** The project the run belongs to. */
    public static final class ProjectInfo {
        public String name;
        public String path;
    }

    /** The reference set used. */
    public static final class References {
        /** The set's name (file name without .json; a run copy keeps the original name). */
        public String name;

        public String file;
        public String sha256;
        public List<String> names;
        public int nComponents;
        public int nChannels;
        public double[] wavelengthsNm;
        public String copy;
    }

    /**
     * One output component: how far its reference is from every nonnegative mix of the others
     * (cone test, references scaled to length 1; 0 = reproduced exactly, 1 = nothing in common).
     */
    public static final class ComponentCheck {
        /** Output channel index (0 = first component). */
        public int channel;

        public String name;
        public double coneDistance;
        /** The nearest mix of the other references, e.g. "0.61 DAPI + 0.59 PD-L1". */
        public String nearestMix;
        /** "separable", "close to a mix of the others" or "matches a mix of the others". */
        public String verdict;
        /** What the verdict means for this channel, or null when separable. */
        public String note;
    }

    /** The shuffled re-mix score of one image or Preview (see RemixScore.method). */
    public static final class RemixScore {
        /** Always "a ranking of the components, not an accuracy". */
        public String about;
        /** How it was made, with the noise model. */
        public String method;

        public String normalization;
        public int pixels;
        public long seed;
        /** How the pixels were chosen. */
        public String sample;
        /** Gaussian noise per channel (the first fit's RMS residual). */
        public double[] noiseSd;
        /** Pearson r per component, in reference order; null = 0 in every sampled pixel. */
        public Map<String, Double> scores;
        /** Fraction of sampled pixels where the first fit gave the component a nonzero abundance. */
        public Map<String, Double> nonzeroFraction;
        /** Components scoring below {@link #lowThreshold}, lowest first. */
        public List<String> below;

        public Double lowThreshold;
        /** Mean score over all components, a component without a score counted as 0. */
        public Double mean;
        /** Why no score was made, or null. */
        public String error;

        /** @return one line for run.txt */
        public String toText() {
            if (error != null) {
                return "re-mix score not computed: " + error;
            }
            List<String> parts = new ArrayList<>();
            for (Map.Entry<String, Double> e : scores.entrySet()) {
                parts.add(
                        e.getValue() == null
                                ? e.getKey() + " n/a (0 in every sampled pixel)"
                                : String.format(Locale.ROOT, "%s %.2f", e.getKey(), e.getValue()));
            }
            return String.format(
                    Locale.ROOT,
                    "re-mix score (%s; %d pixels, %s): %s%s%s",
                    about,
                    pixels,
                    normalization,
                    String.join(", ", parts),
                    below == null || below.isEmpty()
                            ? ""
                            : String.format(Locale.ROOT, "; below %.2f: %s", lowThreshold, String.join(", ", below)),
                    mean == null ? "" : String.format(Locale.ROOT, "; mean %.2f (n/a counted as 0)", mean));
        }
    }

    /** Unmixing settings. */
    public static final class Settings {
        public String normalization;
        public String residual;
        public String nanPolicy;
        public String planes;
        /** z-slice unmixed with {@code planes = "current"}; null with "all". */
        public Integer z;
        /** Time point unmixed with {@code planes = "current"}; null with "all". */
        public Integer t;
        /** "image" or "annotations". */
        public String region;
        /** Annotation class that set the region, or null for the selected annotations / whole image. */
        public String regionClass;
        /** "image" or "measurements". */
        public String output;

        public int tileSize;
        public int workers;
        public String compression;
        public String solver;
        /**
         * The optional GPU solver: null when it was not requested, else what the Python processes
         * reported ("on: card, CuPy and CUDA versions" or "requested but off: why").
         */
        public String gpuSolver;
        /** The Richardson-Lucy solver's settings, or null when NNLS ran. */
        public RichardsonLucy richardsonLucy;
        /** "update" (refresh an earlier output entry whose fingerprint matches) or "add". */
        public String existing;
        /** Name template of the new image. */
        public String name;

        public Boolean copyAnnotations;
        public Boolean failOnWarnings;
        /** The exposures option: "file", "ignore" or ms per channel. */
        public Object exposures;
        /** The offset option as entered, or null. */
        public double[] offset;
        /** Class of the background annotations the offset is measured on, or null. */
        public String offsetClass;
        /** How data-check warnings were passed, or null when there were none. */
        public String warningsOverride;
        /** SHA-256 the reference file had to have (generated scripts), or null. */
        public String referencesSha256Required;
    }

    /** Settings of the optional Richardson-Lucy solver. */
    public static final class RichardsonLucy {
        /** What it is and where the method comes from. */
        public String method;
        /** Most iterations per pixel. */
        public int maxIterations;
        /** Per-pixel stop: relative L1 change of the abundances; 0 = no early stop. */
        public double tolerance;
        /** The stopping rule in words. */
        public String stopRule;
    }

    /** What the Richardson-Lucy solver did for one image. */
    public static final class RichardsonLucyResult {
        public long pixels;
        public double iterationsMean;
        public long iterationsMax;
        /** Pixels that reached the iteration limit without meeting the tolerance. */
        public long pixelsAtLimit;
        /** Pixel values below 0 set to 0 before the fit (after any offset subtraction). */
        public long inputValuesClipped;
        /** Reference values below 0 set to 0. */
        public long referenceValuesClipped;
        /** Tiles the GPU solved, or null when the GPU solver was off. */
        public Long gpuTiles;
        /** Tiles the CPU solved although the GPU solver was on, or null when it was off. */
        public Long cpuTiles;
        /** Pixels the CPU also solved to check the GPU, or null when the GPU solver was off. */
        public Long checkedPixels;
        /** Largest |GPU - CPU| over those pixels as a fraction of the largest abundance, or null. */
        public Double maxRelativeDifference;
        /** Why the CPU solved tiles, or null. */
        public String notes;
        /** All of the above in one line. */
        public String summary;
    }

    /** The part of an image a run covered. */
    public static final class Region {
        /** "whole image", "selected annotations", "annotations by ID" or "annotations of class X". */
        public String kind;

        public int x;
        public int y;
        public int width;
        public int height;
        /** Plane covered, or null for every plane. */
        public Integer z;

        public Integer t;
        /** One per region annotation: ID, plane and geometry (WKT, image pixels). */
        public List<Shape> shapes;
        /** SHA-256 of the bounds, planes and shapes. */
        public String sha256;
    }

    /** The GPU solver's tiles and its check against LUMIC, for one image. */
    public static final class GpuSolver {
        /** Tiles whose result came from the GPU. */
        public long gpuTiles;
        /** Tiles LUMIC solved on the CPU instead (the GPU differed, declined or failed). */
        public long lumicTiles;
        /** Pixels LUMIC also solved, to check the GPU's result. */
        public long checkedPixels;
        /**
         * Largest |GPU - LUMIC| over the checked pixels, as a fraction of the largest abundance LUMIC
         * gave them in the same tile; null when nothing was checked or it was not finite.
         */
        public Double maxRelativeDifference;
        /** The largest difference accepted; beyond it LUMIC's result replaced the GPU's. */
        public double tolerance;
        /** Why tiles went to LUMIC, or null. */
        public String notes;
    }

    /** Saturated pixels per input channel over every pixel the run processed (raw values). */
    public static final class Saturation {
        /** The value counted as saturated, in words, or null when not measured. */
        public String value;
        /** Why saturation could not be measured (floating-point pixels), or null. */
        public String notMeasured;
        /** Pixels processed, summed over {@link #planes}. */
        public long processedPixels;

        public int planes;
        /** One pixel's area in um^2, or null when the image has no pixel size. */
        public Double pixelAreaUm2;

        public Double processedAreaUm2;
        /** Pixels saturated in at least one channel. */
        public long anyChannelPixels;

        public double anyChannelPercent;
        /** One entry per input channel, saturated or not. */
        public List<SaturatedChannel> channels;
        /** The warning shown, or null when no pixel was saturated. */
        public String warning;
        /** What the count cannot see (a camera maximum below the file's). */
        public String note;
        /** The pixel sample, when the counts are an estimate from one (linear channels); null when exact. */
        public String sample;

        /** @return the warning, "none" or why it was not measured, for run.txt */
        public String toText() {
            if (warning != null) {
                return warning;
            }
            if (notMeasured != null) {
                return "Saturation: could not be measured: " + notMeasured + ".";
            }
            if (sample != null) {
                return String.format(
                        Locale.ROOT,
                        "Saturation (an estimate from a sample, %s): none in the sample of %,d pixels.",
                        sample,
                        processedPixels);
            }
            return String.format(
                    Locale.ROOT,
                    "Saturation: no saturated pixels (value %s) in any channel of the %,d pixels processed.",
                    value,
                    processedPixels);
        }
    }

    /** One input channel's saturated pixels. */
    public static final class SaturatedChannel {
        public int channel;
        public String name;
        public long pixels;
        /** pixels x the pixel area, or null without a pixel size. */
        public Double areaUm2;
        /** Of the processed pixels. */
        public double percent;
    }

    /** One region annotation. */
    public static final class Shape {
        public String id;
        public int z;
        public int t;
        public String wkt;
    }

    /** One image's outcome. */
    public static final class ImageResult {
        public String sourceName;
        public String sourceEntryId;
        public String sourceUri;
        public int width;
        public int height;
        public int channels;
        public int z;
        public int t;
        public Double pixelSizeUm;
        public String status;
        public String message;
        public String outputFile;
        public String outputEntryId;
        public String outputEntryName;
        public String supersededFile;
        public long tiles;
        public double seconds;
        public long solvedPixels;
        public long zeroPixels;
        public long nanPixels;
        public long bvlsFallbackPixels;
        /** The solver that ran, as the Python process names it (several joined by "; "), or null. */
        public String solverPath;
        /** What the GPU solver did for this image, or null when it was off. */
        public GpuSolver gpu;
        /** What the Richardson-Lucy solver did for this image, or null when NNLS ran. */
        public RichardsonLucyResult richardsonLucy;

        public Double relativeResidual;
        /** SHA-256 of the computed level-0 values (see UnmixedImageServer.pixelHash), or null. */
        public String pixelSha256;
        /** What the data check's saturation sample read, or null. */
        public String saturationSample;
        /** Saturated pixels counted over everything unmixed or measured, or null when nothing ran. */
        public Saturation saturation;
        /** The region unmixed or measured. */
        public Region region;
        /** SHA-256 of the source values unmixed (see UnmixedImageServer.inputHash), or null. */
        public String inputSha256;
        /** SHA-256 of {@link #fingerprintParts}: everything that determines the output. */
        public String fingerprint;
        /** Source pixels, region, references, settings and versions, as compared for "update". */
        public Map<String, String> fingerprintParts;
        /** What happened to the project entry and why (added, refreshed, new entry beside another). */
        public String entryDecision;
        /** The earlier output entry compared with, or null. */
        public String earlierEntryId;

        public String earlierFingerprint;
        /** For a rerun: whether this image's fingerprint matches the replayed run's. */
        public String rerunCheck;
        /** The shuffled re-mix score on a sample of this image, or null. */
        public RemixScore remixScore;
        /** The offset and exposure rescaling applied before the fit, or null when not computed. */
        public Inputs inputs;
    }

    /** What one image's pixels and the references went through before the fit. */
    public static final class Inputs {
        /** The image's exposure per channel in ms, or null when unknown. */
        public double[] exposuresMs;
        /** Where {@link #exposuresMs} came from, or why it is unknown. */
        public String exposureSource;
        /** Whether the references were rescaled to the image's exposures, and why. */
        public String exposureScaling;
        /** Per component, the factor each channel of its reference was multiplied by; null when not rescaled. */
        public Map<String, double[]> scaleFactors;
        /** Subtracted from every channel of the image before the fit, or null for none. */
        public double[] offset;
        /** Where {@link #offset} came from (entered, or measured on background annotations). */
        public String offsetSource;

        /** Components treated as exposure-free (library curves), scaled by the image's exposures alone; null for none. */
        public List<String> exposureFree;
    }

    /** A download from fpbase.org the run used. */
    public static final class NetworkUse {
        public String url;
        public Integer spectrumId;
        public String name;
        public String retrievedUtc;
        public String sha256;
        /** Folder the curve was cached in on this computer. */
        public String cacheDir;
    }

    /** Files the run wrote. */
    public static final class Outputs {
        public String referencesFile;
        /** SHA-256 of {@link #referencesFile} as written, or null. */
        public String referencesSha256;

        public String rerunScript;
    }

    /** A reference build or a Preview: its input and what it made. */
    public static final class Build {
        /** Preview: the offset and exposure rescaling applied, or null. */
        public Inputs inputs;

        public String imageName;
        public String imageEntryId;
        public String imageUri;
        public Integer z;
        public Integer t;
        /** Annotations read (ID, plane, geometry); names are left out. */
        public List<Shape> regions;
        /** Classes of the annotations read, in the order of {@link #regions}. */
        public List<String> regionClasses;
        /** The pixel sample (candidates, MCR-ALS), as described by the search. */
        public String sample;
        /** The detector curves were sampled through. */
        public String detector;
        /** Curves sampled (library route). */
        public List<String> curves;
        /** Components made, with their values. */
        public List<BuiltComponent> components;
        /** One-line result, e.g. MCR-ALS's stop reason. */
        public String result;
        /** Preview: the shuffled re-mix score on the preview's pixels, or null. */
        public RemixScore remixScore;
        /** Linear channels: the entry, weights and comparison with the default solver, or null. */
        public Map<String, Object> linear;
        /** Preview: saturated pixels in the preview's region, or null. */
        public Saturation saturation;
    }

    /** One component a build made. */
    public static final class BuiltComponent {
        public String name;
        public String source;
        public Long pixels;
        public double[] values;
    }

    /** A new record, started now. */
    public static RunRecord start(String runId, String kind, String trigger) {
        RunRecord r = new RunRecord();
        r.runId = runId;
        r.kind = kind;
        r.trigger = trigger;
        r.startedUtc = Instant.now().toString();
        return r;
    }

    /**
     * Fills {@link #references} from a set (paths relative to the project) and {@link #network}
     * from its rows downloaded from FPbase.
     */
    public void setReferences(ReferenceSet set, UnmixingPaths paths) {
        References ref = new References();
        ref.file = paths == null ? set.path().toString() : paths.relative(set.path());
        ref.sha256 = set.sha256();
        ref.names = new ArrayList<>();
        for (int i = 0; i < set.nComponents(); i++) {
            ref.names.add(set.displayName(i));
        }
        ref.nComponents = set.nComponents();
        ref.nChannels = set.nChannels();
        ref.wavelengthsNm = set.wavelengthsNm();
        if (paths != null && runId != null) {
            ref.copy = paths.relative(paths.runReferencesCopy(runId));
        }
        references = ref;
        network = new ArrayList<>();
        for (int i = 0; i < set.nComponents(); i++) {
            com.google.gson.JsonObject row = set.rowProvenance(i);
            if (row == null
                    || !row.has("source")
                    || !"fpbase_download".equals(row.get("source").getAsString())) {
                continue;
            }
            NetworkUse n = new NetworkUse();
            n.name = set.displayName(i);
            n.url = row.has("url") ? row.get("url").getAsString() : null;
            n.spectrumId = row.has("fpbase_spectrum_id")
                    ? row.get("fpbase_spectrum_id").getAsInt()
                    : null;
            n.retrievedUtc = row.has("retrieved_utc") ? row.get("retrieved_utc").getAsString() : null;
            n.sha256 = row.has("curve_sha256") ? row.get("curve_sha256").getAsString() : null;
            n.cacheDir = row.has("cache_dir") ? row.get("cache_dir").getAsString() : null;
            network.add(n);
        }
    }

    /** Fills {@link #components} from the cone test of the run's references. */
    public void setComponentChecks(List<Identifiability.ComponentDistance> cone) {
        components = new ArrayList<>();
        for (Identifiability.ComponentDistance d : cone) {
            ComponentCheck c = new ComponentCheck();
            c.channel = d.index();
            c.name = d.name();
            c.coneDistance = Math.round(d.distance() * 1e6) / 1e6;
            c.nearestMix = d.mixText();
            c.verdict = d.verdict();
            if (d.matchesMix()) {
                c.note = "The pixel values alone cannot tell this component's light from " + d.mixText()
                        + "; its channel holds the solver's choice, right only where these stains do not overlap.";
            } else if (d.closeToMix()) {
                c.note = "Close to " + d.mixText() + ": trades light with those components, so this channel is "
                        + "noisier and can hold some of their signal.";
            }
            components.add(c);
        }
    }

    /** Copies the data-check rows into the record. */
    public void setPreflight(PreflightReport report) {
        preflight = new ArrayList<>(report.toRecord());
    }

    /** Sets the final status and the finish time. */
    public void finish(String finalStatus) {
        status = finalStatus;
        finishedUtc = Instant.now().toString();
    }

    /** @return the record as JSON */
    public String toJson() {
        return GSON.toJson(this);
    }

    /** Parses a record. */
    public static RunRecord fromJson(String json) throws IOException {
        try {
            RunRecord r = GSON.fromJson(json, RunRecord.class);
            if (r == null || !SCHEMA.equals(r.schema)) {
                throw new IOException("Not an unmixing run record");
            }
            if (r.schemaVersion > SCHEMA_VERSION) {
                throw new IOException("Run record schema version " + r.schemaVersion
                        + " is newer than this extension reads (" + SCHEMA_VERSION + ")");
            }
            return r;
        } catch (JsonParseException e) {
            throw new IOException("Run record is not valid JSON: " + e.getMessage(), e);
        }
    }

    /** Reads {@code run.json}. */
    public static RunRecord read(Path runJson) throws IOException {
        return fromJson(Files.readString(runJson, StandardCharsets.UTF_8));
    }

    /** Writes {@code run.json} and {@code run.txt} for this run, each via a temp file and a move. */
    public void write(UnmixingPaths paths) throws IOException {
        Files.createDirectories(paths.runDir(runId));
        writeAtomically(paths.runJson(runId), toJson() + "\n");
        writeAtomically(paths.runText(runId), toText());
    }

    private static void writeAtomically(Path target, String text) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.writeString(tmp, text, StandardCharsets.UTF_8);
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** @return the record for people: settings, references, data check and per-image outcome */
    public String toText() {
        StringBuilder sb = new StringBuilder();
        line(sb, "Spectral unmixing run %s (%s)", runId, kind);
        line(sb, "Status: %s", status);
        line(sb, "Started: %s   Finished: %s", startedUtc, finishedUtc == null ? "-" : finishedUtc);
        line(sb, "Started from: %s%s", trigger, rerunOf == null ? "" : " (replays run " + rerunOf + ")");
        String python = software.python == null
                ? "Python not started in this run"
                : String.format(
                        Locale.ROOT,
                        "Python %s (numpy %s, scipy %s, scikit-learn %s)",
                        software.python,
                        software.numpy,
                        software.scipy,
                        software.scikitLearn);
        line(
                sb,
                "Software: extension %s, LUMIC %s, QuPath %s, Java %s, %s",
                software.extension,
                software.lumic,
                software.qupath,
                software.java,
                python);
        if (project != null) {
            line(sb, "Project: %s (%s)", project.name, project.path);
        }
        if (references != null) {
            line(
                    sb,
                    "Reference set: %s (%d components x %d channels), SHA-256 %s",
                    references.file,
                    references.nComponents,
                    references.nChannels,
                    references.sha256);
            if (references.names != null) {
                line(sb, "Components: %s", String.join(", ", references.names));
            }
        }
        if (components != null && !components.isEmpty()) {
            List<String> parts = new ArrayList<>();
            for (ComponentCheck c : components) {
                parts.add(String.format(Locale.ROOT, "%s %.3f", c.name, c.coneDistance)
                        + ("separable".equals(c.verdict) ? "" : " (" + c.verdict + ": " + c.nearestMix + ")"));
            }
            line(
                    sb,
                    "Distance from the nearest mix of the other references (0 = reproduced exactly): %s",
                    String.join(", ", parts));
            for (ComponentCheck c : components) {
                if (c.note != null && c.verdict.startsWith("matches")) {
                    line(sb, "FLAGGED channel %s: %s", c.name, c.note);
                }
            }
        }
        if (settings != null) {
            String planes = settings.z == null || settings.t == null
                    ? settings.planes
                    : settings.planes + " (z " + settings.z + ", t " + settings.t + ")";
            String region = settings.regionClass == null
                    ? settings.region
                    : settings.region + " of class " + settings.regionClass;
            line(
                    sb,
                    "Settings: normalization %s, residual %s, unfit pixels %s, planes %s, region %s, "
                            + "output %s, tile %d, Python processes %d, solver %s",
                    settings.normalization,
                    settings.residual,
                    settings.nanPolicy,
                    planes,
                    region,
                    settings.output,
                    settings.tileSize,
                    settings.workers,
                    settings.solver);
            if (settings.existing != null) {
                line(
                        sb,
                        "Earlier outputs: %s; new image name %s; copy annotations %s; failOnWarnings %s",
                        settings.existing,
                        settings.name,
                        settings.copyAnnotations,
                        settings.failOnWarnings);
            }
            if (settings.richardsonLucy != null) {
                line(sb, "Richardson-Lucy: %s; %s", settings.richardsonLucy.method, settings.richardsonLucy.stopRule);
            }
            if (settings.gpuSolver != null) {
                line(sb, "GPU solver: %s", settings.gpuSolver);
            }
            if (settings.warningsOverride != null) {
                line(sb, "Data-check warnings: %s", settings.warningsOverride);
            }
        }
        if (!preflight.isEmpty()) {
            sb.append("\nData check:\n");
            for (Map<String, Object> row : preflight) {
                String sev = String.valueOf(row.get("severity"));
                String tag =
                        switch (sev) {
                            case "error" -> "[REFUSED]";
                            case "warning" -> "[WARNING]";
                            default -> "[NOTE]";
                        };
                line(sb, "  %s %s (%s)", tag, row.get("message"), row.get("code"));
            }
        }
        if (!images.isEmpty()) {
            sb.append("\nImages:\n");
            for (ImageResult im : images) {
                line(
                        sb,
                        "  %s: %s%s%s",
                        im.sourceName,
                        im.status,
                        im.message == null || im.message.isBlank() ? "" : " - " + im.message,
                        im.outputFile == null ? "" : " -> " + im.outputFile);
                if (im.region != null) {
                    line(
                            sb,
                            "    region: %s, x %d y %d, %d x %d%s%s",
                            im.region.kind,
                            im.region.x,
                            im.region.y,
                            im.region.width,
                            im.region.height,
                            im.region.z == null ? ", every plane" : ", z " + im.region.z + " t " + im.region.t,
                            im.region.shapes == null || im.region.shapes.isEmpty()
                                    ? ""
                                    : ", " + im.region.shapes.size() + " annotation(s), geometry SHA-256 "
                                            + im.region.sha256);
                }
                if (im.solverPath != null) {
                    line(sb, "    solver: %s", im.solverPath);
                }
                if (im.richardsonLucy != null) {
                    line(sb, "    %s", im.richardsonLucy.summary);
                }
                if (im.fingerprint != null) {
                    line(sb, "    fingerprint %s (source pixels SHA-256 %s)", im.fingerprint, im.inputSha256);
                }
                if (im.entryDecision != null) {
                    line(sb, "    project entry: %s", im.entryDecision);
                }
                if (im.supersededFile != null) {
                    line(sb, "    earlier file kept: %s", im.supersededFile);
                }
                if (im.rerunCheck != null) {
                    line(sb, "    rerun check: %s", im.rerunCheck);
                }
                if (im.remixScore != null) {
                    line(sb, "    %s", im.remixScore.toText());
                }
                if (im.saturation != null) {
                    line(sb, "    %s", im.saturation.toText().replace("\n", "\n    "));
                }
            }
        }
        if (options != null && !options.isEmpty()) {
            line(sb, "Options: %s", options);
        }
        if (build != null) {
            if (build.imageName != null) {
                line(
                        sb,
                        "Image: %s (entry %s)%s",
                        build.imageName,
                        build.imageEntryId,
                        build.z == null ? "" : ", z " + build.z + " t " + build.t);
            }
            if (build.regions != null && !build.regions.isEmpty()) {
                line(sb, "Annotations read: %d (IDs and geometry in run.json)", build.regions.size());
            }
            if (build.sample != null) {
                line(sb, "Pixel sample: %s", build.sample);
            }
            if (build.detector != null) {
                line(sb, "Detector: %s", build.detector);
            }
            if (build.curves != null && !build.curves.isEmpty()) {
                line(sb, "Curves: %s", String.join(", ", build.curves));
            }
            if (build.components != null && !build.components.isEmpty()) {
                List<String> names = new ArrayList<>();
                for (BuiltComponent c : build.components) {
                    names.add(c.name + (c.pixels == null ? "" : " (" + c.pixels + " pixels)"));
                }
                line(sb, "Made: %s", String.join(", ", names));
            }
            if (build.result != null) {
                line(sb, "Result: %s", build.result);
            }
            if (build.remixScore != null) {
                line(sb, "%s", build.remixScore.toText());
            }
            if (build.saturation != null) {
                line(sb, "%s", build.saturation.toText());
            }
            if (build.linear != null) {
                line(
                        sb,
                        "Linear channels: weights, constant and the comparison per component in run.json (build.linear)");
            }
        }
        if (outputs != null && outputs.referencesFile != null && !KIND_UNMIX.equals(kind)) {
            line(
                    sb,
                    "Saved: %s%s",
                    outputs.referencesFile,
                    outputs.referencesSha256 == null ? "" : " (SHA-256 " + outputs.referencesSha256 + ")");
        }
        if (!network.isEmpty()) {
            sb.append("\nDownloaded from fpbase.org (FPbase, Lambert 2019):\n");
            for (NetworkUse n : network) {
                line(
                        sb,
                        "  %s (spectrum %s), retrieved %s%s",
                        n.name,
                        n.spectrumId,
                        n.retrievedUtc,
                        n.cacheDir == null ? "" : ", cached in " + n.cacheDir);
            }
        }
        if (settings != null && settings.richardsonLucy != null) {
            sb.append("\nAbundances by the Poisson solver (Richardson-Lucy, the method of "
                    + qupath.ext.unmixing.LumicCredits.RL_SHORT_CITATION
                    + "); references read and normalized by LUMIC (Linear Unmixing for Microscopy), Centre for "
                    + "Cellular Imaging, University of Gothenburg.\n");
            return sb.toString();
        }
        sb.append("\nUnmixing by LUMIC (Linear Unmixing for Microscopy), Centre for Cellular Imaging, "
                + "University of Gothenburg.\n");
        return sb.toString();
    }

    private static void line(StringBuilder sb, String fmt, Object... args) {
        sb.append(String.format(Locale.ROOT, fmt, args)).append('\n');
    }
}
