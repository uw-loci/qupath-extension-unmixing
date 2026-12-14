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

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.unmixing.LumicCredits;
import qupath.ext.unmixing.check.Identifiability;
import qupath.ext.unmixing.inputs.InputCorrection;
import qupath.ext.unmixing.refs.ReferenceRuns;
import qupath.ext.unmixing.run.RunRecord;
import qupath.ext.unmixing.run.UnmixingPaths;
import qupath.ext.unmixing.service.ApposeUnmixingService;
import qupath.ext.unmixing.spectra.ReferenceSet;
import qupath.lib.images.ImageData;
import qupath.lib.images.servers.ImageChannel;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.objects.PathObject;
import qupath.lib.objects.hierarchy.PathObjectHierarchy;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;
import qupath.lib.regions.ImageRegion;

/**
 * Adds a project entry of linear virtual channels ({@link LinearChannels}) for one image, with a
 * run record, and compares the channels with the default solver on a pixel sample.
 */
public final class LinearEntry {

    private static final Logger logger = LoggerFactory.getLogger(LinearEntry.class);

    /** Option (besides the unmixing options): compare with the default solver on a sample (default true). */
    public static final String OPTION_COMPARE = "compare";

    /** Entry metadata: saturated pixels in the comparison's pixel sample (an estimate). */
    public static final String KEY_SATURATION = "Unmixing linear saturation (sample)";

    private LinearEntry() {}

    /**
     * What was made.
     *
     * @param entry the new entry
     * @param weights the weights
     * @param check the comparison with the default solver, or null when it was not made
     * @param checkError why there is no comparison, or null
     * @param runId the run record's ID
     * @param saturation saturated pixels in the pixel sample, an estimate
     */
    public record Created(
            ProjectImageEntry<BufferedImage> entry,
            LinearChannels.Weights weights,
            LinearChannels.Check check,
            String checkError,
            String runId,
            SaturationCount.Report saturation) {

        /** @return a few lines for the log, the dialog and scripts */
        public String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append(String.format(
                    Locale.ROOT,
                    "Added '%s' (%d linear channels, no file). %s Condition number of the references %.3g (how "
                            + "much the linear result can magnify noise; 1 is ideal).",
                    entry.getImageName(),
                    weights.names().size(),
                    LinearChannels.ABOUT,
                    weights.conditionNumber()));
            sb.append(' ');
            sb.append(check != null ? check.text() : "Not compared with the default solver: " + checkError);
            sb.append(" Run ").append(runId).append('.');
            sb.append('\n').append(saturationText());
            return sb.toString();
        }

        /** @return the saturation estimate in words, named after the source image */
        public String saturationText() {
            String source = entry.getMetadata().get(UnmixedEntry.KEY_SOURCE_IMAGE);
            return saturation.text(source == null ? "The source image" : source);
        }
    }

    /**
     * Checks that would stop {@link #create} before anything is written.
     *
     * @return why linear channels cannot be made for this image and set, or null
     */
    public static String refusal(int components, int setChannels, int imageChannels) {
        if (setChannels != imageChannels) {
            return String.format(
                    Locale.ROOT,
                    "The reference set has %d channels but the image has %d; they must match.",
                    setChannels,
                    imageChannels);
        }
        return LinearChannels.refusal(components, imageChannels);
    }

    /**
     * Adds the entry.
     *
     * @param project the project the image is in
     * @param imageData the source image
     * @param references reference set name (in the project) or path
     * @param options the unmixing options (normalization, name, z, t, copyAnnotations, trigger,
     *     referencesSha256; the rest is recorded but has no effect here), plus {@link #OPTION_COMPARE};
     *     without {@code name} the entry is named {@link LinearChannels#DEFAULT_NAME}
     * @param engine solves the comparison sample; null for the Python processes
     * @param status receives progress lines; may be null
     */
    public static Created create(
            Project<BufferedImage> project,
            ImageData<BufferedImage> imageData,
            String references,
            Map<String, ?> options,
            UnmixImageJob.Engine engine,
            Consumer<String> status)
            throws IOException {
        if (project == null) {
            throw new IllegalArgumentException(UnmixingPaths.NEEDS_PROJECT);
        }
        Map<String, Object> o = new LinkedHashMap<>(options == null ? Map.of() : options);
        boolean compare = !Boolean.FALSE.equals(asBoolean(o.remove(OPTION_COMPARE)));
        if (!o.containsKey("name")) {
            o.put("name", LinearChannels.DEFAULT_NAME);
        }
        UnmixingSettings settings = UnmixingSettings.fromOptions(o);
        UnmixingPaths paths = UnmixingPaths.forProject(project);
        ReferenceSet refs = ReferenceSet.read(paths.resolveReferences(references));
        if (!settings.referencesSha256().isEmpty()
                && !settings.referencesSha256().equals(refs.sha256())) {
            throw new IllegalArgumentException(String.format(
                    Locale.ROOT,
                    "The reference set %s has changed since this script was made: its SHA-256 is now %s..., the "
                            + "script expects %s.... Remove referencesSha256 from the options to use the current values.",
                    refs.name(),
                    refs.sha256().substring(0, 12),
                    settings.referencesSha256().substring(0, 12)));
        }
        ProjectImageEntry<BufferedImage> source = project.getEntry(imageData);
        if (source == null) {
            throw new IllegalArgumentException(
                    "This image is not in the open project. Add it to the project first: the linear channels are a "
                            + "new entry of the same project.");
        }
        if (UnmixedEntry.isOutput(source)) {
            throw new IllegalArgumentException("This image was made by unmixing already ("
                    + source.getMetadata().get(UnmixedEntry.KEY_KIND) + "). Choose the spectral image it came from.");
        }
        ImageServer<BufferedImage> server = imageData.getServer();
        String why = refusal(refs.nComponents(), refs.nChannels(), server.nChannels());
        if (why != null) {
            throw new IllegalArgumentException(why);
        }
        InputCorrection corr = InputCorrection.forImage(
                imageData,
                source.getMetadata(),
                source.getImageName(),
                refs,
                settings.exposures(),
                settings.offsetValues(),
                settings.offsetClass());
        double[][] basis = basis(refs, corr);
        List<String> names = new ArrayList<>();
        for (int i = 0; i < refs.nComponents(); i++) {
            names.add(refs.displayName(i));
        }
        List<String> channelNames = server.getMetadata().getChannels().stream()
                .map(ImageChannel::getName)
                .toList();
        Map<String, Object> recorded = new LinkedHashMap<>();
        recorded.put("references", references);
        recorded.put("normalization", settings.normalization());
        recorded.put("name", settings.name());
        recorded.put("z", settings.z());
        recorded.put("t", settings.t());
        recorded.put("copyAnnotations", settings.copyAnnotations());
        if (!settings.referencesSha256().isEmpty()) {
            recorded.put("referencesSha256", settings.referencesSha256());
        }
        recorded.put(OPTION_COMPARE, compare);
        return ReferenceRuns.record(project, RunRecord.KIND_LINEAR_CHANNELS, settings.trigger(), recorded, run -> {
            Path copy = paths.runReferencesCopy(run.runId());
            Files.copy(refs.path(), copy, StandardCopyOption.REPLACE_EXISTING);
            run.record().setReferences(refs, paths);
            run.record().setComponentChecks(Identifiability.coneTest(refs));
            run.build().imageName = source.getImageName();
            run.build().imageEntryId = source.getID();
            var uris = server.getURIs();
            run.build().imageUri =
                    uris.isEmpty() ? null : uris.iterator().next().toString();
            run.build().z = settings.z();
            run.build().t = settings.t();

            run.build().inputs = corr.toRecord();
            for (String line : corr.logLines()) {
                run.event("%s", line);
            }
            LinearChannels.Weights weights =
                    LinearChannels.compute(names, channelNames, basis, settings.normalization(), corr.offset());
            run.event("Weights: %s", weights.toJson());

            // One pixel sample for the saturation estimate and the comparison; reading it starts no Python.
            ImageRegion plane =
                    ImageRegion.createInstance(0, 0, server.getWidth(), server.getHeight(), settings.z(), settings.t());
            RemixScore.Sample sample = null;
            String sampleError = null;
            try {
                sample = RemixScore.samplePixels(server, plane, null);
                run.build().sample = sample.description();
            } catch (IOException | RuntimeException e) {
                sampleError = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            SaturationCount count = sample != null
                    ? SaturationCount.forServer(server)
                    : SaturationCount.notMeasured(
                            server.nChannels(), "the pixel sample could not be read (" + sampleError + ")");
            if (sample != null) {
                count.countSample(sample.pixels());
            }
            SaturationCount.Report saturation =
                    count.reportSample(channelNames, sample == null ? null : sample.description());
            run.build().saturation = saturation.toRecord(source.getImageName());
            String saturationText = saturation.text(source.getImageName());
            run.event("%s", saturationText);
            if (saturation.anySaturated() && saturation.notMeasured() == null) {
                logger.warn("Linear channels: {}", saturationText);
            }

            LinearChannels.Check check = null;
            String checkError = null;
            if (compare) {
                note(status, "Comparing with the default solver on a sample...");
                try {
                    if (sample == null) {
                        throw new IOException("the pixel sample could not be read: " + sampleError);
                    }
                    check = compareOnSample(sample, basis, weights, settings, engine);
                    logger.info("Linear channels of {}: {}", source.getImageName(), check.text());
                } catch (IOException | RuntimeException e) {
                    checkError = e.getMessage() == null ? e.toString() : e.getMessage();
                    logger.warn(
                            "Linear channels of {}: not compared with the default solver: {}",
                            source.getImageName(),
                            checkError);
                }
            } else {
                checkError = "switched off (compare: false)";
            }

            note(status, "Adding the project entry...");
            String name = settings.outputName(
                    source.getImageName(), refs.name(), LocalDate.now().toString());
            ImageServer<BufferedImage> virtual = LinearChannels.buildServer(server, weights, name);
            Map<String, String> meta =
                    metadata(source, refs, paths, copy, run.runId(), settings, weights, check, checkError);
            meta.put(KEY_SATURATION, saturationText.replace("\n  ", " | "));
            ProjectImageEntry<BufferedImage> entry =
                    addEntry(project, source, imageData, virtual, name, meta, settings);

            Created created = new Created(entry, weights, check, checkError, run.runId(), saturation);
            Map<String, Object> linear = new LinkedHashMap<>();
            linear.put("about", LinearChannels.ABOUT);
            linear.put("entryId", entry.getID());
            linear.put("entryName", entry.getImageName());
            linear.put("weights", weights.toMap());
            linear.put("check", check != null ? check.toMap() : Map.of("error", checkError));
            run.build().linear = linear;
            run.build().result = created.summary();
            run.event("%s", created.summary());
            logger.info("{}", created.summary());
            return created;
        });
    }

    /**
     * The references as the solver receives them for this image: {@code [K][C]}, before
     * normalization, rescaled to the image's exposures when {@code corr} says so. Both the weights
     * and the comparison's solver use this one array.
     *
     * @param refs the reference set
     * @param corr the image's input correction
     * @return the references to fit with
     */
    static double[][] basis(ReferenceSet refs, InputCorrection corr) {
        double[][] r = corr.references();
        return r != null ? r : refs.values();
    }

    /** Solves the sample with the default solver and compares. */
    private static LinearChannels.Check compareOnSample(
            RemixScore.Sample sample,
            double[][] basis,
            LinearChannels.Weights weights,
            UnmixingSettings settings,
            UnmixImageJob.Engine engine)
            throws IOException {
        double[][] px = sample.pixels();
        if (px.length < 2) {
            throw new IOException("fewer than two sampled pixels have signal");
        }
        int c = px[0].length;
        int n = px.length;
        float[] chw = new float[c * n];
        for (int p = 0; p < n; p++) {
            for (int j = 0; j < c; j++) {
                chw[j * n + p] = (float) (px[p][j] - weights.offsets()[j]);
            }
        }
        UnmixImageJob.Engine solver =
                engine != null ? engine : new PoolEngine(ApposeUnmixingService.getInstance(), null);
        solver.start(1);
        TileUnmixer.Result r;
        try {
            r = solver.unmixer(basis, settings).unmix(chw, c, 1, n);
        } finally {
            solver.finish();
        }
        int k = weights.names().size();
        double[][] exact = new double[n][k];
        for (int p = 0; p < n; p++) {
            for (int i = 0; i < k; i++) {
                exact[p][i] = r.bands()[i][p];
            }
        }
        // The default solver saw float32 values, as in a run; the linear values use the same.
        double[][] asRun = new double[n][c];
        for (int p = 0; p < n; p++) {
            for (int j = 0; j < c; j++) {
                asRun[p][j] = (float) px[p][j];
            }
        }
        String solverName = r.stats().solverSummary();
        return LinearChannels.compare(weights, asRun, exact, sample.description(), solverName);
    }

    private static Map<String, String> metadata(
            ProjectImageEntry<BufferedImage> source,
            ReferenceSet refs,
            UnmixingPaths paths,
            Path copy,
            String runId,
            UnmixingSettings settings,
            LinearChannels.Weights weights,
            LinearChannels.Check check,
            String checkError) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(UnmixedEntry.KEY_KIND, LinearChannels.VALUE_KIND);
        m.put(LinearChannels.KEY_ABOUT, LinearChannels.ABOUT);
        m.put(UnmixedEntry.KEY_SOURCE_IMAGE, source.getImageName());
        m.put(UnmixedEntry.KEY_SOURCE_ID, source.getID());
        m.put(UnmixedEntry.KEY_REFERENCE_SET, refs.name());
        m.put(UnmixedEntry.KEY_REFERENCES, paths.relative(copy));
        m.put(UnmixedEntry.KEY_REFERENCES_SHA, refs.sha256());
        m.put(UnmixedEntry.KEY_RUN, runId);
        m.put(UnmixedEntry.KEY_NORMALIZATION, settings.normalization());
        m.put(LinearChannels.KEY_WEIGHTS, weights.toJson());
        m.put(LinearChannels.KEY_MADE, Instant.now().toString());
        m.put(
                LinearChannels.KEY_CHECK,
                check != null ? check.text() : "Not compared with the default solver: " + checkError);
        m.put(
                UnmixedEntry.KEY_UNMIXED_WITH,
                "weights computed by the extension from references for LUMIC (doi:"
                        + LumicCredits.DOI_URL.replace("https://doi.org/", "") + "); pixels by QuPath's channel "
                        + "transforms");
        return m;
    }

    private static ProjectImageEntry<BufferedImage> addEntry(
            Project<BufferedImage> project,
            ProjectImageEntry<BufferedImage> source,
            ImageData<BufferedImage> sourceData,
            ImageServer<BufferedImage> virtual,
            String name,
            Map<String, String> meta,
            UnmixingSettings settings)
            throws IOException {
        ProjectImageEntry<BufferedImage> entry = project.addImage(virtual.getBuilder());
        entry.getMetadata().putAll(source.getMetadata());
        entry.getMetadata().putAll(meta);
        entry.setImageName(UnmixedEntry.uniqueName(project, name, entry, meta.get(UnmixedEntry.KEY_RUN)));
        PathObjectHierarchy hierarchy = new PathObjectHierarchy();
        if (settings.copyAnnotations()) {
            // Same size and planes as the source, so the annotations need no shift.
            List<PathObject> copies = UnmixedEntry.annotationsFor(
                    sourceData.getHierarchy().getAnnotationObjects(),
                    ImageRegion.createInstance(0, 0, virtual.getWidth(), virtual.getHeight(), 0, 0),
                    false);
            if (!copies.isEmpty()) {
                hierarchy.addObjects(copies);
                hierarchy.resolveHierarchy();
            }
        }
        ImageData<BufferedImage> data = new ImageData<>(virtual, hierarchy, ImageData.ImageType.FLUORESCENCE);
        try {
            entry.saveImageData(data);
        } catch (IOException | RuntimeException e) {
            project.removeImage(entry, true);
            throw e;
        }
        try {
            entry.setThumbnail(qupath.lib.gui.commands.ProjectCommands.getThumbnailRGB(virtual));
        } catch (IOException | RuntimeException | LinkageError e) {
            logger.debug("No thumbnail for {}: {}", name, e.toString());
        }
        project.syncChanges();
        return entry;
    }

    private static Boolean asBoolean(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Boolean b) {
            return b;
        }
        String s = v.toString().strip().toLowerCase(Locale.ROOT);
        if (s.equals("true") || s.equals("false")) {
            return Boolean.valueOf(s);
        }
        throw new IllegalArgumentException("compare must be true or false, not " + v);
    }

    private static void note(Consumer<String> status, String text) {
        if (status != null) {
            status.accept(text);
        }
    }
}
