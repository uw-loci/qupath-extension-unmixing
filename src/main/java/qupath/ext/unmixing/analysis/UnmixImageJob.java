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

import java.awt.geom.Area;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.unmixing.LumicCredits;
import qupath.ext.unmixing.check.Identifiability;
import qupath.ext.unmixing.check.ImageFacts;
import qupath.ext.unmixing.check.Preflight;
import qupath.ext.unmixing.check.PreflightReport;
import qupath.ext.unmixing.inputs.ImageExposures;
import qupath.ext.unmixing.inputs.InputCorrection;
import qupath.ext.unmixing.preferences.UnmixingPreferences;
import qupath.ext.unmixing.run.OutputPyramid;
import qupath.ext.unmixing.run.RunLog;
import qupath.ext.unmixing.run.RunRecord;
import qupath.ext.unmixing.run.ScriptTemplates;
import qupath.ext.unmixing.run.UnmixingPaths;
import qupath.ext.unmixing.service.ApposeSupport;
import qupath.ext.unmixing.service.ApposeUnmixingService;
import qupath.ext.unmixing.service.WorkerSizing;
import qupath.ext.unmixing.spectra.ReferenceSet;
import qupath.lib.common.GeneralTools;
import qupath.lib.images.ImageData;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.writers.ome.OMEPyramidWriter;
import qupath.lib.objects.PathObject;
import qupath.lib.plugins.workflow.DefaultScriptableWorkflowStep;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;
import qupath.lib.regions.ImageRegion;
import qupath.lib.roi.interfaces.ROI;

/**
 * Unmixes one or more images under one run ID: one data check over all of them, then for each
 * image one pass that writes the OME-TIFF pyramid while computing it (level 0 tile by tile,
 * channels interleaved so each tile is computed once; lower levels staged in a temporary folder
 * as the level above is written, see {@link StagedPyramidServer}), the project entry and a
 * workflow step; finally the run folder ({@code run.json}, {@code run.txt}, {@code run.log},
 * {@code references.json}, {@code rerun.groovy}, a row in {@code index.tsv}).
 *
 * <p>Refused images and earlier outputs are skipped with their reason; a failing image is
 * recorded and the next one runs. {@link #cancel()} restarts the busy Python processes (LUMIC
 * cannot be interrupted); the remaining tiles are then written as zeros without being computed, so
 * the writer ends without being interrupted, the temporary and partial files are deleted, and the images not yet run are left
 * as {@code canceled}.
 */
public final class UnmixImageJob {

    private static final Logger logger = LoggerFactory.getLogger(UnmixImageJob.class);

    /** Run IDs whose temporary files are in use in this QuPath. */
    private static final Set<String> ACTIVE = ConcurrentHashMap.newKeySet();

    /** Name of the workflow step added to each unmixed image. */
    public static final String WORKFLOW_STEP_NAME = "Spectral unmixing (LUMIC)";

    /** Where the tiles are solved; the production engine is the Python pool. */
    public interface Engine {
        /** Starts processes; @return how many run (at least 1) */
        int start(int wanted) throws IOException;

        /** @return a solver for these references and settings */
        TileUnmixer unmixer(double[][] basis, UnmixingSettings settings);

        /** Region means for the measurements output. */
        UnmixResult measure(ImageData<BufferedImage> imageData, PathObject annotation, ReferenceSet refs, String norm)
                throws IOException;

        /**
         * Region means with the image's offset subtracted and the references rescaled ({@code
         * corr}); an engine that cannot apply them refuses anything but {@link InputCorrection#identity()}.
         */
        default UnmixResult measure(
                ImageData<BufferedImage> imageData,
                PathObject annotation,
                ReferenceSet refs,
                String norm,
                InputCorrection corr)
                throws IOException {
            if (corr != null && !corr.identity()) {
                throw new IOException("This solver cannot subtract an offset or rescale references.");
            }
            return measure(imageData, annotation, refs, norm);
        }

        /**
         * Region means with the run's solver, offset and reference rescaling; default: NNLS with the
         * run's normalization.
         */
        default UnmixResult measure(
                ImageData<BufferedImage> imageData,
                PathObject annotation,
                ReferenceSet refs,
                UnmixingSettings settings,
                InputCorrection corr)
                throws IOException {
            return measure(imageData, annotation, refs, settings.normalization(), corr);
        }

        /** Stops the tasks in flight (restarts their processes). */
        void cancelRunning();

        /** Called once the run ends, whatever its status. */
        void finish();

        /** @return the LUMIC version doing the work */
        String lumicVersion();

        /**
         * The shuffled re-mix score on a pixel sample, with the same solver and normalization as
         * the tiles.
         *
         * @param names component names, in reference order
         * @return the score, or null when this engine cannot compute one
         */
        default RemixScore remixScore(
                double[][] pixels, double[][] basis, List<String> names, UnmixingSettings settings) throws IOException {
            return null;
        }

        /**
         * @return versions of Python and its packages in the processes ("python", "numpy", "scipy",
         *     "scikit-learn"); empty when unknown
         */
        default Map<String, String> pythonVersions() {
            return Map.of();
        }

        /**
         * @return the optional GPU solver's state in the processes ("on: ..." or "requested but
         *     off: ..."), or null when it was not requested
         */
        default String gpuStatus() {
            return null;
        }
    }

    /**
     * One image to unmix.
     *
     * @param entry the project entry
     * @param imageData the open image data, or null to read it from {@code entry} (the workflow
     *     step or measurements are then added to the entry's data as saved at that moment)
     * @param regionAnnotations the region for {@code region = "annotations"} without a class, else null
     */
    public record Target(
            ProjectImageEntry<BufferedImage> entry,
            ImageData<BufferedImage> imageData,
            List<PathObject> regionAnnotations) {

        /** @return the image name users see */
        public String name() {
            return entry.getImageName();
        }
    }

    /**
     * The targets of a project run. An image that is open runs on its open data, which is not saved
     * by the run; the others are read from the project.
     *
     * @param project the project
     * @param entries the images to unmix
     * @param openData the image data open in the viewers; null elements are ignored
     * @return one target per entry, in order
     */
    public static List<Target> projectTargets(
            Project<BufferedImage> project,
            Collection<ProjectImageEntry<BufferedImage>> entries,
            Collection<ImageData<BufferedImage>> openData) {
        Map<ProjectImageEntry<BufferedImage>, ImageData<BufferedImage>> open = new HashMap<>();
        for (ImageData<BufferedImage> d : openData) {
            ProjectImageEntry<BufferedImage> e = d == null ? null : project.getEntry(d);
            if (e != null) {
                open.putIfAbsent(e, d);
            }
        }
        List<Target> targets = new ArrayList<>();
        for (ProjectImageEntry<BufferedImage> e : entries) {
            targets.add(new Target(e, open.get(e), null));
        }
        return targets;
    }

    /** Steps shown to users, in order. */
    public enum Step {
        CHECKING("Checking the images"),
        STARTING("Starting Python"),
        UNMIXING("Reading and unmixing tiles"),
        PYRAMID("Writing the image pyramid"),
        MEASURING("Measuring annotations"),
        ADDING("Adding to the project"),
        RECORDING("Saving the run record"),
        DONE("Done");

        private final String text;

        Step(String text) {
            this.text = text;
        }

        /** @return the step as users read it */
        public String text() {
            return text;
        }
    }

    /**
     * A snapshot for a progress display.
     *
     * @param step current step
     * @param imageIndex 1-based index of the image in progress, 0 before the first
     * @param imageCount images in the run
     * @param imageName the image in progress, or null
     * @param tilesDone tiles computed for this image
     * @param tilesTotal this image's level-0 tiles, 0 before its tiles are listed
     * @param imageElapsedMs time on this image
     * @param elapsedMs time since the run started
     * @param workers Python processes in use
     * @param outputFile the file being written, or null
     * @param done images finished
     * @param failed images that failed
     * @param skipped images skipped (refused or earlier outputs)
     */
    public record Progress(
            Step step,
            int imageIndex,
            int imageCount,
            String imageName,
            long tilesDone,
            long tilesTotal,
            long imageElapsedMs,
            long elapsedMs,
            int workers,
            Path outputFile,
            int done,
            int failed,
            int skipped) {}

    private final Project<BufferedImage> project;
    private final List<Target> targets;
    private final ReferenceSet refs;
    private final UnmixingSettings settings;
    private final Engine engine;
    private final UnmixingPaths paths;
    private final String runId;
    private final String refsName;
    private final long startNanos = System.nanoTime();

    private volatile boolean canceled;
    private volatile Step step = Step.CHECKING;
    /** True while Python processes compute this run's tiles; a cancel restarts them. */
    private volatile boolean restartOnCancel;

    private volatile StagedPyramidServer pyramid;
    private volatile UnmixedImageServer server;
    private volatile int workers;
    private volatile Path outputFile;
    private volatile PreflightReport report;
    private volatile int imageIndex;
    private volatile String imageName;
    private volatile long imageStartNanos;
    private volatile int doneCount;
    private volatile int failedCount;
    private volatile int skippedCount;
    private final List<UnmixedImageServer> servers = new ArrayList<>(); // guarded by itself
    /** Data-check warnings, plus rerun differences; every outcome lists them. */
    private final List<String> warnings = java.util.Collections.synchronizedList(new ArrayList<>());
    /** The record of the run this one replays, or null. */
    private volatile RunRecord replayed;
    /** Output files chosen in this run, so two images never write one file. */
    private final Set<Path> outputFiles = new java.util.HashSet<>();

    /**
     * @param project the project the images belong to
     * @param targets images, in order
     * @param refs the reference set
     * @param settings run settings
     * @param engine where tiles are solved
     */
    public UnmixImageJob(
            Project<BufferedImage> project,
            List<Target> targets,
            ReferenceSet refs,
            UnmixingSettings settings,
            Engine engine) {
        UnmixingPaths.requireProject(project);
        if (targets == null || targets.isEmpty()) {
            throw new IllegalArgumentException("No images to unmix.");
        }
        for (Target t : targets) {
            if (t.entry() == null) {
                throw new IllegalArgumentException(
                        "Add the image to the project first: unmixing records each image by its project entry.");
            }
        }
        this.project = project;
        this.targets = List.copyOf(targets);
        this.refs = refs;
        this.settings = settings;
        this.engine = engine;
        Target first = this.targets.get(0);
        this.paths = UnmixingPaths.forProject(project);
        this.runId = UnmixingPaths.newRunId(LocalDateTime.now(), settings.hash(refs.sha256(), first.name()));
        this.refsName = referenceSetName(refs, paths);
        if (!settings.referencesSha256().isEmpty()
                && !settings.referencesSha256().equals(refs.sha256())) {
            throw new IllegalArgumentException(String.format(
                    Locale.ROOT,
                    "The reference set %s has changed since this script was made: its SHA-256 is now %s..., "
                            + "the script expects %s.... To repeat the original result, use the copy saved with "
                            + "the original run (unmixing/runs/<run ID>/references.json). To use the current values, "
                            + "remove referencesSha256 from the options.",
                    refsName,
                    refs.sha256().substring(0, 12),
                    settings.referencesSha256().substring(0, 12)));
        }
        if ("annotations".equals(settings.region()) && !settings.regionByClass()) {
            if (this.targets.size() > 1) {
                throw new IllegalArgumentException(
                        "For several images, the region must be the annotations of a class (regionClass).");
            }
        }
        if ("annotations".equals(settings.region())
                && !settings.regionByClass()
                && settings.regionIds().isEmpty()) {
            List<PathObject> region = first.regionAnnotations();
            if (region == null || region.isEmpty()) {
                throw new IllegalArgumentException("Select at least one area annotation, or choose Whole image.");
            }
            for (PathObject a : region) {
                if (a.getROI() == null || !a.getROI().isArea()) {
                    throw new IllegalArgumentException("Region annotations must be areas: " + a.getDisplayedName());
                }
            }
        }
    }

    /** @return this run's ID */
    public String runId() {
        return runId;
    }

    /** @return the folders this run writes to */
    public UnmixingPaths paths() {
        return paths;
    }

    /** @return the data check, once the run has checked the images */
    public PreflightReport report() {
        return report;
    }

    /** @return the images, in run order */
    public List<Target> targets() {
        return targets;
    }

    /** @return progress for display */
    public Progress progress() {
        UnmixedImageServer s = server;
        long now = System.nanoTime();
        return new Progress(
                currentStep(),
                imageIndex,
                targets.size(),
                imageName,
                s == null ? 0 : s.tilesComputed(),
                s == null ? 0 : s.tileCount(),
                imageStartNanos == 0 ? 0 : (now - imageStartNanos) / 1_000_000,
                (now - startNanos) / 1_000_000,
                workers,
                outputFile,
                doneCount,
                failedCount,
                skippedCount);
    }

    private Step currentStep() {
        return reportedStep(step, pyramid);
    }

    /**
     * @param step the job's step
     * @param pyramid the pyramid being written, or null
     * @return {@link Step#PYRAMID} once the writer is past level 0 (every tile unmixed), else {@code step}
     */
    static Step reportedStep(Step step, StagedPyramidServer pyramid) {
        return step == Step.UNMIXING && pyramid != null && pyramid.levelReached() > 0 ? Step.PYRAMID : step;
    }

    /** @return the unmixing server of the last image started (for tests and progress), or null */
    public UnmixedImageServer server() {
        return server;
    }

    /** @return every unmixing server of this run, in order */
    public List<UnmixedImageServer> servers() {
        synchronized (servers) {
            return List.copyOf(servers);
        }
    }

    /** @return true once {@link #cancel()} was called */
    public boolean isCanceled() {
        return canceled;
    }

    /**
     * Stops the run. Python processes busy with this run's tiles are restarted, the tiles not yet
     * written are written as zeros without being computed (under a minute for a whole slide), and
     * the run ends with status {@code
     * canceled}. An image already being added to the project is finished first.
     */
    public void cancel() {
        if (canceled) {
            return;
        }
        canceled = true;
        logger.info("Run {}: cancel requested during '{}'", runId, currentStep().text());
        if (restartOnCancel) {
            // LUMIC cannot be interrupted; a restarted process fails its tile at once.
            engine.cancelRunning();
        }
    }

    /**
     * Runs the job on the calling thread.
     *
     * @return what happened to each image; refused, failed and canceled images are recorded
     * @throws IOException if the run could not start (folders, references, Python)
     */
    public BatchOutcome run() throws IOException {
        ACTIVE.add(runId);
        RunRecord record = RunRecord.start(runId, RunRecord.KIND_UNMIX, settings.trigger());
        List<UnmixOutcome> outcomes = new ArrayList<>();
        RunLog log = null;
        try {
            paths.createFolders();
            clearStaleTemp(paths);
            log = RunLog.open(paths, runId, RunRecord.KIND_UNMIX);
            fillRecordHeader(record);
            readReplayed(record, log);
            Files.copy(refs.path(), paths.runReferencesCopy(runId), StandardCopyOption.REPLACE_EXISTING);
            writeRerun();
            record.outputs.rerunScript = paths.relative(paths.rerunScript(runId));

            // Data check over every image at once (W3-W5 compare an image with the others).
            List<RunRecord.ImageResult> results = new ArrayList<>();
            List<ImageFacts> facts = new ArrayList<>();
            Map<String, ImageExposures> exposures = new java.util.LinkedHashMap<>();
            List<Boolean> isOutput = new ArrayList<>();
            long[] tiles = new long[targets.size()];
            for (Target t : targets) {
                RunRecord.ImageResult r = new RunRecord.ImageResult();
                r.sourceName = t.name();
                r.sourceEntryId = t.entry().getID();
                record.images.add(r);
                results.add(r);
                boolean output = UnmixedEntry.isOutput(t.entry());
                isOutput.add(output);
                if (!output) {
                    ImageFacts f = readFacts(t, exposures);
                    fillImage(r, f, t);
                    facts.add(f);
                    long across = (f.width() + UnmixingSettings.TILE_SIZE - 1) / UnmixingSettings.TILE_SIZE;
                    long down = (f.height() + UnmixingSettings.TILE_SIZE - 1) / UnmixingSettings.TILE_SIZE;
                    tiles[results.size() - 1] = across * down * f.planes(settings.planes());
                }
            }
            report = Preflight.check(
                    facts,
                    refs,
                    new Preflight.Options(settings.planes(), paths.freeBytes(), paths, exposures)
                            .withSolver(settings.solver()));
            record.setPreflight(report);
            report.rows().forEach(row -> {
                if (row.severity() == PreflightReport.Severity.WARNING) {
                    warnings.add(row.toText());
                }
            });
            log.event("Data check of %d image(s):%n%s", facts.size(), report.toText());
            if (!warnings.isEmpty()) {
                record.settings.warningsOverride = settings.failOnWarnings()
                        ? "images with warnings are skipped (failOnWarnings true)"
                        : RunRecord.TRIGGER_DIALOG.equals(settings.trigger())
                                ? "run anyway: confirmed in the dialog (\"I have read the warnings\")"
                                : "run anyway: failOnWarnings false (" + settings.trigger() + ")";
            }
            List<Integer> toRun = new ArrayList<>();
            for (int i = 0; i < targets.size(); i++) {
                RunRecord.ImageResult r = results.get(i);
                if (isOutput.get(i)) {
                    skip(r, "an unmixed image; it is not unmixed again");
                } else if (report.isRefused(r.sourceName)) {
                    skip(r, "refused by the data check: " + refusal(report, r.sourceName));
                } else if (settings.failOnWarnings()
                        && !warningCodes(report, r.sourceName).isEmpty()) {
                    skip(
                            r,
                            "skipped because of its data-check warnings (" + warningCodes(report, r.sourceName)
                                    + "; failOnWarnings)");
                } else {
                    toRun.add(i);
                }
            }
            checkCanceled();

            if (!toRun.isEmpty()) {
                step = Step.STARTING;
                // No more processes than one image's tiles (images run one after another), and
                // one for measurements (one region at a time).
                long mostTiles = 1;
                for (int i : toRun) {
                    mostTiles = Math.max(mostTiles, tiles[i]);
                }
                int wanted = "measurements".equals(settings.output())
                        ? 1
                        : (int) Math.max(1, Math.min(record.settings.workers, mostTiles));
                workers = engine.start(wanted);
                record.settings.workers = workers;
                // The service learns the Python versions only once a process has started.
                fillSoftware(record);
                log.event("Python processes: %d (wanted %d), LUMIC %s", workers, wanted, engine.lumicVersion());
                String gpu = engine.gpuStatus();
                record.settings.gpuSolver = gpu;
                if (gpu != null) {
                    log.event("GPU solver: %s", gpu);
                    if (gpu.startsWith("on")
                            && !settings.richardsonLucy()
                            && refs.nComponents() > UnmixingSettings.GPU_MAX_COMPONENTS) {
                        log.event(
                                "GPU solver: %d components is above its limit of %d; LUMIC solves on the CPU",
                                refs.nComponents(), UnmixingSettings.GPU_MAX_COMPONENTS);
                    }
                }
            }

            for (int i = 0; i < targets.size(); i++) {
                RunRecord.ImageResult r = results.get(i);
                if (!toRun.contains(i)) {
                    continue;
                }
                if (canceled) {
                    r.status = RunRecord.STATUS_CANCELED;
                    r.message = "not run: the run was stopped";
                    continue;
                }
                imageIndex = i + 1;
                runOne(targets.get(i), r, record, log);
            }
        } catch (CanceledException e) {
            Thread.interrupted();
        } catch (IOException | RuntimeException e) {
            Thread.interrupted();
            String why = e.getMessage() == null ? e.toString() : e.getMessage();
            logger.error("Run {} failed: {}", runId, why, e);
            for (RunRecord.ImageResult r : record.images) {
                if (r.status == null) {
                    r.status = RunRecord.STATUS_FAILED;
                    r.message = why;
                }
            }
            finish(record, log, RunRecord.STATUS_FAILED, outcomes, warnings, why);
            throw e instanceof IOException io ? io : new IOException(why, e);
        } finally {
            ACTIVE.remove(runId);
            engine.finish();
        }
        for (RunRecord.ImageResult r : record.images) {
            if (r.status == null) {
                r.status = RunRecord.STATUS_CANCELED;
                r.message = "not run: the run was stopped";
            }
        }
        return finish(record, log, runStatus(record), outcomes, warnings, null);
    }

    /** Unmixes one image; a failure is recorded on the image, a cancel ends the run. */
    private void runOne(Target t, RunRecord.ImageResult r, RunRecord record, RunLog log) {
        imageName = t.name();
        imageStartNanos = System.nanoTime();
        server = null;
        outputFile = null;
        Path temp = paths.tempRun(runId);
        ImageData<BufferedImage> data = t.imageData();
        boolean opened = false;
        try {
            if (data == null) {
                data = t.entry().readImageData();
                opened = true;
            }
            List<PathObject> region = regionFor(t, data);
            InputCorrection corr = correctionFor(t, data, r, log);
            if ("measurements".equals(settings.output())) {
                measure(data, region, r, log, corr);
            } else {
                unmixToImage(t, data, region, r, record, temp, log, corr);
            }
            if (opened) {
                saveToEntry(t, data, region, log);
            } else {
                addWorkflowStep(data, region);
            }
            doneCount++;
        } catch (CanceledException e) {
            Thread.interrupted(); // file and record writes below must not see the interrupt
            discardOutput(temp, r);
            r.status = RunRecord.STATUS_CANCELED;
            r.message = "Stopped by you.";
            log.event("%s: stopped by the user", t.name());
            throw e;
        } catch (IOException | RuntimeException e) {
            if (canceled) {
                Thread.interrupted();
                discardOutput(temp, r);
                r.status = RunRecord.STATUS_CANCELED;
                r.message = "Stopped by you.";
                throw new CanceledException();
            }
            Thread.interrupted();
            discardOutput(temp, r);
            String why = e.getMessage() == null ? e.toString() : e.getMessage();
            logger.error("Unmixing {} failed: {}", t.name(), why, e);
            r.status = RunRecord.STATUS_FAILED;
            r.message = why;
            log.event("%s failed: %s", t.name(), why);
            failedCount++;
        } finally {
            r.seconds = (System.nanoTime() - imageStartNanos) / 1e9;
            if (opened) {
                closeQuietly(data.getServer());
            }
        }
    }

    /**
     * Removes what a stopped or failed image left behind: the temporary folder and, unless a
     * project entry already points to it, the output file (then also cleared from the record).
     */
    private void discardOutput(Path temp, RunRecord.ImageResult r) {
        deleteQuietly(temp);
        if (outputFile != null || r.outputEntryId == null) {
            deleteFileQuietly(outputFile);
            r.outputFile = null;
        }
    }

    private void unmixToImage(
            Target t,
            ImageData<BufferedImage> data,
            List<PathObject> region,
            RunRecord.ImageResult result,
            RunRecord record,
            Path temp,
            RunLog log,
            InputCorrection corr)
            throws IOException {
        ImageServer<BufferedImage> source = data.getServer();
        boolean single = "current".equals(settings.planes()) || (source.nZSlices() == 1 && source.nTimepoints() == 1);
        ImageRegion bounds = bounds(source, single, region);
        result.region = regionRecord(region, bounds, single);
        UnmixedImageServer computed = new UnmixedImageServer(
                source,
                RegionMeasurements.displayNames(refs),
                settings.hasResidual(),
                corr.wrap(engine.unmixer(corr.references(), settings)),
                bounds,
                regionShape(region),
                single,
                () -> canceled,
                runId + "#" + imageIndex);
        server = computed;
        synchronized (servers) {
            servers.add(computed);
        }
        Files.createDirectories(temp);
        String outName = settings.outputName(t.name(), refsName, LocalDate.now().toString());
        Path finalFile = paths.uniqueOutputImage(t.name(), refsName, runId, outputFiles);

        // One pass: the writer reads level 0 from the unmixing server, each tile computed once;
        // lower levels are staged while the level above is written. No level-0 temporary file.
        step = Step.UNMIXING;
        outputFile = finalFile;
        Files.createDirectories(finalFile.getParent());
        double[] downsamples =
                OutputPyramid.downsamples(computed.getWidth(), computed.getHeight(), UnmixingSettings.TILE_SIZE);
        log.event(
                "%s: %d tiles of %d x %d, %d pyramid levels, %d writer threads -> %s",
                t.name(),
                computed.tileCount(),
                UnmixingSettings.TILE_SIZE,
                UnmixingSettings.TILE_SIZE,
                downsamples.length,
                writerThreads(workers),
                finalFile);
        long t0 = System.nanoTime();
        restartOnCancel = true;
        try (StagedPyramidServer staged = new StagedPyramidServer(
                computed,
                UnmixingSettings.TILE_SIZE,
                downsamples,
                temp.resolve("staging_" + imageIndex),
                () -> canceled)) {
            pyramid = staged;
            checkCanceled();
            new OMEPyramidWriter.Builder(staged)
                    .downsamples(downsamples)
                    .tileSize(UnmixingSettings.TILE_SIZE)
                    .channelsInterleaved()
                    .parallelize(writerThreads(workers))
                    .allZSlices()
                    .allTimePoints()
                    .losslessCompression()
                    .build()
                    .writeSeries(finalFile.toString());
            checkCanceled();
            log.event("%s: %s", t.name(), staged.describe());
            if (staged.failures() > 0) {
                throw new IOException(staged.failures() + " tile reads failed while writing " + finalFile.getFileName()
                        + ": " + staged.firstFailure());
            }
        } catch (CanceledException e) {
            throw e;
        } catch (Exception e) {
            checkCanceled();
            throw e instanceof IOException io ? io : new IOException(e);
        } finally {
            restartOnCancel = false;
            pyramid = null;
        }
        checkCanceled();
        TileUnmixer.TileStats stats = computed.stats();
        log.event(
                "%s: written in %.1f s: %d tiles computed of %d, %d outside the region, %d failed",
                t.name(),
                ApposeSupport.elapsedMs(t0) / 1000.0,
                computed.tilesComputed(),
                computed.tileCount(),
                computed.tilesSkipped(),
                computed.tilesFailed());
        if (computed.tilesFailed() > 0) {
            throw new IOException(computed.tilesFailed() + " of " + computed.tileCount() + " tiles failed: "
                    + computed.firstFailure());
        }
        recordSaturation(t.name(), computed.saturationReport(), result, log);
        scoreRemix(t.name(), source, bounds, regionShape(region), result, log, corr);
        deleteQuietly(temp);

        RunFingerprint fp = fingerprint(source, computed, result.region, gpuProduced(stats), corr);
        result.inputSha256 = computed.inputHash();
        result.fingerprint = fp.sha256();
        result.fingerprintParts = fp.orderedParts();
        checkReplay(t, result, log);
        result.outputFile = paths.relative(finalFile);
        result.tiles = computed.tilesComputed();
        result.solvedPixels = stats.solvedPixels();
        result.zeroPixels = stats.zeroPixels();
        result.nanPixels = stats.nanPixels();
        result.bvlsFallbackPixels = stats.bvlsFallback();
        result.solverPath = stats.solverSummary();
        result.gpu = gpuRecord(stats.gpu());
        if (stats.gpu().used()) {
            log.event("%s: solver %s", t.name(), result.solverPath);
        }
        result.richardsonLucy = rlRecord(stats.rl(), settings);
        if (result.richardsonLucy != null) {
            log.event("%s: %s", t.name(), result.richardsonLucy.summary);
        }
        result.pixelSha256 = computed.pixelHash();
        double rel = stats.relativeResidual();
        result.relativeResidual = Double.isFinite(rel) ? rel : null;

        {
            step = Step.ADDING;
            UnmixedEntry.Added added = UnmixedEntry.addOrRefresh(
                    project,
                    t.entry(),
                    settings.copyAnnotations()
                            ? UnmixedEntry.annotationsFor(data.getHierarchy().getAnnotationObjects(), bounds, single)
                            : List.of(),
                    finalFile,
                    outName,
                    entryMetadata(t, record, bounds, fp, gpuProduced(stats)),
                    "update".equals(settings.existing()));
            // The project entry now points to the file; a later failure must not delete it.
            outputFile = null;
            result.outputEntryId = added.entry().getID();
            result.outputEntryName = added.entry().getImageName();
            result.entryDecision = added.decision();
            if (added.earlier() != null) {
                result.earlierEntryId = added.earlier().getID();
                result.earlierFingerprint = added.earlier().getMetadata().get(UnmixedEntry.KEY_FINGERPRINT);
            }
            if (added.supersededFile() != null) {
                result.supersededFile = paths.relative(added.supersededFile());
            }
            log.event(
                    "%s: project entry '%s': %s (%d annotations copied); fingerprint %s",
                    t.name(), added.entry().getImageName(), added.decision(), added.annotationsCopied(), fp.sha256());
        }
        result.status = RunRecord.STATUS_COMPLETE;
        result.message = String.format(
                        Locale.ROOT,
                        "%d tiles, relative residual %s",
                        computed.tilesComputed(),
                        result.relativeResidual == null ? "n/a" : String.format(Locale.ROOT, "%.4g", rel))
                + lowRemix(result);
    }

    /**
     * Computes the shuffled re-mix score on a pixel sample of the region into {@code result}. A
     * failure is recorded and logged; it does not fail the image.
     */
    private void scoreRemix(
            String name,
            ImageServer<BufferedImage> source,
            ImageRegion bounds,
            java.awt.Shape shape,
            RunRecord.ImageResult result,
            RunLog log,
            InputCorrection corr) {
        checkCanceled();
        try {
            RemixScore.Sample sample = RemixScore.samplePixels(source, bounds, shape);
            RemixScore score = engine.remixScore(
                    corr.subtractOffset(sample.pixels()),
                    corr.references(),
                    RegionMeasurements.displayNames(refs),
                    settings);
            if (score == null) {
                result.remixScore = RemixScore.notComputed("this solver does not compute it");
                return;
            }
            score = score.withSample(sample.description());
            result.remixScore = score.toRecord();
            log.event("%s: %s", name, score.text());
            log.event("%s: how the re-mix score was made: %s Sample: %s.", name, score.method(), sample.description());
            logger.info("{}: {}", name, score.text());
        } catch (IOException | RuntimeException e) {
            if (canceled) {
                throw new CanceledException();
            }
            String why = e.getMessage() == null ? e.toString() : e.getMessage();
            result.remixScore = RemixScore.notComputed(why);
            log.event("%s: re-mix score not computed: %s", name, why);
            logger.warn("{}: re-mix score not computed: {}", name, why);
        }
    }

    /** @return "; re-mix score below 0.90: A, B" or "" */
    private static String lowRemix(RunRecord.ImageResult result) {
        if (result.remixScore == null || result.remixScore.below == null || result.remixScore.below.isEmpty()) {
            return "";
        }
        return String.format(
                Locale.ROOT,
                "; re-mix score below %.2f: %s",
                RemixScore.LOW,
                String.join(", ", result.remixScore.below));
    }

    private void measure(
            ImageData<BufferedImage> data,
            List<PathObject> region,
            RunRecord.ImageResult result,
            RunLog log,
            InputCorrection corr)
            throws IOException {
        step = Step.MEASURING;
        ImageServer<BufferedImage> source = data.getServer();
        result.region = regionRecord(region, bounds(source, true, region), true);
        int done = 0;
        SaturationCount saturation = SaturationCount.forServer(source);
        for (PathObject a : region) {
            checkCanceled();
            countSaturation(saturation, source, a);
            UnmixResult r = engine.measure(data, a, refs, settings, corr);
            // The measurements' names say nothing about the run; the annotation's metadata does.
            a.getMetadata().put(UnmixedEntry.KEY_RUN, runId);
            a.getMetadata().put(UnmixedEntry.KEY_REFERENCE_SET, refsName);
            a.getMetadata().put(UnmixedEntry.KEY_REFERENCES_SHA, refs.sha256());
            a.getMetadata().put(UnmixedEntry.KEY_NORMALIZATION, settings.normalization());
            log.event("Measured annotation %s: %s", a.getID(), r.measurements());
            result.solvedPixels += r.pixels() - r.unresolvedPixels();
            result.nanPixels += r.unresolvedPixels();
            done++;
        }
        List<String> channelNames = new ArrayList<>();
        source.getMetadata().getChannels().forEach(c -> channelNames.add(c.getName()));
        recordSaturation(imageName, saturation.report(channelNames, source.getPixelCalibration(), 1), result, log);
        scoreRemix(imageName, source, bounds(source, true, region), regionShape(region), result, log, corr);
        result.status = RunRecord.STATUS_COMPLETE;
        result.message = "Mean abundances written to " + done + " annotation(s)" + lowRemix(result);
    }

    /**
     * Counts the saturated pixels of one region annotation, read tile by tile at full resolution
     * (the solver's own read of the same region then comes from QuPath's tile cache). Overlapping
     * annotations are each counted, as each is unmixed.
     */
    private static void countSaturation(SaturationCount count, ImageServer<BufferedImage> source, PathObject a)
            throws IOException {
        if (!count.measurable() || a.getROI() == null || !a.getROI().isArea()) {
            return;
        }
        var roi = a.getROI();
        RegionPlan plan = RegionPlan.of(roi, source.getWidth(), source.getHeight(), source.nChannels());
        if (plan.problem() != null) {
            return;
        }
        count.countRegion(
                a.getID().toString(),
                source,
                plan.x(),
                plan.y(),
                plan.width(),
                plan.height(),
                roi.getZ(),
                roi.getT(),
                roi);
    }

    /**
     * Writes an image's saturated-pixel counts to its record and log; a WARNING (log, run warnings,
     * summary) when any channel has saturated pixels.
     */
    private void recordSaturation(
            String name, SaturationCount.Report report, RunRecord.ImageResult result, RunLog log) {
        result.saturation = report.toRecord(name);
        String text = report.text(name);
        log.event("%s", text);
        log.event(
                "%s: saturation counted over every processed pixel in %.2f s (summed over threads)",
                name, report.seconds());
        if (result.saturation.warning != null) {
            warnings.add(result.saturation.warning);
            logger.warn("{}", text);
        } else {
            logger.info("{}", text);
        }
    }

    /** The region's annotations for this image, or null for the whole image. */
    private List<PathObject> regionFor(Target t, ImageData<BufferedImage> data) {
        if (!"annotations".equals(settings.region())) {
            return null;
        }
        if (!settings.regionIds().isEmpty()) {
            List<PathObject> out = new ArrayList<>();
            for (PathObject a : data.getHierarchy().getAnnotationObjects()) {
                if (settings.regionIds().contains(a.getID().toString())) {
                    out.add(a);
                }
            }
            if (out.size() != settings.regionIds().size()) {
                throw new IllegalArgumentException(String.format(
                        Locale.ROOT,
                        "Only %d of the %d region annotations are on %s (IDs %s); they may have been deleted. "
                                + "Choose the region again in Unmix Images.",
                        out.size(),
                        settings.regionIds().size(),
                        t.name(),
                        String.join(", ", settings.regionIds())));
            }
            for (PathObject a : out) {
                if (a.getROI() == null || !a.getROI().isArea()) {
                    throw new IllegalArgumentException("Region annotations must be areas: " + a.getDisplayedName());
                }
            }
            return out;
        }
        if (!settings.regionByClass()) {
            return t.regionAnnotations();
        }
        List<PathObject> out = new ArrayList<>();
        for (PathObject a : data.getHierarchy().getAnnotationObjects()) {
            if (a.getROI() != null
                    && a.getROI().isArea()
                    && a.getPathClass() != null
                    && settings.regionClass().equals(a.getPathClass().toString())) {
                out.add(a);
            }
        }
        if (out.isEmpty()) {
            throw new IllegalArgumentException(
                    String.format("No annotations of class %s on %s.", settings.regionClass(), t.name()));
        }
        return out;
    }

    /**
     * Saves this run's results to an image that was read from the project: the entry's data is read
     * again as it is saved now, the workflow step (and, for the measurements output, the measured
     * values) is added to that copy, and the copy is saved and closed.
     *
     * @param t the image
     * @param worked the data read when the image's run started
     * @param region the region annotations of {@code worked}, or null for the whole image
     */
    private void saveToEntry(Target t, ImageData<BufferedImage> worked, List<PathObject> region, RunLog log)
            throws IOException {
        ImageData<BufferedImage> current = t.entry().readImageData();
        try {
            if ("measurements".equals(settings.output()) && region != null) {
                List<String> missing =
                        copyMeasured(region, current.getHierarchy().getAnnotationObjects());
                if (!missing.isEmpty()) {
                    String warning = String.format(
                            Locale.ROOT,
                            "%s: %d measured annotation(s) are no longer in the saved image, so their "
                                    + "measurements were not saved (IDs %s). The image was changed during the run.",
                            t.name(),
                            missing.size(),
                            String.join(", ", missing));
                    warnings.add(warning);
                    logger.warn("{}", warning);
                    log.event("%s", warning);
                }
            }
            addWorkflowStep(current, region);
            t.entry().saveImageData(current);
        } finally {
            closeQuietly(current.getServer());
        }
    }

    /**
     * Copies the unmixing measurements and run metadata of measured annotations to the annotations
     * with the same IDs.
     *
     * @param measured annotations the run measured
     * @param targets annotations to copy to
     * @return the IDs of measured annotations with no target
     */
    static List<String> copyMeasured(Collection<PathObject> measured, Collection<PathObject> targets) {
        Map<UUID, PathObject> byId = new HashMap<>();
        for (PathObject p : targets) {
            byId.put(p.getID(), p);
        }
        List<String> missing = new ArrayList<>();
        for (PathObject from : measured) {
            PathObject to = byId.get(from.getID());
            if (to == null) {
                missing.add(from.getID().toString());
                continue;
            }
            try (var ml = to.getMeasurementList()) {
                from.getMeasurements().forEach((name, value) -> {
                    if (name.startsWith(UnmixResult.PREFIX)) {
                        ml.put(name, value.doubleValue());
                    }
                });
            }
            for (String key : List.of(
                    UnmixedEntry.KEY_RUN,
                    UnmixedEntry.KEY_REFERENCE_SET,
                    UnmixedEntry.KEY_REFERENCES_SHA,
                    UnmixedEntry.KEY_NORMALIZATION)) {
                String value = from.getMetadata().get(key);
                if (value != null) {
                    to.getMetadata().put(key, value);
                }
            }
        }
        return missing;
    }

    /**
     * Adds a runnable step to the image's history, so the workflow (and a script made from it)
     * repeats the unmixing with the same settings and the run's copy of the references.
     */
    private void addWorkflowStep(ImageData<BufferedImage> data, List<PathObject> region) {
        UnmixingSettings replay = settings.withTrigger(RunRecord.TRIGGER_SCRIPT)
                .with("rerunOf", runId)
                .with("referencesSha256", refs.sha256());
        if ("annotations".equals(settings.region()) && !settings.regionByClass() && region != null) {
            // Found again by ID at replay time, not taken from whatever is selected then.
            replay = replay.with(
                    "regionIds", region.stream().map(a -> a.getID().toString()).toList());
        }
        Map<String, Object> o = replay.toOptions();
        String cmd = "qupath.ext.unmixing.scripting.UnmixingScripts.unmixImage(getCurrentImageData(), "
                + ScriptTemplates.groovyString(paths.relative(paths.runReferencesCopy(runId))) + ", "
                + ScriptTemplates.groovyMap(o) + ")";
        Map<String, Object> shown = new LinkedHashMap<>();
        shown.put("references", refsName);
        shown.put("run", runId);
        shown.putAll(o);
        data.getHistoryWorkflow().addStep(new DefaultScriptableWorkflowStep(WORKFLOW_STEP_NAME, shown, cmd));
    }

    private BatchOutcome finish(
            RunRecord record,
            RunLog log,
            String status,
            List<UnmixOutcome> outcomes,
            List<String> warnings,
            String message) {
        step = Step.RECORDING;
        double seconds = (System.nanoTime() - startNanos) / 1e9;
        record.finish(status);
        try {
            record.write(paths);
        } catch (IOException e) {
            logger.error("Could not write the run record for {}: {}", runId, e.getMessage());
        }
        outcomes.clear();
        for (RunRecord.ImageResult r : record.images) {
            outcomes.add(new UnmixOutcome(
                    r.status,
                    runId,
                    r.sourceName,
                    r.outputEntryName,
                    r.outputEntryId,
                    r.outputFile == null
                            ? null
                            : paths.baseDir().resolve(r.outputFile).toString(),
                    r.outputFile == null ? List.of() : outputChannelNames(),
                    paths.runDir(runId).toString(),
                    r.message,
                    List.copyOf(warnings),
                    r.tiles,
                    r.seconds));
        }
        String text = message != null ? message : summary(record);
        if (log != null) {
            log.event("%s", text);
            log.close(status, record.images.size(), refsName);
        }
        step = Step.DONE;
        logger.info("Unmixing run {} {}: {}", runId, status, text);
        return new BatchOutcome(status, runId, paths.runDir(runId).toString(), List.copyOf(outcomes), text);
    }

    /** @return the channel names an image output of this run has: the components, then Residual */
    private List<String> outputChannelNames() {
        List<String> out = new ArrayList<>(RegionMeasurements.displayNames(refs));
        if (settings.hasResidual()) {
            out.add("Residual");
        }
        return List.copyOf(out);
    }

    private static String summary(RunRecord record) {
        int ok = 0;
        int failed = 0;
        int skipped = 0;
        for (RunRecord.ImageResult r : record.images) {
            switch (r.status) {
                case RunRecord.STATUS_COMPLETE -> ok++;
                case RunRecord.STATUS_FAILED -> failed++;
                case RunRecord.STATUS_SKIPPED -> skipped++;
                default -> {}
            }
        }
        if (RunRecord.STATUS_SKIPPED.equals(record.status)) {
            return String.format(
                    Locale.ROOT,
                    "Nothing unmixed: all %d image(s) were skipped; see the reasons.",
                    record.images.size());
        }
        if (RunRecord.STATUS_CANCELED.equals(record.status)) {
            return String.format(Locale.ROOT, "Stopped by you after %d of %d images.", ok, record.images.size())
                    + saturationWarnings(record);
        }
        return String.format(
                        Locale.ROOT,
                        "Unmixed %d of %d images (%d failed, %d skipped).",
                        ok,
                        record.images.size(),
                        failed,
                        skipped)
                + saturationWarnings(record);
    }

    /** @return each image's saturation warning on its own line, or "" */
    static String saturationWarnings(RunRecord record) {
        StringBuilder sb = new StringBuilder();
        for (RunRecord.ImageResult r : record.images) {
            if (r.saturation != null && r.saturation.warning != null) {
                sb.append('\n').append(r.saturation.warning);
            }
        }
        return sb.toString();
    }

    /**
     * complete: every image unmixed; partial: some; failed: none, and at least one failed;
     * skipped: none ran (refused, outputs, warnings with failOnWarnings); canceled: stopped.
     */
    private String runStatus(RunRecord record) {
        if (canceled) {
            return RunRecord.STATUS_CANCELED;
        }
        long ok = record.images.stream()
                .filter(r -> RunRecord.STATUS_COMPLETE.equals(r.status))
                .count();
        if (ok == record.images.size()) {
            return RunRecord.STATUS_COMPLETE;
        }
        if (ok > 0) {
            return RunRecord.STATUS_PARTIAL;
        }
        boolean anyFailed = record.images.stream().anyMatch(r -> RunRecord.STATUS_FAILED.equals(r.status));
        return anyFailed ? RunRecord.STATUS_FAILED : RunRecord.STATUS_SKIPPED;
    }

    private void skip(RunRecord.ImageResult r, String why) {
        r.status = RunRecord.STATUS_SKIPPED;
        r.message = why;
        skippedCount++;
    }

    /** Software versions; called again once the Python processes have started. */
    private void fillSoftware(RunRecord record) {
        String ext = GeneralTools.getPackageVersion(UnmixImageJob.class);
        record.software.extension = ext == null ? "dev" : ext;
        record.software.lumic = engine.lumicVersion();
        record.software.qupath = GeneralTools.getVersion();
        Map<String, String> py = engine.pythonVersions();
        record.software.python = py.get("python");
        record.software.numpy = py.get("numpy");
        record.software.scipy = py.get("scipy");
        record.software.scikitLearn = py.get("scikit-learn");
    }

    private void fillRecordHeader(RunRecord record) {
        fillSoftware(record);
        record.project = new RunRecord.ProjectInfo();
        record.project.name = project.getName();
        record.project.path = paths.baseDir().toString();
        record.setReferences(refs, paths);
        record.references.name = refsName;
        record.setComponentChecks(Identifiability.coneTest(refs));
        RunRecord.Settings s = new RunRecord.Settings();
        s.normalization = settings.normalization();
        s.residual = settings.residual();
        s.nanPolicy = settings.nanPolicy();
        s.planes = settings.planes();
        if ("current".equals(settings.planes())) {
            s.z = settings.z();
            s.t = settings.t();
        }
        s.region = settings.region();
        s.regionClass =
                settings.regionClass() == null || settings.regionClass().isEmpty() ? null : settings.regionClass();
        s.output = settings.output();
        s.tileSize = UnmixingSettings.TILE_SIZE;
        s.workers = settings.workers() > 0
                ? settings.workers()
                : WorkerSizing.resolve(
                                UnmixingPreferences.getWorkers(),
                                refs.nChannels(),
                                refs.nComponents(),
                                UnmixingPreferences.getGpuSolver()
                                        && (settings.richardsonLucy()
                                                || refs.nComponents() <= UnmixingSettings.GPU_MAX_COMPONENTS)
                                        && ApposeUnmixingService.isGpuEnvironmentCurrent())
                        .count();
        s.compression = "measurements".equals(settings.output()) ? null : "lossless";
        s.solver =
                settings.richardsonLucy() ? UnmixingSettings.SOLVER_RL : UnmixingSettings.solverFor(refs.nComponents());
        s.richardsonLucy = rlSettingsRecord(settings);
        s.existing = settings.existing();
        s.name = settings.name();
        s.copyAnnotations = settings.copyAnnotations();
        s.failOnWarnings = settings.failOnWarnings();
        s.exposures = settings.exposures();
        s.offset = settings.offsetValues();
        s.offsetClass = settings.offsetClass().isEmpty() ? null : settings.offsetClass();
        s.referencesSha256Required = settings.referencesSha256().isEmpty() ? null : settings.referencesSha256();
        record.settings = s;
    }

    /** Facts for the data check; an image that cannot be opened becomes an E5 row. */
    private ImageFacts readFacts(Target t, Map<String, ImageExposures> exposures) {
        String id = t.entry().getID();
        if (t.imageData() != null) {
            exposures.put(t.name(), readExposures(t, t.imageData().getServer()));
            return ImageFacts.read(t.name(), id, t.imageData().getServer(), true);
        }
        try (ImageServer<BufferedImage> s = t.entry().getServerBuilder().build()) {
            exposures.put(t.name(), readExposures(t, s));
            return ImageFacts.read(t.name(), id, s, true);
        } catch (Exception e) {
            return ImageFacts.unreadable(t.name(), id, e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    /** @return the image's exposures for the data check; a malformed option reads as unknown here and fails the image later */
    private ImageExposures readExposures(Target t, ImageServer<BufferedImage> server) {
        try {
            return ImageExposures.resolve(server, t.entry().getMetadata(), settings.exposures());
        } catch (RuntimeException e) {
            return ImageExposures.unknown(e.getMessage());
        }
    }

    /**
     * The offset and exposure rescaling for one image, recorded on its result and logged.
     *
     * @throws IllegalArgumentException for an exposures or offset option that does not fit the image,
     *     or no background annotation of the offset class
     */
    private InputCorrection correctionFor(Target t, ImageData<BufferedImage> data, RunRecord.ImageResult r, RunLog log)
            throws IOException {
        InputCorrection corr = InputCorrection.forImage(
                data,
                t.entry().getMetadata(),
                t.name(),
                refs,
                settings.exposures(),
                settings.offsetValues(),
                settings.offsetClass());
        r.inputs = corr.toRecord();
        for (String line : corr.logLines()) {
            log.event("%s: %s", t.name(), line);
        }
        return corr;
    }

    private static void fillImage(RunRecord.ImageResult r, ImageFacts f, Target t) {
        r.width = f.width();
        r.height = f.height();
        r.channels = f.nChannels();
        r.z = f.sizeZ();
        r.t = f.sizeT();
        r.pixelSizeUm = f.pixelSizeUm();
        r.saturationSample = f.saturationSample();
        if (t.imageData() != null) {
            var uris = t.imageData().getServer().getURIs();
            r.sourceUri = uris.isEmpty()
                    ? t.imageData().getServer().getPath()
                    : uris.iterator().next().toString();
        } else {
            try {
                var uris = t.entry().getURIs();
                r.sourceUri = uris.isEmpty() ? null : uris.iterator().next().toString();
            } catch (IOException e) {
                r.sourceUri = null;
            }
        }
    }

    private Map<String, String> entryMetadata(
            Target t, RunRecord record, ImageRegion b, RunFingerprint fp, boolean gpu) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(UnmixedEntry.KEY_KIND, UnmixedEntry.VALUE_KIND);
        m.put(UnmixedEntry.KEY_SOURCE_IMAGE, t.name());
        m.put(UnmixedEntry.KEY_SOURCE_ID, t.entry().getID());
        m.put(UnmixedEntry.KEY_REFERENCE_SET, refsName);
        // The run's copy: the named set can be replaced or deleted later, the copy cannot.
        m.put(UnmixedEntry.KEY_REFERENCES, paths.relative(paths.runReferencesCopy(runId)));
        m.put(UnmixedEntry.KEY_REFERENCES_SHA, refs.sha256());
        m.put(UnmixedEntry.KEY_RUN, runId);
        m.put(UnmixedEntry.KEY_LUMIC, record.software.lumic);
        m.put(UnmixedEntry.KEY_NORMALIZATION, settings.normalization());
        m.put(UnmixedEntry.KEY_RESIDUAL, settings.residual());
        m.put(
                UnmixedEntry.KEY_REGION,
                "annotations".equals(settings.region())
                        ? String.format(Locale.ROOT, "annotations, offset x=%d y=%d", b.getX(), b.getY())
                        : "whole image");
        m.put(
                UnmixedEntry.KEY_UNMIXED_WITH,
                settings.richardsonLucy()
                        ? "Richardson-Lucy (the extension's own implementation of " + LumicCredits.RL_SHORT_CITATION
                                + "; "
                                + settings.rlStopText() + (gpu ? "; on the GPU, checked against the CPU" : "")
                                + "), references normalized by LUMIC " + record.software.lumic + ", doi:"
                                + LumicCredits.DOI_URL.replace("https://doi.org/", "")
                        : "LUMIC " + record.software.lumic + ", doi:"
                                + LumicCredits.DOI_URL.replace("https://doi.org/", "")
                                + (gpu ? "; abundances by the extension's own GPU solver, checked against LUMIC" : ""));
        m.put(UnmixedEntry.KEY_FINGERPRINT, fp.sha256());
        m.put(UnmixedEntry.KEY_FINGERPRINT_PARTS, fp.partsText());
        List<String> flagged = new ArrayList<>();
        if (record.components != null) {
            for (RunRecord.ComponentCheck c : record.components) {
                if (c.verdict.startsWith("matches")) {
                    flagged.add(c.name + " (= " + c.nearestMix + "; the pixel values alone cannot tell them apart)");
                }
            }
        }
        if (!flagged.isEmpty()) {
            m.put(UnmixedEntry.KEY_NOT_SEPARABLE, String.join("; ", flagged));
        }
        return m;
    }

    private RunFingerprint fingerprint(
            ImageServer<BufferedImage> source,
            UnmixedImageServer computed,
            RunRecord.Region region,
            boolean gpu,
            InputCorrection corr) {
        var cal = source.getPixelCalibration();
        String shape = String.format(
                Locale.ROOT,
                "%d x %d px, %s",
                source.getWidth(),
                source.getHeight(),
                cal.hasPixelSizeMicrons()
                        ? String.format(
                                Locale.ROOT, "%s x %s um", cal.getPixelWidthMicrons(), cal.getPixelHeightMicrons())
                        : "no pixel size");
        return RunFingerprint.of(
                computed.inputHash(),
                shape,
                region.sha256,
                refs.sha256(),
                RunFingerprint.settingsText(settings, refs.nComponents(), gpu) + corr.fingerprintText(),
                engine.lumicVersion(),
                extensionVersion());
    }

    /** @return true when the GPU produced any tile, with either solver */
    private static boolean gpuProduced(TileUnmixer.TileStats stats) {
        return stats.gpu().gpuTiles() > 0 || stats.rl().gpuTiles() > 0;
    }

    /** @return the run record's Richardson-Lucy settings, or null for NNLS */
    static RunRecord.RichardsonLucy rlSettingsRecord(UnmixingSettings settings) {
        if (!settings.richardsonLucy()) {
            return null;
        }
        RunRecord.RichardsonLucy r = new RunRecord.RichardsonLucy();
        r.method = "Poisson maximum likelihood by the Richardson-Lucy multiplicative update, per pixel, from all "
                + "ones; the extension's own implementation of " + LumicCredits.RL_SHORT_CITATION;
        r.maxIterations = settings.rlIterations();
        r.tolerance = settings.rlTolerance();
        r.stopRule = settings.rlStopText();
        return r;
    }

    /** @return the run record's Richardson-Lucy counts for one image, or null when it did not run */
    static RunRecord.RichardsonLucyResult rlRecord(TileUnmixer.RlCounts c, UnmixingSettings settings) {
        if (!c.used() && c.cpuTiles() == 0) {
            return null;
        }
        RunRecord.RichardsonLucyResult r = new RunRecord.RichardsonLucyResult();
        r.pixels = c.pixels();
        r.iterationsMean = c.iterationsMean();
        r.iterationsMax = c.iterationsMax();
        r.pixelsAtLimit = c.atCap();
        r.inputValuesClipped = c.clippedValues();
        r.referenceValuesClipped = c.clippedReferenceValues();
        if (c.gpuTiles() > 0 || c.cpuTiles() > 0) {
            r.gpuTiles = c.gpuTiles();
            r.cpuTiles = c.cpuTiles();
            r.checkedPixels = c.checkedPixels();
            r.maxRelativeDifference = Double.isFinite(c.maxRelDiff()) ? c.maxRelDiff() : null;
            r.notes = c.notes();
        }
        r.summary = c.describe(settings.rlIterations(), settings.rlStopText());
        return r;
    }

    /** @return the run record's entry for the GPU solver, or null when it was off */
    static RunRecord.GpuSolver gpuRecord(TileUnmixer.GpuCheck g) {
        if (!g.used()) {
            return null;
        }
        RunRecord.GpuSolver r = new RunRecord.GpuSolver();
        r.gpuTiles = g.gpuTiles();
        r.lumicTiles = g.lumicTiles();
        r.checkedPixels = g.checkedPixels();
        r.maxRelativeDifference = Double.isFinite(g.maxRelDiff()) ? g.maxRelDiff() : null;
        r.tolerance = UnmixingSettings.GPU_TOLERANCE;
        r.notes = g.notes();
        return r;
    }

    private static String extensionVersion() {
        String ext = GeneralTools.getPackageVersion(UnmixImageJob.class);
        return ext == null ? "dev" : ext;
    }

    /** The region as recorded: bounds, planes and each annotation's geometry. */
    private RunRecord.Region regionRecord(List<PathObject> region, ImageRegion b, boolean single) {
        RunRecord.Region r = new RunRecord.Region();
        if (region == null) {
            r.kind = "whole image";
        } else if (settings.regionByClass()) {
            r.kind = "annotations of class " + settings.regionClass();
        } else if (!settings.regionIds().isEmpty()) {
            r.kind = "annotations by ID";
        } else {
            r.kind = "selected annotations";
        }
        r.x = b.getX();
        r.y = b.getY();
        r.width = b.getWidth();
        r.height = b.getHeight();
        r.z = single ? b.getZ() : null;
        r.t = single ? b.getT() : null;
        r.shapes = new ArrayList<>();
        StringBuilder text = new StringBuilder(
                String.format(Locale.ROOT, "%d %d %d %d z=%s t=%s%n", r.x, r.y, r.width, r.height, r.z, r.t));
        if (region != null) {
            List<PathObject> sorted = new ArrayList<>(region);
            sorted.sort(java.util.Comparator.comparing(a -> a.getID().toString()));
            for (PathObject a : sorted) {
                RunRecord.Shape s = new RunRecord.Shape();
                s.id = a.getID().toString();
                s.z = a.getROI().getZ();
                s.t = a.getROI().getT();
                s.wkt = a.getROI().getGeometry().toText();
                r.shapes.add(s);
                text.append(s.id)
                        .append(' ')
                        .append(s.z)
                        .append(' ')
                        .append(s.t)
                        .append(' ')
                        .append(s.wkt)
                        .append('\n');
            }
        }
        r.sha256 = RunFingerprint.sha256(text.toString());
        return r;
    }

    /** Reads the record of the run this one replays (option rerunOf). */
    private void readReplayed(RunRecord record, RunLog log) {
        if (settings.rerunOf().isEmpty()) {
            return;
        }
        record.rerunOf = settings.rerunOf();
        try {
            replayed = RunRecord.read(paths.runJson(settings.rerunOf()));
            log.event("Replays run %s", settings.rerunOf());
        } catch (IOException | RuntimeException e) {
            String w = "The record of run " + settings.rerunOf() + " cannot be read (" + e.getMessage()
                    + "), so this rerun cannot be compared with it.";
            warnings.add(w);
            log.event("%s", w);
        }
    }

    /** For a rerun: compares this image's fingerprint with the replayed run's, and warns when it differs. */
    private void checkReplay(Target t, RunRecord.ImageResult result, RunLog log) {
        if (replayed == null) {
            return;
        }
        RunRecord.ImageResult original = null;
        for (RunRecord.ImageResult o : replayed.images) {
            if (t.entry().getID().equals(o.sourceEntryId)) {
                original = o;
            }
        }
        for (RunRecord.ImageResult o : replayed.images) {
            if (original == null && t.name().equals(o.sourceName)) {
                original = o;
            }
        }
        String id = replayed.runId;
        if (original == null) {
            result.rerunCheck = "DIFFERENT: run " + id + " did not unmix this image";
        } else if (original.fingerprint == null) {
            result.rerunCheck = "NOT COMPARED: run " + id + " recorded no fingerprint (made before fingerprints)";
        } else if (original.fingerprint.equals(result.fingerprint)) {
            result.rerunCheck = "SAME fingerprint as run " + id;
            log.event("%s: rerun check: same fingerprint as run %s", t.name(), id);
            return;
        } else {
            RunFingerprint now = RunFingerprint.of(result.fingerprintParts);
            result.rerunCheck = "DIFFERENT from run " + id + ": "
                    + String.join("; ", now.differencesFrom(original.fingerprintParts));
        }
        String w = t.name() + ": this rerun does not reproduce run " + id + ". " + result.rerunCheck;
        warnings.add(w);
        log.event("%s", w);
        logger.warn("{}", w);
    }

    private ImageRegion bounds(ImageServer<BufferedImage> source, boolean single, List<PathObject> region) {
        int z = single ? Math.min(settings.z(), source.nZSlices() - 1) : 0;
        int t = single ? Math.min(settings.t(), source.nTimepoints() - 1) : 0;
        if (region == null) {
            return ImageRegion.createInstance(0, 0, source.getWidth(), source.getHeight(), z, t);
        }
        double x0 = Double.POSITIVE_INFINITY;
        double y0 = Double.POSITIVE_INFINITY;
        double x1 = Double.NEGATIVE_INFINITY;
        double y1 = Double.NEGATIVE_INFINITY;
        for (PathObject a : region) {
            ROI r = a.getROI();
            x0 = Math.min(x0, r.getBoundsX());
            y0 = Math.min(y0, r.getBoundsY());
            x1 = Math.max(x1, r.getBoundsX() + r.getBoundsWidth());
            y1 = Math.max(y1, r.getBoundsY() + r.getBoundsHeight());
        }
        int ix0 = (int) Math.max(0, Math.floor(x0));
        int iy0 = (int) Math.max(0, Math.floor(y0));
        int ix1 = (int) Math.min(source.getWidth(), Math.ceil(x1));
        int iy1 = (int) Math.min(source.getHeight(), Math.ceil(y1));
        if (ix1 <= ix0 || iy1 <= iy0) {
            throw new IllegalArgumentException("The selected annotations do not overlap the image.");
        }
        return ImageRegion.createInstance(ix0, iy0, ix1 - ix0, iy1 - iy0, z, t);
    }

    private static Area regionShape(List<PathObject> region) {
        if (region == null) {
            return null;
        }
        Area area = new Area();
        for (PathObject a : region) {
            area.add(new Area(a.getROI().getShape()));
        }
        return area;
    }

    private void writeRerun() throws IOException {
        String refsCopy = paths.relative(paths.runReferencesCopy(runId));
        Map<String, Object> options = settings.withTrigger(RunRecord.TRIGGER_RERUN)
                .with("rerunOf", runId)
                .with("referencesSha256", refs.sha256())
                .with("regionIds", null)
                .toOptions();
        String text;
        Target first = targets.get(0);
        if (targets.size() == 1) {
            Map<String, String> v = new LinkedHashMap<>();
            v.put("RUN_ID", runId);
            v.put("STARTED_UTC", Instant.now().toString());
            v.put("LUMIC_VERSION", engine.lumicVersion());
            v.put("LUMIC_CITATION", LumicCredits.DOI_URL);
            v.put(
                    "PROJECT_PATH_LITERAL",
                    ScriptTemplates.groovyString(paths.baseDir().toString()));
            v.put("ENTRY_ID_LITERAL", ScriptTemplates.groovyString(first.entry().getID()));
            v.put("IMAGE_NAME_LITERAL", ScriptTemplates.groovyString(first.name()));
            v.put("REFERENCES_LITERAL", ScriptTemplates.groovyString(refsCopy));
            v.put("OPTIONS_LITERAL", ScriptTemplates.groovyMap(options));
            List<String> ids = new ArrayList<>(settings.regionIds());
            if (ids.isEmpty() && "annotations".equals(settings.region()) && !settings.regionByClass()) {
                first.regionAnnotations().forEach(a -> ids.add(a.getID().toString()));
            }
            v.put("REGION_IDS_LITERAL", ScriptTemplates.groovyList(ids));
            text = ScriptTemplates.render("rerun_unmix.groovy.template", v);
        } else {
            List<String> names = new ArrayList<>();
            targets.forEach(t -> names.add(t.name()));
            text = ProjectScript.render(
                    "This script replays run " + runId + " with the run's copy of the reference set.",
                    names,
                    refsCopy,
                    refs.sha256(),
                    options,
                    engine.lumicVersion());
        }
        Files.writeString(paths.rerunScript(runId), text, StandardCharsets.UTF_8);
    }

    /**
     * The reference set's name for output names and entry metadata. A run's copy
     * ({@code runs/<runId>/references.json}, used by {@code rerun.groovy} and workflow steps) keeps
     * the name of the set that run used, so a rerun updates the same entries.
     */
    static String referenceSetName(ReferenceSet refs, UnmixingPaths paths) {
        Path file = refs.path().toAbsolutePath().normalize();
        Path dir = file.getParent();
        if (dir != null
                && file.getFileName().toString().equals("references.json")
                && UnmixingPaths.isRunId(dir.getFileName().toString())
                && dir.getParent() != null
                && dir.getParent().equals(paths.runs())) {
            try {
                RunRecord earlier = RunRecord.read(dir.resolve("run.json"));
                if (earlier.references != null && earlier.references.name != null) {
                    return earlier.references.name;
                }
                if (earlier.references != null && earlier.references.file != null) {
                    String name = Path.of(earlier.references.file).getFileName().toString();
                    return name.toLowerCase(Locale.ROOT).endsWith(".json")
                            ? name.substring(0, name.length() - 5)
                            : name;
                }
            } catch (IOException | RuntimeException e) {
                logger.warn(
                        "Could not read the reference set name from {}: {}", dir.resolve("run.json"), e.getMessage());
            }
        }
        return refs.name();
    }

    /** @return the codes of warnings that concern this image (its own rows and set-wide rows) */
    private static String warningCodes(PreflightReport report, String image) {
        java.util.Set<String> codes = new java.util.TreeSet<>();
        for (var r : report.rows()) {
            if (r.severity() == PreflightReport.Severity.WARNING
                    && (r.image() == null || r.image().equals(image))) {
                codes.add(r.code());
            }
        }
        return String.join(", ", codes);
    }

    private static String refusal(PreflightReport report, String image) {
        List<String> why = new ArrayList<>();
        for (var r : report.rows()) {
            if (r.severity() == PreflightReport.Severity.ERROR
                    && (r.image() == null || r.image().equals(image))) {
                String m = r.message();
                why.add(m.startsWith(image + ": ") ? m.substring(image.length() + 2) : m);
            }
        }
        return String.join(" ", why);
    }

    /**
     * Threads the pyramid writer reads tiles with: two more than the Python processes, so a
     * process does not sit idle while its thread reads the next tile or compresses the last.
     *
     * @param processes Python processes
     * @return writer threads
     */
    static int writerThreads(int processes) {
        return Math.max(1, processes) + 2;
    }

    private void checkCanceled() {
        if (canceled) {
            throw new CanceledException();
        }
    }

    private static void closeQuietly(ImageServer<?> s) {
        try {
            s.close();
        } catch (Exception e) {
            logger.debug("Closing {} failed: {}", s.getPath(), e.toString());
        }
    }

    /**
     * Deletes {@code .temp/<runId>/} folders left by runs that are not running in this QuPath
     * (a crash, or QuPath closed during a run).
     */
    static void clearStaleTemp(UnmixingPaths paths) {
        Path temp = paths.temp();
        if (!Files.isDirectory(temp)) {
            return;
        }
        try (DirectoryStream<Path> dirs = Files.newDirectoryStream(temp)) {
            for (Path d : dirs) {
                String name = d.getFileName().toString();
                if (UnmixingPaths.isRunId(name) && !ACTIVE.contains(name)) {
                    logger.info("Removing temporary files of an earlier run: {}", d);
                    deleteQuietly(d);
                }
            }
        } catch (IOException e) {
            logger.warn("Could not list {}: {}", temp, e.getMessage());
        }
    }

    static void deleteQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try {
            ApposeSupport.deleteDirectoryRecursively(dir);
        } catch (IOException | RuntimeException e) {
            logger.warn("Could not delete {}: {}", dir, e.getMessage());
        }
    }

    private static void deleteFileQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            logger.warn("Could not delete the partial file {}: {}", file, e.getMessage());
        }
    }

    /** Thrown inside the run when it was canceled. */
    private static final class CanceledException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        CanceledException() {
            super("Canceled", null, false, false);
        }
    }
}
