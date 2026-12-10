/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.refs;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.unmixing.LumicCredits;
import qupath.ext.unmixing.run.RunLog;
import qupath.ext.unmixing.run.RunRecord;
import qupath.ext.unmixing.run.UnmixingPaths;
import qupath.ext.unmixing.service.ApposeUnmixingService;
import qupath.ext.unmixing.spectra.DetectorSpec;
import qupath.ext.unmixing.spectra.ReferenceSet;
import qupath.ext.unmixing.spectra.SpectrumCache;
import qupath.lib.common.GeneralTools;
import qupath.lib.images.ImageData;
import qupath.lib.objects.PathObject;
import qupath.lib.projects.Project;

/**
 * Reference builds with a record: each step (measuring annotations, sampling curves, finding
 * candidates, MCR-ALS, saving a set, downloading a curve) writes a run folder ({@code run.json},
 * {@code run.txt}, {@code run.log}) and a line in {@code runs/index.tsv}, like an unmixing run.
 * Each component a step makes gets the step's run ID in its provenance ({@code run_id}), so a
 * saved set leads back to the runs that made its rows. The Reference Spectra window and the
 * scripting methods both build through here.
 */
public final class ReferenceRuns {

    private static final Logger logger = LoggerFactory.getLogger(ReferenceRuns.class);

    /** Provenance key: the run that made a component. */
    public static final String KEY_RUN_ID = "run_id";

    private ReferenceRuns() {}

    /** One step's open record. */
    public static final class Run {
        private final UnmixingPaths paths;
        private final RunRecord record;
        private final RunLog log;

        private Run(UnmixingPaths paths, RunRecord record, RunLog log) {
            this.paths = paths;
            this.record = record;
            this.log = log;
        }

        /** @return the run ID */
        public String runId() {
            return record.runId;
        }

        /** @return what the step read and made, to fill in */
        public RunRecord.Build build() {
            return record.build;
        }

        /** @return the record */
        public RunRecord record() {
            return record;
        }

        /** Appends a line to {@code run.log}. */
        public void event(String fmt, Object... args) {
            log.event(fmt, args);
        }

        /** Records the components made, and stamps each with this run's ID. */
        public void made(List<ReferenceDraft.Component> components) {
            List<RunRecord.BuiltComponent> out = new ArrayList<>();
            for (ReferenceDraft.Component c : components) {
                c.putProvenance(KEY_RUN_ID, record.runId);
                RunRecord.BuiltComponent b = new RunRecord.BuiltComponent();
                b.name = c.name();
                Object source = c.provenance().get("source");
                b.source = source == null ? null : source.toString();
                Object px = c.provenance().get("pixels");
                b.pixels = px instanceof Number n ? n.longValue() : null;
                b.values = c.values();
                out.add(b);
            }
            record.build.components = out;
            log.event(
                    "Made %d component(s): %s",
                    out.size(), out.stream().map(b -> b.name).toList());
        }

        /** Records a saved file and keeps a copy of it in the run folder. */
        public void saved(ReferenceSet set) throws IOException {
            record.setReferences(set, paths);
            record.outputs.referencesFile = paths.relative(set.path());
            record.outputs.referencesSha256 = set.sha256();
            Files.copy(set.path(), paths.runReferencesCopy(record.runId), StandardCopyOption.REPLACE_EXISTING);
            log.event("Saved %s (SHA-256 %s)", paths.relative(set.path()), set.sha256());
        }
    }

    /**
     * Candidate spectra and the components made from them.
     *
     * @param spectra one row per candidate
     * @param components the same as draft components, stamped with the run ID
     */
    public record Found(double[][] spectra, List<ReferenceDraft.Component> components) {}

    /**
     * MCR-ALS's outcome and the components made from it.
     *
     * @param refined the refinement
     * @param components its spectra as draft components, stamped with the run ID
     */
    public record Refining(CandidateSearch.Refined refined, List<ReferenceDraft.Component> components) {}

    /** A step that fills its run and returns its result. */
    @FunctionalInterface
    public interface Step<T> {
        T apply(Run run) throws Exception;
    }

    /**
     * Runs a step under a new run record (reference builds, and Preview, which writes no image
     * but is logged). The record is written whatever happens: complete,
     * canceled (a {@link CancellationException}) or failed (the exception, which is rethrown).
     *
     * @param project the project; required
     * @param kind {@link RunRecord#KIND_REFERENCES_FROM_ANNOTATIONS} etc.
     * @param trigger {@link RunRecord#TRIGGER_DIALOG} or {@link RunRecord#TRIGGER_SCRIPT}
     * @param options the step's options as the user set them
     */
    public static <T> T record(Project<?> project, String kind, String trigger, Map<String, ?> options, Step<T> step)
            throws IOException {
        UnmixingPaths paths = UnmixingPaths.forProject(project);
        paths.createFolders();
        String runId = newRunId(paths, kind + options);
        RunRecord record = RunRecord.start(runId, kind, trigger);
        record.options = new LinkedHashMap<>(options == null ? Map.of() : options);
        record.build = new RunRecord.Build();
        record.project = new RunRecord.ProjectInfo();
        record.project.name = project.getName();
        record.project.path = paths.baseDir().toString();
        RunLog log = RunLog.open(paths, runId, kind);
        Run run = new Run(paths, record, log);
        String status = RunRecord.STATUS_FAILED;
        String message = null;
        try {
            T result = step.apply(run);
            status = RunRecord.STATUS_COMPLETE;
            return result;
        } catch (CancellationException e) {
            status = RunRecord.STATUS_CANCELED;
            message = "Stopped by you.";
            throw e;
        } catch (IOException | RuntimeException e) {
            message = e.getMessage() == null ? e.toString() : e.getMessage();
            throw e;
        } catch (Exception e) {
            message = e.getMessage() == null ? e.toString() : e.getMessage();
            throw new IOException(message, e);
        } finally {
            fillSoftware(record);
            if (message != null) {
                log.event("%s", message);
                record.build.result = record.build.result == null ? message : record.build.result + " " + message;
            }
            record.finish(status);
            try {
                record.write(paths);
            } catch (IOException e) {
                logger.error("Could not write the run record for {}: {}", runId, e.getMessage());
            }
            int imagesRead = record.build.imageName != null || record.build.imageEntryId != null ? 1 : 0;
            log.close(status, imagesRead, record.outputs.referencesFile == null ? "" : record.outputs.referencesFile);
            logger.info("Reference run {} ({}) {}", runId, kind, status);
        }
    }

    /** Measures annotations (window and script). */
    public static AnnotationReferences.Result measureAnnotations(
            Project<?> project,
            String trigger,
            ScriptRunner runner,
            ImageData<BufferedImage> imageData,
            String imageName,
            String entryId,
            Collection<PathObject> annotations,
            AnnotationReferences.Options options,
            BiConsumer<Integer, Integer> progress,
            BooleanSupplier canceled)
            throws IOException {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("grouping", options.grouping());
        o.put("brighterHalf", options.brighterHalf());
        o.put("skipSaturated", options.skipSaturated());
        if (options.offset().values() != null) {
            o.put(
                    "offset",
                    java.util.Arrays.stream(options.offset().values()).boxed().toList());
        }
        if (!options.offset().backgroundClass().isEmpty()) {
            o.put("offsetClass", options.offset().backgroundClass());
        }
        Map<String, String> metadata = entryMetadata(project, entryId);
        return record(project, RunRecord.KIND_REFERENCES_FROM_ANNOTATIONS, trigger, o, run -> {
            image(run, imageData, imageName, entryId);
            regions(run, annotations);
            AnnotationReferences.Result r = AnnotationReferences.measure(
                    runner, imageData, imageName, entryId, metadata, annotations, options, progress, canceled);
            for (ReferenceDraft.Component c : r.components()) {
                c.putProvenance("skip_saturated", options.skipSaturated());
                c.putProvenance("brighter_half", options.brighterHalf());
            }
            run.made(r.components());
            return r;
        });
    }

    /** @return the metadata of the project entry with this ID, or null */
    static Map<String, String> entryMetadata(Project<?> project, String entryId) {
        if (project == null || entryId == null) {
            return null;
        }
        for (var e : project.getImageList()) {
            if (entryId.equals(e.getID())) {
                return e.getMetadata();
            }
        }
        return null;
    }

    /** Samples emission curves through a detector (window and script). */
    public static LibraryReferences.Result sampleCurves(
            Project<?> project,
            String trigger,
            ScriptRunner runner,
            List<SpectrumCache.Curve> curves,
            DetectorSpec detector)
            throws IOException {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("curves", curves.stream().map(SpectrumCache.Curve::key).toList());
        o.put("detector", detector.describe());
        return record(project, RunRecord.KIND_REFERENCES_FROM_LIBRARY, trigger, o, run -> {
            run.build().detector = detector.describe();
            run.build().curves = curves.stream()
                    .map(c -> c.displayName() + " (" + c.key() + (c.note() == null ? "" : ", " + c.note()) + ")")
                    .toList();
            network(run, curves);
            LibraryReferences.Result r = LibraryReferences.sample(runner, curves, detector);
            run.made(r.components());
            return r;
        });
    }

    /** Finds candidate spectra in a pixel sample (window and script). */
    public static Found findCandidates(
            Project<?> project,
            String trigger,
            ScriptRunner runner,
            ImageData<BufferedImage> imageData,
            String imageName,
            String entryId,
            Collection<PathObject> regions,
            CandidateSearch.Sample sample,
            int components,
            CandidateSearch.Settings settings)
            throws IOException {
        return record(
                project, RunRecord.KIND_CANDIDATE_SPECTRA, trigger, candidateOptions(settings, components), run -> {
                    image(run, imageData, imageName, entryId);
                    regions(run, regions);
                    run.build().sample = sample.description() + ", " + sample.n() + " pixels";
                    double[][] found = CandidateSearch.findCandidates(runner, sample, components, settings);
                    List<ReferenceDraft.Component> comps =
                            CandidateSearch.components(found, "candidate", sample, settings, null);
                    run.made(comps);
                    return new Found(found, comps);
                });
    }

    /** Refines spectra with MCR-ALS (window and script). */
    public static Refining refine(
            Project<?> project,
            String trigger,
            ScriptRunner runner,
            ImageData<BufferedImage> imageData,
            String imageName,
            String entryId,
            Collection<PathObject> regions,
            CandidateSearch.Sample sample,
            double[][] start,
            CandidateSearch.Settings settings,
            BiConsumer<Long, Long> progress)
            throws IOException {
        Map<String, Object> o = candidateOptions(settings, start.length);
        o.put("startSpectra", start);
        return record(project, RunRecord.KIND_MCR_ALS, trigger, o, run -> {
            image(run, imageData, imageName, entryId);
            regions(run, regions);
            run.build().sample = sample.description() + ", " + sample.n() + " pixels";
            CandidateSearch.Refined r = CandidateSearch.refine(runner, sample, start, settings, progress);
            run.build().result = r.statusLine();
            List<ReferenceDraft.Component> comps =
                    CandidateSearch.components(r.spectra(), "mcr_als", sample, settings, r);
            run.made(comps);
            return new Refining(r, comps);
        });
    }

    /** Saves a set (window and script); the record keeps a copy of the file as written. */
    public static ReferenceSet save(
            Project<?> project,
            String trigger,
            ScriptRunner runner,
            ReferenceDraft draft,
            Path target,
            boolean overwrite,
            boolean withoutNames,
            Clock clock)
            throws IOException {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("name", target.getFileName().toString());
        o.put("overwrite", overwrite);
        o.put("withoutNames", withoutNames);
        o.put("replaced", Files.exists(target));
        return record(project, RunRecord.KIND_REFERENCES_SAVED, trigger, o, run -> {
            List<String> made = new ArrayList<>();
            for (ReferenceDraft.Component c : draft.included()) {
                Object id = c.provenance().get(KEY_RUN_ID);
                made.add(c.name() + (id == null ? "" : " (run " + id + ")"));
            }
            run.build().result = "components: " + String.join(", ", made);
            ReferenceSet set = ReferenceWriter.save(runner, draft, target, overwrite, withoutNames, clock);
            run.saved(set);
            return set;
        });
    }

    /** Records a curve just downloaded from FPbase into the project's cache. */
    public static void recordDownload(Project<?> project, SpectrumCache.Curve curve) throws IOException {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("curve", curve.key());
        record(project, RunRecord.KIND_FPBASE_DOWNLOAD, RunRecord.TRIGGER_DIALOG, o, run -> {
            network(run, List.of(curve));
            run.build().curves = List.of(curve.displayName() + " (" + curve.key() + ", " + curve.note() + ")");
            run.event("Downloaded %s: %s", curve.displayName(), curve.note());
            return null;
        });
    }

    /** Lists the curves that came from FPbase as the record's network use. */
    static void network(Run run, List<SpectrumCache.Curve> curves) {
        List<RunRecord.NetworkUse> out = new ArrayList<>();
        for (SpectrumCache.Curve c : curves) {
            Map<String, Object> p = c.provenance() == null ? Map.of() : c.provenance();
            if (!SpectrumCache.SOURCE_FPBASE.equals(c.source())) {
                continue;
            }
            RunRecord.NetworkUse n = new RunRecord.NetworkUse();
            n.name = c.displayName();
            n.url = p.get("url") == null ? null : p.get("url").toString();
            n.spectrumId = p.get("fpbase_spectrum_id") instanceof Number id ? id.intValue() : null;
            n.retrievedUtc = p.get("retrieved_utc") == null
                    ? null
                    : p.get("retrieved_utc").toString();
            n.sha256 =
                    p.get("curve_sha256") == null ? null : p.get("curve_sha256").toString();
            n.cacheDir = c.directory() == null ? null : c.directory().toString();
            out.add(n);
        }
        run.record().network = out;
    }

    private static Map<String, Object> candidateOptions(CandidateSearch.Settings s, int components) {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("components", components);
        o.put("samplePixels", s.samplePixels());
        o.put("npc", s.npc());
        o.put("noisePercent", s.noisePercent());
        o.put("maxIterations", s.maxIterations());
        o.put("tolPercent", s.tolPercent());
        o.put("mcrNorm", s.norm());
        o.put("seed", s.seed());
        return o;
    }

    static void image(Run run, ImageData<BufferedImage> imageData, String imageName, String entryId) {
        run.build().imageName = imageName;
        run.build().imageEntryId = entryId;
        if (imageData != null) {
            var uris = imageData.getServer().getURIs();
            run.build().imageUri =
                    uris.isEmpty() ? null : uris.iterator().next().toString();
        }
    }

    /** Records the annotations a step read: ID, plane and geometry (names left out). */
    public static void regions(Run run, Collection<PathObject> annotations) {
        List<RunRecord.Shape> shapes = new ArrayList<>();
        List<String> classes = new ArrayList<>();
        for (PathObject a : annotations == null ? List.<PathObject>of() : annotations) {
            if (a.getROI() == null) {
                continue;
            }
            RunRecord.Shape s = new RunRecord.Shape();
            s.id = a.getID().toString();
            s.z = a.getROI().getZ();
            s.t = a.getROI().getT();
            s.wkt = a.getROI().getGeometry().toText();
            shapes.add(s);
            classes.add(a.getPathClass() == null ? null : a.getPathClass().toString());
            run.build().z = s.z;
            run.build().t = s.t;
        }
        run.build().regions = shapes;
        run.build().regionClasses = classes;
    }

    private static void fillSoftware(RunRecord record) {
        String ext = GeneralTools.getPackageVersion(ReferenceRuns.class);
        record.software.extension = ext == null ? "dev" : ext;
        record.software.qupath = GeneralTools.getVersion();
        ApposeUnmixingService service = ApposeUnmixingService.getInstance();
        String lumic = service.getLumicVersion();
        record.software.lumic = lumic == null ? LumicCredits.LUMIC_VERSION : lumic;
        Map<String, String> py = service.getPythonVersions();
        record.software.python = py.get("python");
        record.software.numpy = py.get("numpy");
        record.software.scipy = py.get("scipy");
        record.software.scikitLearn = py.get("scikit-learn");
    }

    /** A run ID not yet used in this project. */
    static String newRunId(UnmixingPaths paths, String seed) {
        String id;
        int salt = 0;
        do {
            String hash = Integer.toHexString((seed + System.nanoTime() + salt++).hashCode() & 0xffffff);
            id = UnmixingPaths.newRunId(LocalDateTime.now(), hash);
        } while (Files.exists(paths.runDir(id)));
        return id;
    }
}
