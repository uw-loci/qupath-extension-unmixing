/*
 * Copyright 2026 Mike Nelson and contributors.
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
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.unmixing.LumicCredits;
import qupath.ext.unmixing.check.ImageFacts;
import qupath.ext.unmixing.check.Preflight;
import qupath.ext.unmixing.check.PreflightReport;
import qupath.ext.unmixing.run.RunLog;
import qupath.ext.unmixing.run.RunRecord;
import qupath.ext.unmixing.run.ScriptTemplates;
import qupath.ext.unmixing.run.UnmixingPaths;
import qupath.ext.unmixing.service.ApposeSupport;
import qupath.ext.unmixing.spectra.ReferenceSet;
import qupath.lib.common.GeneralTools;
import qupath.lib.images.ImageData;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.servers.ImageServers;
import qupath.lib.images.writers.ome.OMEPyramidWriter;
import qupath.lib.objects.PathObject;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;
import qupath.lib.regions.ImageRegion;
import qupath.lib.roi.interfaces.ROI;

/**
 * Unmixes one image: data check, pass 1 (level 0 computed tile by tile into a temporary
 * OME-TIFF, channels interleaved so each tile is computed once), pass 2 (the pyramid, built from
 * that file), the project entry, and the run folder ({@code run.json}, {@code run.txt}, {@code
 * run.log}, {@code references.json}, {@code rerun.groovy}, a row in {@code index.tsv}).
 *
 * <p>{@link #cancel()} stops the run: the busy Python processes are restarted (LUMIC cannot be
 * interrupted), the writer is interrupted, the temporary and partial files are deleted and the
 * record says {@code canceled}.
 */
public final class UnmixImageJob {

    private static final Logger logger = LoggerFactory.getLogger(UnmixImageJob.class);

    /** Run IDs whose temporary files are in use in this QuPath. */
    private static final Set<String> ACTIVE = ConcurrentHashMap.newKeySet();

    /** Where the tiles are solved; the production engine is the Python pool. */
    public interface Engine {
        /** Starts processes; @return how many run (at least 1) */
        int start(int wanted) throws IOException;

        /** @return a solver for these references and settings */
        TileUnmixer unmixer(double[][] basis, UnmixingSettings settings);

        /** Region means for the measurements output. */
        UnmixResult measure(ImageData<BufferedImage> imageData, PathObject annotation, ReferenceSet refs, String norm)
                throws IOException;

        /** Stops the tasks in flight (restarts their processes). */
        void cancelRunning();

        /** Called once the run ends, whatever its status. */
        void finish();

        /** @return the LUMIC version doing the work */
        String lumicVersion();
    }

    /** Steps shown to users, in order. */
    public enum Step {
        CHECKING("Checking the image"),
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
     * @param tilesDone tiles computed
     * @param tilesTotal level-0 tiles, 0 before pass 1
     * @param elapsedMs time since the run started
     * @param workers Python processes in use
     * @param outputFile the file being written, or null
     */
    public record Progress(Step step, long tilesDone, long tilesTotal, long elapsedMs, int workers, Path outputFile) {}

    private final Project<BufferedImage> project;
    private final ProjectImageEntry<BufferedImage> entry;
    private final ImageData<BufferedImage> imageData;
    private final ReferenceSet refs;
    private final UnmixingSettings settings;
    private final List<PathObject> regionAnnotations;
    private final Engine engine;
    private final UnmixingPaths paths;
    private final String runId;
    private final long startNanos = System.nanoTime();

    private volatile boolean canceled;
    private volatile Thread runThread;
    private volatile Step step = Step.CHECKING;
    private volatile boolean interruptible;
    private volatile UnmixedImageServer server;
    private volatile int workers;
    private volatile Path outputFile;
    private volatile PreflightReport report;
    private volatile ImageRegion outputBounds;

    /**
     * @param project the project, or null for an image opened outside a project
     * @param entry the source entry, or null without a project
     * @param imageData the source image (its hierarchy gives the region and the annotations)
     * @param refs the reference set
     * @param settings run settings
     * @param regionAnnotations area annotations for {@code region = "annotations"}; ignored otherwise
     * @param engine where tiles are solved
     */
    public UnmixImageJob(
            Project<BufferedImage> project,
            ProjectImageEntry<BufferedImage> entry,
            ImageData<BufferedImage> imageData,
            ReferenceSet refs,
            UnmixingSettings settings,
            List<PathObject> regionAnnotations,
            Engine engine)
            throws IOException {
        this.project = project;
        this.entry = entry;
        this.imageData = imageData;
        this.refs = refs;
        this.settings = settings;
        this.regionAnnotations = regionAnnotations == null ? List.of() : List.copyOf(regionAnnotations);
        this.engine = engine;
        this.paths =
                project != null ? UnmixingPaths.forProject(project) : UnmixingPaths.forFolder(imageFolder(imageData));
        this.runId = UnmixingPaths.newRunId(
                LocalDateTime.now(),
                settings.hash(refs.sha256(), imageData.getServer().getPath()));
        if ("annotations".equals(settings.region()) && this.regionAnnotations.isEmpty()) {
            throw new IllegalArgumentException("Select at least one area annotation, or choose Whole image.");
        }
        for (PathObject a : this.regionAnnotations) {
            if (a.getROI() == null || !a.getROI().isArea()) {
                throw new IllegalArgumentException("Region annotations must be areas: " + a.getDisplayedName());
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

    /** @return the data check, once the run has checked the image */
    public PreflightReport report() {
        return report;
    }

    /** @return progress for display */
    public Progress progress() {
        UnmixedImageServer s = server;
        return new Progress(
                step,
                s == null ? 0 : s.tilesComputed(),
                s == null ? 0 : s.tileCount(),
                (System.nanoTime() - startNanos) / 1_000_000,
                workers,
                outputFile);
    }

    /** @return the server of pass 1 (for tests and progress), or null before it */
    public UnmixedImageServer server() {
        return server;
    }

    /** @return true once {@link #cancel()} was called */
    public boolean isCanceled() {
        return canceled;
    }

    /**
     * Stops the run. Python processes busy with this run's tiles are restarted, the writer is
     * interrupted, and the run ends with status {@code canceled}. Once the output is being added
     * to the project the run finishes instead.
     */
    public void cancel() {
        if (canceled) {
            return;
        }
        canceled = true;
        logger.info("Run {}: cancel requested during '{}'", runId, step.text());
        if (interruptible) {
            // Restart first: an interrupted task hands its process back to the pool at once,
            // while LUMIC is still computing in it.
            engine.cancelRunning();
            Thread t = runThread;
            if (t != null) {
                t.interrupt();
            }
        }
    }

    /**
     * Runs the job on the calling thread.
     *
     * @return the outcome; refused, canceled and failed runs are recorded before this returns
     * @throws IOException if the run failed (the record says why)
     */
    public UnmixOutcome run() throws IOException {
        runThread = Thread.currentThread();
        ACTIVE.add(runId);
        RunRecord record = RunRecord.start(runId, RunRecord.KIND_UNMIX, settings.trigger());
        RunRecord.ImageResult result = new RunRecord.ImageResult();
        record.images.add(result);
        List<String> warnings = new ArrayList<>();
        RunLog log = null;
        Path temp = paths.tempRun(runId);
        try {
            paths.createFolders();
            clearStaleTemp(paths);
            log = RunLog.open(paths, runId, RunRecord.KIND_UNMIX);
            fillRecordHeader(record);
            Files.copy(refs.path(), paths.runReferencesCopy(runId), StandardCopyOption.REPLACE_EXISTING);
            writeRerun();
            record.outputs.rerunScript = paths.relative(paths.rerunScript(runId));

            ImageServer<BufferedImage> source = imageData.getServer();
            String imageName = imageName();
            fillImage(result, source, imageName);
            log.event(
                    "Image %s: %d x %d, %d channels; references %s (%s)",
                    imageName, source.getWidth(), source.getHeight(), source.nChannels(), refs.name(), refs.sha256());

            // Data check.
            ImageFacts facts = ImageFacts.read(imageName, entry == null ? null : entry.getID(), source, true);
            report = Preflight.check(
                    List.of(facts), refs, new Preflight.Options(settings.planes(), paths.freeBytes(), paths));
            record.setPreflight(report);
            report.rows().forEach(r -> {
                if (r.severity() == PreflightReport.Severity.WARNING) {
                    warnings.add(r.toText());
                }
            });
            log.event("Data check:%n%s", report.toText());
            if (report.isRefused(imageName)) {
                String why = refusal(report, imageName);
                result.status = RunRecord.STATUS_SKIPPED;
                result.message = why;
                return finish(
                        record, log, RunRecord.STATUS_FAILED, result, warnings, "Refused by the data check: " + why);
            }
            if (settings.failOnWarnings() && !warnings.isEmpty()) {
                result.status = RunRecord.STATUS_SKIPPED;
                result.message = "stopped on data-check warnings (failOnWarnings)";
                return finish(record, log, RunRecord.STATUS_FAILED, result, warnings, result.message);
            }
            checkCanceled();

            step = Step.STARTING;
            int wanted = Math.max(1, record.settings.workers);
            workers = engine.start(wanted);
            record.settings.workers = workers;
            log.event("Python processes: %d (wanted %d), LUMIC %s", workers, wanted, engine.lumicVersion());
            checkCanceled();

            if ("measurements".equals(settings.output())) {
                return measure(record, log, result, warnings);
            }
            return unmixToImage(record, log, result, warnings, source, temp);
        } catch (RuntimeException | IOException e) {
            if (!canceled) {
                Thread.interrupted();
                deleteQuietly(temp);
                deleteFileQuietly(outputFile);
                String why = e.getMessage() == null ? e.toString() : e.getMessage();
                logger.error("Run {} failed: {}", runId, why, e);
                result.status = RunRecord.STATUS_FAILED;
                result.message = why;
                result.outputFile = null;
                finish(record, log, RunRecord.STATUS_FAILED, result, warnings, why);
                throw e instanceof IOException io ? io : new IOException(why, e);
            }
            Thread.interrupted(); // file and record writes below must not see the interrupt
            deleteQuietly(temp);
            deleteFileQuietly(outputFile);
            result.status = RunRecord.STATUS_CANCELED;
            result.message = "Stopped by you.";
            result.outputFile = null;
            return finish(record, log, RunRecord.STATUS_CANCELED, result, warnings, "Stopped by you.");
        } finally {
            ACTIVE.remove(runId);
            runThread = null;
            engine.finish();
        }
    }

    private UnmixOutcome unmixToImage(
            RunRecord record,
            RunLog log,
            RunRecord.ImageResult result,
            List<String> warnings,
            ImageServer<BufferedImage> source,
            Path temp)
            throws IOException {
        boolean single = "current".equals(settings.planes()) || (source.nZSlices() == 1 && source.nTimepoints() == 1);
        ImageRegion bounds = bounds(source, single);
        Area shape = regionShape();
        List<String> names = RegionMeasurements.displayNames(refs);
        UnmixedImageServer computed = new UnmixedImageServer(
                source,
                names,
                settings.hasResidual(),
                engine.unmixer(refs.values(), settings),
                bounds,
                shape,
                single,
                () -> canceled,
                runId);
        server = computed;
        Path level0 = temp.resolve("level0.ome.tif");
        Files.createDirectories(temp);
        String date = LocalDate.now().toString();
        String outName = settings.outputName(imageName(), refs.name(), date);
        Path finalFile = paths.outputImage(imageName(), refs.name(), runId);

        // Pass 1: level 0 only, interleaved, so the writer asks for each tile once.
        step = Step.UNMIXING;
        log.event(
                "Pass 1: %d tiles of %d x %d -> %s",
                computed.tileCount(), UnmixingSettings.TILE_SIZE, UnmixingSettings.TILE_SIZE, level0);
        long t0 = System.nanoTime();
        interruptible = true;
        try {
            if (canceled) {
                throw new CanceledException();
            }
            new OMEPyramidWriter.Builder(computed)
                    .downsamples(1.0)
                    .tileSize(UnmixingSettings.TILE_SIZE)
                    .channelsInterleaved()
                    .parallelize(workers)
                    .allZSlices()
                    .allTimePoints()
                    .uncompressed()
                    .build()
                    .writeSeries(level0.toString());
        } catch (IOException | RuntimeException e) {
            if (canceled) {
                throw new CanceledException();
            }
            throw e;
        } finally {
            interruptible = false;
        }
        checkCanceled();
        double pass1 = ApposeSupport.elapsedMs(t0) / 1000.0;
        TileUnmixer.TileStats stats = computed.stats();
        log.event(
                "Pass 1 done in %.1f s: %d tiles computed (%d of %d expected), %d skipped, %d failed",
                pass1,
                computed.tilesComputed(),
                computed.tilesComputed(),
                computed.tileCount(),
                computed.tilesSkipped(),
                computed.tilesFailed());
        if (computed.tilesFailed() > 0) {
            throw new IOException(computed.tilesFailed() + " of " + computed.tileCount() + " tiles failed: "
                    + computed.firstFailure());
        }

        // Pass 2: the pyramid, read back from the level-0 file (pure I/O).
        step = Step.PYRAMID;
        outputFile = finalFile;
        Files.createDirectories(finalFile.getParent());
        long t1 = System.nanoTime();
        interruptible = true;
        try (ImageServer<BufferedImage> level0Server = ImageServers.buildServer(level0.toUri())) {
            new OMEPyramidWriter.Builder(level0Server)
                    .dyadicDownsampling()
                    .tileSize(UnmixingSettings.TILE_SIZE)
                    .channelsInterleaved()
                    .parallelize()
                    .allZSlices()
                    .allTimePoints()
                    .losslessCompression()
                    .build()
                    .writeSeries(finalFile.toString());
        } catch (Exception e) {
            if (canceled) {
                throw new CanceledException();
            }
            throw e instanceof IOException io ? io : new IOException(e);
        } finally {
            interruptible = false;
        }
        checkCanceled();
        deleteQuietly(temp);
        log.event("Pass 2 done in %.1f s -> %s", ApposeSupport.elapsedMs(t1) / 1000.0, finalFile);

        result.outputFile = paths.relative(finalFile);
        result.tiles = computed.tilesComputed();
        result.solvedPixels = stats.solvedPixels();
        result.zeroPixels = stats.zeroPixels();
        result.nanPixels = stats.nanPixels();
        result.bvlsFallbackPixels = stats.bvlsFallback();
        double rel = stats.relativeResidual();
        result.relativeResidual = Double.isFinite(rel) ? rel : null;

        String entryName = null;
        String entryId = null;
        if (project != null) {
            step = Step.ADDING;
            Map<String, String> meta = entryMetadata(record);
            UnmixedEntry.Added added = UnmixedEntry.addOrRefresh(
                    project,
                    entry,
                    settings.copyAnnotations()
                            ? UnmixedEntry.annotationsFor(
                                    imageData.getHierarchy().getAnnotationObjects(), bounds, single)
                            : List.of(),
                    finalFile,
                    outName,
                    meta,
                    "update".equals(settings.existing()));
            entryName = added.entry().getImageName();
            entryId = added.entry().getID();
            result.outputEntryId = entryId;
            if (added.supersededFile() != null) {
                result.supersededFile = paths.relative(added.supersededFile());
            }
            log.event(
                    "%s project entry '%s' (%d annotations copied)",
                    added.refreshed() ? "Refreshed" : "Added", entryName, added.annotationsCopied());
        }
        result.status = RunRecord.STATUS_COMPLETE;
        result.message = String.format(
                java.util.Locale.ROOT,
                "%d tiles, relative residual %s",
                computed.tilesComputed(),
                result.relativeResidual == null ? "n/a" : String.format(java.util.Locale.ROOT, "%.4g", rel));
        UnmixOutcome o = finish(record, log, RunRecord.STATUS_COMPLETE, result, warnings, result.message);
        return new UnmixOutcome(
                o.status(),
                o.runId(),
                o.imageName(),
                entryName,
                entryId,
                finalFile.toString(),
                o.runFolder(),
                o.message(),
                o.warnings(),
                o.tiles(),
                o.seconds());
    }

    private UnmixOutcome measure(RunRecord record, RunLog log, RunRecord.ImageResult result, List<String> warnings)
            throws IOException {
        step = Step.MEASURING;
        int done = 0;
        for (PathObject a : regionAnnotations) {
            checkCanceled();
            UnmixResult r = engine.measure(imageData, a, refs, settings.normalization());
            log.event("Measured %s: %s", a.getDisplayedName(), r.measurements());
            result.solvedPixels += r.pixels() - r.unresolvedPixels();
            result.nanPixels += r.unresolvedPixels();
            done++;
        }
        result.status = RunRecord.STATUS_COMPLETE;
        result.message = "Mean abundances written to " + done + " annotation(s)";
        return finish(record, log, RunRecord.STATUS_COMPLETE, result, warnings, result.message);
    }

    private UnmixOutcome finish(
            RunRecord record,
            RunLog log,
            String status,
            RunRecord.ImageResult result,
            List<String> warnings,
            String message) {
        step = Step.RECORDING;
        double seconds = (System.nanoTime() - startNanos) / 1e9;
        result.seconds = seconds;
        record.finish(status);
        try {
            record.write(paths);
        } catch (IOException e) {
            logger.error("Could not write the run record for {}: {}", runId, e.getMessage());
        }
        if (log != null) {
            log.event("%s", message);
            log.close(status, 1, refs.name());
        }
        step = Step.DONE;
        logger.info("Unmixing run {} {}: {}", runId, status, message);
        return new UnmixOutcome(
                RunRecord.STATUS_SKIPPED.equals(result.status) ? RunRecord.STATUS_SKIPPED : status,
                runId,
                result.sourceName,
                null,
                null,
                null,
                paths.runDir(runId).toString(),
                message,
                List.copyOf(warnings),
                result.tiles,
                seconds);
    }

    private void fillRecordHeader(RunRecord record) {
        String ext = GeneralTools.getPackageVersion(UnmixImageJob.class);
        record.software.extension = ext == null ? "dev" : ext;
        record.software.lumic = engine.lumicVersion();
        record.software.qupath = GeneralTools.getVersion();
        if (project != null) {
            record.project = new RunRecord.ProjectInfo();
            record.project.name = project.getName();
            record.project.path = paths.baseDir().toString();
        }
        record.setReferences(refs, paths);
        RunRecord.Settings s = new RunRecord.Settings();
        s.normalization = settings.normalization();
        s.residual = settings.residual();
        s.nanPolicy = settings.nanPolicy();
        s.planes = settings.planes();
        s.tileSize = UnmixingSettings.TILE_SIZE;
        s.workers = settings.workers() > 0
                ? settings.workers()
                : qupath.ext.unmixing.service.WorkerSizing.resolve(
                                qupath.ext.unmixing.preferences.UnmixingPreferences.getWorkers())
                        .count();
        s.compression = "measurements".equals(settings.output()) ? null : "lossless";
        s.solver = UnmixingSettings.solverFor(refs.nComponents());
        record.settings = s;
    }

    private void fillImage(RunRecord.ImageResult r, ImageServer<BufferedImage> source, String name) {
        r.sourceName = name;
        r.sourceEntryId = entry == null ? null : entry.getID();
        r.sourceUri = source.getURIs().isEmpty()
                ? source.getPath()
                : source.getURIs().iterator().next().toString();
        r.width = source.getWidth();
        r.height = source.getHeight();
        r.channels = source.nChannels();
        r.z = source.nZSlices();
        r.t = source.nTimepoints();
        var cal = source.getPixelCalibration();
        r.pixelSizeUm = cal.hasPixelSizeMicrons() ? cal.getAveragedPixelSizeMicrons() : null;
    }

    private Map<String, String> entryMetadata(RunRecord record) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(UnmixedEntry.KEY_KIND, UnmixedEntry.VALUE_KIND);
        m.put(UnmixedEntry.KEY_SOURCE_IMAGE, imageName());
        if (entry != null) {
            m.put(UnmixedEntry.KEY_SOURCE_ID, entry.getID());
        }
        m.put(UnmixedEntry.KEY_REFERENCE_SET, refs.name());
        m.put(UnmixedEntry.KEY_REFERENCES, paths.relative(refs.path()));
        m.put(UnmixedEntry.KEY_REFERENCES_SHA, refs.sha256());
        m.put(UnmixedEntry.KEY_RUN, runId);
        m.put(UnmixedEntry.KEY_LUMIC, record.software.lumic);
        m.put(UnmixedEntry.KEY_NORMALIZATION, settings.normalization());
        m.put(UnmixedEntry.KEY_RESIDUAL, settings.residual());
        ImageRegion b = outputBounds;
        m.put(
                UnmixedEntry.KEY_REGION,
                "annotations".equals(settings.region()) && b != null
                        ? String.format(java.util.Locale.ROOT, "annotations, offset x=%d y=%d", b.getX(), b.getY())
                        : "whole image");
        m.put(
                UnmixedEntry.KEY_UNMIXED_WITH,
                "LUMIC " + record.software.lumic + ", doi:" + LumicCredits.DOI_URL.replace("https://doi.org/", ""));
        return m;
    }

    private ImageRegion bounds(ImageServer<BufferedImage> source, boolean single) {
        int z = single ? Math.min(settings.z(), source.nZSlices() - 1) : 0;
        int t = single ? Math.min(settings.t(), source.nTimepoints() - 1) : 0;
        ImageRegion b;
        if (!"annotations".equals(settings.region())) {
            b = ImageRegion.createInstance(0, 0, source.getWidth(), source.getHeight(), z, t);
        } else {
            double x0 = Double.POSITIVE_INFINITY;
            double y0 = Double.POSITIVE_INFINITY;
            double x1 = Double.NEGATIVE_INFINITY;
            double y1 = Double.NEGATIVE_INFINITY;
            for (PathObject a : regionAnnotations) {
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
            b = ImageRegion.createInstance(ix0, iy0, ix1 - ix0, iy1 - iy0, z, t);
        }
        outputBounds = b;
        return b;
    }

    private Area regionShape() {
        if (!"annotations".equals(settings.region())) {
            return null;
        }
        Area area = new Area();
        for (PathObject a : regionAnnotations) {
            area.add(new Area(a.getROI().getShape()));
        }
        return area;
    }

    private void writeRerun() throws IOException {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("RUN_ID", runId);
        v.put("STARTED_UTC", java.time.Instant.now().toString());
        v.put("LUMIC_VERSION", engine.lumicVersion());
        v.put("LUMIC_CITATION", LumicCredits.DOI_URL);
        v.put(
                "PROJECT_PATH_LITERAL",
                ScriptTemplates.groovyString(paths.baseDir().toString()));
        v.put("ENTRY_ID_LITERAL", ScriptTemplates.groovyString(entry == null ? "" : entry.getID()));
        v.put("IMAGE_NAME_LITERAL", ScriptTemplates.groovyString(imageName()));
        v.put("REFERENCES_LITERAL", ScriptTemplates.groovyString(paths.relative(paths.runReferencesCopy(runId))));
        v.put(
                "OPTIONS_LITERAL",
                ScriptTemplates.groovyMap(
                        settings.withTrigger(RunRecord.TRIGGER_RERUN).toOptions()));
        List<String> ids = new ArrayList<>();
        if ("annotations".equals(settings.region())) {
            regionAnnotations.forEach(a -> ids.add(a.getID().toString()));
        }
        v.put("REGION_IDS_LITERAL", ScriptTemplates.groovyList(ids));
        Files.writeString(
                paths.rerunScript(runId),
                ScriptTemplates.render("rerun_unmix.groovy.template", v),
                java.nio.charset.StandardCharsets.UTF_8);
    }

    private String imageName() {
        if (entry != null) {
            return entry.getImageName();
        }
        String n = imageData.getServer().getMetadata().getName();
        return n == null || n.isBlank() ? "image" : n;
    }

    private static String refusal(PreflightReport report, String image) {
        List<String> why = new ArrayList<>();
        for (var r : report.rows()) {
            if (r.severity() == PreflightReport.Severity.ERROR
                    && (r.image() == null || r.image().equals(image))) {
                why.add(r.message());
            }
        }
        return String.join(" ", why);
    }

    private void checkCanceled() {
        if (canceled) {
            throw new CanceledException();
        }
    }

    private static Path imageFolder(ImageData<BufferedImage> imageData) {
        for (var uri : imageData.getServer().getURIs()) {
            if ("file".equals(uri.getScheme())) {
                Path p = Path.of(uri).getParent();
                if (p != null) {
                    return p;
                }
            }
        }
        throw new IllegalArgumentException(
                "The image is not in a project and not a local file, so there is no folder to write to.");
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
