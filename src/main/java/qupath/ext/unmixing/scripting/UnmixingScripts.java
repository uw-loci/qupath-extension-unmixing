/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.scripting;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.unmixing.LumicCredits;
import qupath.ext.unmixing.analysis.BatchOutcome;
import qupath.ext.unmixing.analysis.LinearEntry;
import qupath.ext.unmixing.analysis.PoolEngine;
import qupath.ext.unmixing.analysis.ProjectScript;
import qupath.ext.unmixing.analysis.RemixScore;
import qupath.ext.unmixing.analysis.UnmixImageJob;
import qupath.ext.unmixing.analysis.UnmixOutcome;
import qupath.ext.unmixing.analysis.UnmixPreview;
import qupath.ext.unmixing.analysis.UnmixResult;
import qupath.ext.unmixing.analysis.UnmixedEntry;
import qupath.ext.unmixing.analysis.UnmixingSettings;
import qupath.ext.unmixing.check.Identifiability;
import qupath.ext.unmixing.check.ImageFacts;
import qupath.ext.unmixing.check.Preflight;
import qupath.ext.unmixing.check.PreflightReport;
import qupath.ext.unmixing.inputs.ImageExposures;
import qupath.ext.unmixing.inputs.InputCorrection;
import qupath.ext.unmixing.inputs.OffsetSpec;
import qupath.ext.unmixing.refs.ReferenceBuilders;
import qupath.ext.unmixing.refs.ReferenceDraft;
import qupath.ext.unmixing.refs.ReferenceRuns;
import qupath.ext.unmixing.refs.ScriptRunner;
import qupath.ext.unmixing.run.RunRecord;
import qupath.ext.unmixing.run.UnmixingPaths;
import qupath.ext.unmixing.service.ApposeUnmixingService;
import qupath.ext.unmixing.spectra.ReferenceSet;
import qupath.lib.images.ImageData;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.objects.PathObject;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;
import qupath.lib.regions.ImageRegion;
import qupath.lib.roi.interfaces.ROI;
import qupath.lib.scripting.QP;

/**
 * Scripting entry points of the Spectral Unmixing extension. Every dialog action goes through
 * these methods, so a dialog run and a script run share one code path.
 *
 * <pre>{@code
 * import qupath.ext.unmixing.scripting.UnmixingScripts
 * println UnmixingScripts.check(getProject(), null, 'my_refs.json').toText()
 * println UnmixingScripts.unmixImage(getCurrentImageData(), 'my_refs.json', [normalization: 'L1'])
 * println UnmixingScripts.linearChannels(getCurrentImageData(), 'my_refs.json', [:]).summary()
 * }</pre>
 *
 * <p>Option keys are listed in {@link UnmixingSettings}; an unknown key is an error.
 */
public final class UnmixingScripts {

    private static final Logger logger = LoggerFactory.getLogger(UnmixingScripts.class);

    private UnmixingScripts() {}

    /**
     * Runs the data check for project images against a reference set, without unmixing anything.
     *
     * @param project the project
     * @param imageNames image names to check, or null for every image that is not an unmixed output
     * @param references reference file: absolute, or relative to {@code <project>/unmixing/references/}
     *     or the project folder
     * @return the report; {@code report.toText()} gives the readable form
     * @throws IllegalArgumentException if a name in {@code imageNames} is not in the project
     */
    public static PreflightReport check(Project<BufferedImage> project, List<String> imageNames, String references) {
        return check(project, imageNames, references, UnmixingSettings.SOLVER_NNLS);
    }

    /**
     * Runs the data check for project images against a reference set and a solver, without unmixing
     * anything.
     *
     * @param solver "nnls" or "rl" (the {@code solver} option); the W8 text and the solver note
     *     depend on it
     * @see #check(Project, List, String)
     */
    public static PreflightReport check(
            Project<BufferedImage> project, List<String> imageNames, String references, String solver) {
        UnmixingPaths paths = UnmixingPaths.forProject(project);
        List<ProjectImageEntry<BufferedImage>> entries = selectEntries(project, imageNames);
        List<ImageFacts> facts = new ArrayList<>();
        Map<String, ImageExposures> exposures = new LinkedHashMap<>();
        for (ProjectImageEntry<BufferedImage> entry : entries) {
            facts.add(readFacts(entry, exposures));
        }
        Preflight.Options opts = new Preflight.Options("all", paths.freeBytes(), paths, exposures).withSolver(solver);
        Path refsPath = paths.resolveReferences(references);
        PreflightReport report;
        try {
            report = Preflight.check(facts, ReferenceSet.read(refsPath), opts);
        } catch (IOException e) {
            String why = e instanceof ReferenceSet.InvalidReferenceSetException
                    ? e.getMessage()
                    : "cannot open " + refsPath + " (" + e.getClass().getSimpleName() + ")";
            report = Preflight.checkUnreadableReferences(facts, references, why, opts);
        }
        logger.info("Data check of {} image(s) against {}:\n{}", facts.size(), references, report.toText());
        return report;
    }

    /**
     * Unmixes an image of the current project into a new entry with one channel per component
     * (plus a residual channel). With {@code region: 'annotations'} the selected area annotations
     * set the region. Sets up the Python environment first if needed.
     *
     * @param imageData the image; it must belong to the current project
     * @param references reference file: absolute, or relative to {@code <project>/unmixing/references/}
     *     or the project folder
     * @param options see {@link UnmixingSettings}; null for the defaults
     * @return what the run did; canceled and refused runs return, failed runs throw
     */
    public static UnmixOutcome unmixImage(ImageData<BufferedImage> imageData, String references, Map<String, ?> options)
            throws IOException {
        Project<BufferedImage> project = UnmixingPaths.requireProject(QP.getProject());
        return unmixEntry(
                project,
                entryOf(project, imageData),
                imageData,
                references,
                options,
                selectedAreaAnnotations(imageData));
    }

    /**
     * Adds a project entry of linear virtual channels: each component is a fixed weighted sum of
     * the image's channels (the pseudo-inverse of the references), computed by QuPath's own channel
     * transforms when the image is shown. No file is written, and the entry keeps working without
     * this extension. Linear and unconstrained: values can be negative, and they are not the
     * default solver's result. Refused when the set has more components than the image has
     * channels. Unless {@code compare: false}, a pixel sample is also unmixed with the default
     * solver and the fraction of negative values and Pearson r per component are reported.
     *
     * @param imageData the spectral image; it must belong to the current project
     * @param references reference set name or path, as for {@link #unmixImage}
     * @param options {@code normalization}, {@code name} (default
     *     {@code "{image} [linear, unconstrained: {refs}]"}), {@code z}, {@code t} (the plane the
     *     comparison samples), {@code copyAnnotations}, {@code referencesSha256}, {@code compare}
     *     (true); null for the defaults
     * @return the entry, the weights and the comparison; {@code summary()} gives it in words
     */
    public static LinearEntry.Created linearChannels(
            ImageData<BufferedImage> imageData, String references, Map<String, ?> options) throws IOException {
        Project<BufferedImage> project = UnmixingPaths.requireProject(QP.getProject());
        return LinearEntry.create(project, imageData, references, options, null, null);
    }

    /**
     * {@link #linearChannels} in a given project with progress lines (the dialog).
     *
     * @param status receives progress lines; may be null
     */
    public static LinearEntry.Created linearChannels(
            Project<BufferedImage> project,
            ImageData<BufferedImage> imageData,
            String references,
            Map<String, ?> options,
            java.util.function.Consumer<String> status)
            throws IOException {
        return LinearEntry.create(UnmixingPaths.requireProject(project), imageData, references, options, null, status);
    }

    /**
     * Unmixes one project entry (used by the dialog and by {@code rerun.groovy}).
     *
     * @param imageData the entry's image data, read by the caller (its hierarchy gives the annotations)
     * @param regionAnnotations area annotations for {@code region: 'annotations'}, or empty
     */
    public static UnmixOutcome unmixEntry(
            Project<BufferedImage> project,
            ProjectImageEntry<BufferedImage> entry,
            ImageData<BufferedImage> imageData,
            String references,
            Map<String, ?> options,
            Collection<PathObject> regionAnnotations)
            throws IOException {
        UnmixOutcome o = createJob(project, entry, imageData, references, options, regionAnnotations, null)
                .run()
                .images()
                .get(0);
        if ("failed".equals(o.status())) {
            throw new IOException("Unmixing " + o.imageName() + " failed: " + o.message());
        }
        return o;
    }

    /**
     * Unmixes project images, each into a new entry (or measurements), under one run ID with one
     * run record. The data check runs over all of them first; refused images and images that are
     * themselves unmixed outputs are skipped with the reason, and a failing image does not stop
     * the others. With {@code region: 'annotations'}, {@code regionClass} names the annotations.
     *
     * @param imageNames image names, or null for every image that is not an unmixed output
     * @return one outcome per image and the run's status ({@code complete}, {@code partial},
     *     {@code failed}, {@code canceled})
     * @throws IllegalArgumentException if a name is not in the project
     */
    public static BatchOutcome unmixProject(
            Project<BufferedImage> project, List<String> imageNames, String references, Map<String, ?> options)
            throws IOException {
        List<UnmixImageJob.Target> targets = new ArrayList<>();
        for (ProjectImageEntry<BufferedImage> e : selectEntries(project, imageNames)) {
            targets.add(new UnmixImageJob.Target(e, null, null));
        }
        return createJob(project, targets, references, options, null).run();
    }

    /**
     * The generated project script (Create script...): it runs {@link #check} and then {@link
     * #unmixProject} with these settings. Run it once with Run. The options carry the reference
     * file's SHA-256, so the script stops with a clear message if the set is changed later.
     *
     * @param imageNames images, in order
     * @param references reference file, as the dialog names it
     * @param options settings; {@code trigger} is set to {@code generated_script}
     */
    public static String projectScript(
            Project<BufferedImage> project, List<String> imageNames, String references, Map<String, ?> options)
            throws IOException {
        ReferenceSet refs = ReferenceSet.read(UnmixingPaths.forProject(project).resolveReferences(references));
        Map<String, Object> o = new LinkedHashMap<>(UnmixingSettings.fromOptions(options)
                .withTrigger(RunRecord.TRIGGER_GENERATED_SCRIPT)
                .with("referencesSha256", refs.sha256())
                .toOptions());
        return ProjectScript.render(
                "This script repeats these settings on " + imageNames.size() + " image"
                        + (imageNames.size() == 1 ? "" : "s") + ".",
                imageNames,
                references,
                refs.sha256(),
                o,
                LumicCredits.LUMIC_VERSION);
    }

    /**
     * Saves a generated script as {@code unmixing/scripts/unmix_project_<stamp>.groovy}.
     *
     * @return the file written
     */
    public static Path saveProjectScript(Project<BufferedImage> project, String script) throws IOException {
        UnmixingPaths paths = UnmixingPaths.forProject(project);
        java.nio.file.Files.createDirectories(paths.scripts());
        String stamp = UnmixingPaths.newRunId(
                java.time.LocalDateTime.now(), Integer.toHexString(script.hashCode() & 0xffffff));
        Path file = paths.projectScript(stamp);
        java.nio.file.Files.writeString(file, script, java.nio.charset.StandardCharsets.UTF_8);
        return file;
    }

    /**
     * Unmixes one area annotation and writes the mean abundance of each component, the relative
     * residual and the pixel counts as its measurements (no new image).
     *
     * @return the measurements written
     */
    public static Map<String, Number> unmixAnnotation(
            ImageData<BufferedImage> imageData, PathObject annotation, String references, Map<String, ?> options)
            throws IOException {
        Map<String, Object> opts = new LinkedHashMap<>(options == null ? Map.of() : options);
        opts.put("output", "measurements");
        opts.put("region", "annotations");
        Project<BufferedImage> project = UnmixingPaths.requireProject(QP.getProject());
        UnmixOutcome outcome =
                unmixEntry(project, entryOf(project, imageData), imageData, references, opts, List.of(annotation));
        if (!outcome.isComplete()) {
            throw new IOException(outcome.message());
        }
        Map<String, Number> out = new LinkedHashMap<>();
        var ml = annotation.getMeasurementList();
        for (String key : ml.getNames()) {
            if (key.startsWith(UnmixResult.PREFIX)) {
                out.put(key, ml.get(key));
            }
        }
        return out;
    }

    /**
     * A job the caller runs and can cancel, for the dialog; {@link #unmixEntry} runs one directly.
     *
     * @param engine where tiles are solved; null for the Python processes
     */
    public static UnmixImageJob createJob(
            Project<BufferedImage> project,
            ProjectImageEntry<BufferedImage> entry,
            ImageData<BufferedImage> imageData,
            String references,
            Map<String, ?> options,
            Collection<PathObject> regionAnnotations,
            UnmixImageJob.Engine engine)
            throws IOException {
        List<PathObject> region = regionAnnotations == null ? List.of() : new ArrayList<>(regionAnnotations);
        return createJob(
                project, List.of(new UnmixImageJob.Target(entry, imageData, region)), references, options, engine);
    }

    /**
     * A job over several images (project mode of the dialog).
     *
     * @param targets images in run order; a target without image data is read from its entry
     * @param engine where tiles are solved; null for the Python processes
     */
    public static UnmixImageJob createJob(
            Project<BufferedImage> project,
            List<UnmixImageJob.Target> targets,
            String references,
            Map<String, ?> options,
            UnmixImageJob.Engine engine)
            throws IOException {
        UnmixingSettings settings = UnmixingSettings.fromOptions(options);
        Path refsPath = UnmixingPaths.forProject(project).resolveReferences(references);
        ReferenceSet refs = ReferenceSet.read(refsPath);
        return new UnmixImageJob(
                project,
                targets,
                refs,
                settings,
                engine != null ? engine : new PoolEngine(ApposeUnmixingService.getInstance(), null));
    }

    /**
     * The data check for one open image, as the Unmix Images dialog shows it.
     *
     * @param project the project, or null for an image opened alone
     * @param entry the image's entry, or null
     * @param references reference file, resolved as in {@link #unmixImage}
     * @param planes "all" or "current"
     */
    public static PreflightReport checkImage(
            Project<BufferedImage> project,
            ProjectImageEntry<BufferedImage> entry,
            ImageData<BufferedImage> imageData,
            String references,
            String planes) {
        return checkImage(project, entry, imageData, references, planes, UnmixingSettings.SOLVER_NNLS);
    }

    /**
     * The data check for one open image and a solver, as the Unmix Images dialog shows it.
     *
     * @param solver "nnls" or "rl" (the {@code solver} option)
     * @see #checkImage(Project, ProjectImageEntry, ImageData, String, String)
     */
    public static PreflightReport checkImage(
            Project<BufferedImage> project,
            ProjectImageEntry<BufferedImage> entry,
            ImageData<BufferedImage> imageData,
            String references,
            String planes,
            String solver) {
        String name = entry != null
                ? entry.getImageName()
                : imageData.getServer().getMetadata().getName();
        ImageFacts facts;
        try {
            facts = ImageFacts.read(name, entry == null ? null : entry.getID(), imageData.getServer(), true);
        } catch (Exception e) {
            facts = ImageFacts.unreadable(name, entry == null ? null : entry.getID(), String.valueOf(e.getMessage()));
        }
        UnmixingPaths paths = project != null ? UnmixingPaths.forProject(project) : null;
        ImageExposures exposures =
                ImageExposures.resolve(imageData.getServer(), entry == null ? null : entry.getMetadata(), null);
        Preflight.Options opts = new Preflight.Options(
                        planes, paths == null ? -1 : paths.freeBytes(), paths, Map.of(name, exposures))
                .withSolver(solver);
        Path refsPath = paths != null
                ? paths.resolveReferences(references)
                : Path.of(references).toAbsolutePath();
        try {
            return Preflight.check(List.of(facts), ReferenceSet.read(refsPath), opts);
        } catch (IOException e) {
            String why = e instanceof ReferenceSet.InvalidReferenceSetException
                    ? e.getMessage()
                    : "cannot open " + refsPath + " (" + e.getClass().getSimpleName() + ")";
            return Preflight.checkUnreadableReferences(List.of(facts), references, why, opts);
        }
    }

    /**
     * Builds a reference set from annotations: the mean spectrum of each one (or of each class),
     * saved with LUMIC's writer.
     *
     * <pre>{@code
     * UnmixingScripts.referencesFromAnnotations(getCurrentImageData(), getSelectedObjects(), 'my_refs',
     *         [grouping: 'class', skipSaturated: true])
     * }</pre>
     *
     * @param name set name, saved as {@code <project>/unmixing/references/<name>.json}, or an
     *     absolute path ending in {@code .json}
     * @param options {@code grouping} ({@code auto} | {@code class} | {@code annotation} | {@code
     *     image}), {@code
     *     brighterHalf} (false), {@code skipSaturated} (true), {@code overwrite} (false), {@code withoutNames} (false: true leaves
     *     image names, file locations and annotation names out of the file); null for defaults
     * @return the path of the file written
     */
    public static String referencesFromAnnotations(
            ImageData<BufferedImage> imageData, Collection<PathObject> annotations, String name, Map<String, ?> options)
            throws IOException {
        List<PathObject> areas = new ArrayList<>();
        for (PathObject p : annotations == null ? List.<PathObject>of() : annotations) {
            if (p.isAnnotation() && p.getROI() != null && p.getROI().isArea()) {
                areas.add(p);
            }
        }
        return ReferenceBuilders.fromAnnotations(runner(), QP.getProject(), imageData, areas, name, options)
                .toString();
    }

    /**
     * Builds one reference set from annotations on several images, for example single-stain
     * control slides with one dye each. Each image is measured as the Reference Spectra window
     * measures it (one run record per image), and the components are saved together as one set
     * that lists every source image.
     *
     * <pre>{@code
     * UnmixingScripts.referencesFromImages(getProject(), ['DAPI.im3', 'CD8 540.im3', 'AF.im3'],
     *         'controls', [grouping: 'image'])
     * }</pre>
     *
     * @param project the project the images are in
     * @param images project image names, project entries or {@code ImageData}; every area
     *     annotation on each image is measured
     * @param name set name, as for {@link #referencesFromAnnotations}
     * @param options as for {@link #referencesFromAnnotations}, plus {@code grouping: 'image'}
     *     (one component per image, all its annotations pooled, named after the image)
     * @return the path of the file written
     */
    public static String referencesFromImages(
            Project<BufferedImage> project, List<?> images, String name, Map<String, ?> options) throws IOException {
        Map<Object, Collection<PathObject>> byImage = new LinkedHashMap<>();
        for (Object image : images == null ? List.of() : images) {
            byImage.put(image, null);
        }
        return referencesFromImages(project, byImage, name, options);
    }

    /**
     * As {@link #referencesFromImages(Project, List, String, Map)}, with the annotations to
     * measure given per image.
     *
     * <pre>{@code
     * def dapi = getProject().getImageList().find { it.getImageName() == 'DAPI.im3' }
     * def boxes = dapi.readHierarchy().getAnnotationObjects().findAll { it.getPathClass() == getPathClass('DAPI') }
     * UnmixingScripts.referencesFromImages(getProject(), [(dapi): boxes, 'CD8 540.im3': null], 'controls', null)
     * }</pre>
     *
     * @param imagesAndAnnotations keys: project image names, project entries or {@code ImageData};
     *     values: the annotations to measure on that image, or null for every area annotation on it
     */
    public static String referencesFromImages(
            Project<BufferedImage> project,
            Map<?, ? extends Collection<PathObject>> imagesAndAnnotations,
            String name,
            Map<String, ?> options)
            throws IOException {
        return ReferenceBuilders.fromImages(
                        runner(), project, imagesAndAnnotations, name, options, QP.getCurrentImageData())
                .toString();
    }

    /**
     * Builds a reference set from emission curves sampled by a detector, saved with LUMIC's writer.
     * Scripts never download: FPbase curves must be in the project's cache already.
     *
     * <pre>{@code
     * UnmixingScripts.referencesFromLibrary(['bundled:EGFP', 'bundled:mCherry'], 'profile:980_32ch',
     *         'egfp_mcherry', null, null)
     * }</pre>
     *
     * @param curves {@code bundled:<name>}, {@code fpbase:<id>} or {@code csv:<path>}
     * @param detector {@code profile:980_32ch}, {@code image} or {@code centers:<nm>,<nm>,...}
     * @param imageForDetector the image whose channel wavelengths {@code image} means; else null
     * @param options {@code overwrite} (false), {@code withoutNames} (false); null for defaults
     * @return the path of the file written
     */
    public static String referencesFromLibrary(
            List<String> curves,
            String detector,
            String name,
            ImageData<BufferedImage> imageForDetector,
            Map<String, ?> options)
            throws IOException {
        return ReferenceBuilders.fromLibrary(
                        runner(), QP.getProject(), curves, detector, name, imageForDetector, options)
                .toString();
    }

    /**
     * Finds reference spectra in the image itself: samples pixels, finds the most distinct ones
     * and refines them with MCR-ALS, then saves them with LUMIC's writer.
     *
     * @param regions area annotations to sample from; empty or null for the whole image
     * @param components how many spectra to find
     * @param options {@code name}, {@code names} (list), {@code samplePixels} (50000, at most
     *     200000), {@code npc} (4, 2-8), {@code noisePercent} (1.0), {@code maxIterations} (50),
     *     {@code tolPercent} (0.1), {@code mcrNorm} (L1), {@code seed} (0), {@code refine} (true),
     *     {@code z}, {@code t} (0), {@code overwrite} (false), {@code withoutNames} (false)
     * @return the path of the file written
     */
    public static String referencesFromCandidates(
            ImageData<BufferedImage> imageData, Collection<PathObject> regions, int components, Map<String, ?> options)
            throws IOException {
        return ReferenceBuilders.fromCandidates(runner(), QP.getProject(), imageData, regions, components, options)
                .toString();
    }

    /**
     * The exposure of each channel of an image, as a run would read it: the project entry's metadata
     * ({@link ImageExposures#KEY_METADATA}, entered with {@link #setImageExposures}) first, then the
     * file (Vectra/Nuance {@code .im3} records, or OME plane exposure times).
     *
     * <pre>{@code
     * def e = UnmixingScripts.imageExposures(getProject(), getCurrentImageData())
     * println e.ms() + ' from ' + e.source()
     * }</pre>
     *
     * @param project the project, or null for an image opened alone (then the entry's metadata is
     *     not read)
     * @return the exposures; {@code ms()} is null when unknown and {@code source()} says why
     */
    public static ImageExposures imageExposures(Project<BufferedImage> project, ImageData<BufferedImage> imageData) {
        ProjectImageEntry<BufferedImage> entry = project == null ? null : project.getEntry(imageData);
        return ImageExposures.resolve(imageData.getServer(), entry == null ? null : entry.getMetadata(), null);
    }

    /**
     * Records the exposure of each channel of a project image, for files that do not record them.
     * Runs and reference builds use these values ahead of the file's. The project is saved.
     *
     * <pre>{@code
     * UnmixingScripts.setImageExposures(getProject(), getProjectEntry(), [10, 10, 25, 25, 100])
     * }</pre>
     *
     * @param exposuresMs milliseconds per channel, in channel order; null removes the entry's values
     */
    public static void setImageExposures(
            Project<BufferedImage> project, ProjectImageEntry<BufferedImage> entry, List<? extends Number> exposuresMs)
            throws IOException {
        if (exposuresMs == null) {
            entry.getMetadata().remove(ImageExposures.KEY_METADATA);
        } else {
            int channels;
            try (ImageServer<BufferedImage> server = entry.getServerBuilder().build()) {
                channels = server.nChannels();
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("Cannot open " + entry.getImageName() + ": " + e.getMessage(), e);
            }
            double[] ms = ImageExposures.parseList(exposuresMs, channels, "exposures");
            entry.getMetadata().put(ImageExposures.KEY_METADATA, InputCorrection.joinExact(ms));
        }
        project.syncChanges();
        logger.info(
                "Exposures of {}: {}", entry.getImageName(), entry.getMetadata().get(ImageExposures.KEY_METADATA));
    }

    /**
     * The per-channel offset measured on an image: the median of each channel over the pixels inside
     * its area annotations of {@code backgroundClass}, as the {@code offsetClass} option measures it.
     *
     * <pre>{@code
     * println UnmixingScripts.measureOffset(getCurrentImageData(), 'Background')
     * }</pre>
     *
     * @return one value per channel
     * @throws IllegalArgumentException when the image has no area annotation of that class
     */
    public static double[] measureOffset(ImageData<BufferedImage> imageData, String backgroundClass)
            throws IOException {
        String name = imageData.getServer().getMetadata().getName();
        OffsetSpec.Resolved r = new OffsetSpec(null, backgroundClass).resolve(imageData, name);
        logger.info("Offset of {}: {} ({})", name, InputCorrection.join(r.values()), r.source());
        return r.values();
    }

    /**
     * Saves a copy of a reference set that records the exposures its components were measured at,
     * so runs can rescale them to each image's exposures. Use it for sets built before exposures
     * were recorded, or from images whose files do not record them. Fluorophore curves need none:
     * they are exposure-free and follow each image's per-channel exposures.
     *
     * <pre>{@code
     * UnmixingScripts.setReferenceExposures(getProject(), 'controls', ['CD8': cd8Ms, 'DAPI': dapiMs],
     *         'controls_with_exposures', null)
     * }</pre>
     *
     * @param references the set, resolved as in {@link #unmixImage}
     * @param exposuresMs one list of milliseconds per channel for every component, or a map from
     *     component name to its list; components missing from the map keep what they had
     * @param name the new set's name, as for {@link #referencesFromAnnotations}
     * @param options {@code overwrite} (false); null for defaults
     * @return the path of the file written
     */
    public static String setReferenceExposures(
            Project<BufferedImage> project, String references, Object exposuresMs, String name, Map<String, ?> options)
            throws IOException {
        UnmixingPaths paths = UnmixingPaths.forProject(project);
        ReferenceSet set = ReferenceSet.read(paths.resolveReferences(references));
        ReferenceDraft draft = ReferenceDraft.from(set);
        int c = set.nChannels();
        boolean any = false;
        for (ReferenceDraft.Component comp : draft.components()) {
            Object given = exposuresMs instanceof Map<?, ?> m ? m.get(comp.name()) : exposuresMs;
            if (given == null) {
                continue;
            }
            double[] ms = ImageExposures.parseList(given, c, "exposures for " + comp.name());
            comp.putProvenance(
                    ReferenceSet.KEY_EXPOSURES,
                    java.util.Arrays.stream(ms).boxed().toList());
            comp.putProvenance("exposure_source", "entered (UnmixingScripts.setReferenceExposures)");
            any = true;
        }
        if (exposuresMs instanceof Map<?, ?> m) {
            for (Object key : m.keySet()) {
                if (draft.components().stream().noneMatch(comp -> comp.name().equals(String.valueOf(key)))) {
                    throw new IllegalArgumentException("The set has no component named " + key + ".");
                }
            }
        }
        if (!any) {
            throw new IllegalArgumentException("No exposures given.");
        }
        boolean overwrite = options != null && Boolean.TRUE.equals(options.get("overwrite"));
        return ReferenceRuns.save(
                        project,
                        RunRecord.TRIGGER_SCRIPT,
                        runner(),
                        draft,
                        ReferenceBuilders.target(project, name),
                        overwrite,
                        false,
                        java.time.Clock.systemUTC())
                .path()
                .toString();
    }

    private static ScriptRunner runner() {
        return ScriptRunner.python(ApposeUnmixingService.getInstance());
    }

    /**
     * Unmixes one region of at most 1024 x 1024 pixels in memory and returns the abundances and
     * residual (Preview). No image is written; the project's run log gets a {@code preview} row
     * (image, region, reference set, settings, relative residual).
     *
     * @param project the project the reference name is resolved in
     * @param options as for {@link #unmixImage} (normalization, residual, nanPolicy; the rest is ignored)
     * @param box region in image pixels, or null for the annotation's bounds (or the image's center)
     * @param annotation area annotation whose pixels are kept (the rest of the box is 0), or null
     */
    public static UnmixPreview.Result preview(
            Project<BufferedImage> project,
            ImageData<BufferedImage> imageData,
            String references,
            Map<String, ?> options,
            ImageRegion box,
            PathObject annotation)
            throws IOException {
        return preview(project, imageData, references, options, box, annotation, null, null);
    }

    /**
     * {@link #preview} with a cancel check before each tile and tile progress, for the Preview
     * window. To stop a tile already running, restart the calling thread's Python process with
     * {@link ApposeUnmixingService#restartBusyFor}.
     */
    public static UnmixPreview.Result preview(
            Project<BufferedImage> project,
            ImageData<BufferedImage> imageData,
            String references,
            Map<String, ?> options,
            ImageRegion box,
            PathObject annotation,
            BooleanSupplier canceled,
            BiConsumer<Integer, Integer> progress)
            throws IOException {
        return preview(project, imageData, references, options, box, annotation, canceled, progress, null);
    }

    /**
     * {@link #preview} on a given engine.
     *
     * @param engine where tiles are solved; null for the Python processes
     */
    public static UnmixPreview.Result preview(
            Project<BufferedImage> project,
            ImageData<BufferedImage> imageData,
            String references,
            Map<String, ?> options,
            ImageRegion box,
            PathObject annotation,
            BooleanSupplier canceled,
            BiConsumer<Integer, Integer> progress,
            UnmixImageJob.Engine engine)
            throws IOException {
        UnmixingSettings settings = UnmixingSettings.fromOptions(options);
        Path refsPath = UnmixingPaths.forProject(project).resolveReferences(references);
        ReferenceSet refs = ReferenceSet.read(refsPath);
        ImageServer<BufferedImage> server = imageData.getServer();
        ROI roi = annotation == null ? null : annotation.getROI();
        if (roi != null && !roi.isArea()) {
            throw new IllegalArgumentException("Preview needs an area annotation.");
        }
        ImageRegion region = box;
        if (region == null) {
            region = roi != null
                    ? UnmixPreview.boxFor(roi, server.getWidth(), server.getHeight())
                    : UnmixPreview.centered(
                            0, 0, server.getWidth(), server.getHeight(), server.getWidth(), server.getHeight(), 0, 0);
        }
        ProjectImageEntry<BufferedImage> entry = project.getEntry(imageData);
        String name =
                entry != null ? entry.getImageName() : server.getMetadata().getName();
        String regionText = roi != null ? "annotation " + annotation.getDisplayedName() + "," : "region";
        ImageRegion area = region;
        Map<String, Object> recorded = new LinkedHashMap<>();
        recorded.put("normalization", settings.normalization());
        recorded.put("residual", settings.residual());
        recorded.put("nanPolicy", settings.nanPolicy());
        if (settings.richardsonLucy()) {
            recorded.put("solver", settings.solver());
            recorded.put("rlIterations", settings.rlIterations());
            recorded.put("rlTolerance", settings.rlTolerance());
        }
        recorded.put("references", references);
        Map<String, Object> given = settings.toOptions();
        for (String key : List.of("exposures", "offset", "offsetClass")) {
            if (given.containsKey(key)) {
                recorded.put(key, given.get(key));
            }
        }
        return ReferenceRuns.record(project, RunRecord.KIND_PREVIEW, settings.trigger(), recorded, run -> {
            InputCorrection corr = InputCorrection.forImage(
                    imageData,
                    entry == null ? null : entry.getMetadata(),
                    name,
                    refs,
                    settings.exposures(),
                    settings.offsetValues(),
                    settings.offsetClass());
            run.build().inputs = corr.toRecord();
            corr.logLines().forEach(line -> logger.info("Preview of {}: {}", name, line));
            run.record().setReferences(refs, UnmixingPaths.forProject(project));
            run.record().setComponentChecks(Identifiability.coneTest(refs));
            run.build().imageName = name;
            run.build().imageEntryId = entry == null ? null : entry.getID();
            var uris = server.getURIs();
            run.build().imageUri =
                    uris.isEmpty() ? null : uris.iterator().next().toString();
            run.build().z = area.getZ();
            run.build().t = area.getT();
            if (annotation != null) {
                ReferenceRuns.regions(run, List.of(annotation));
            }
            run.build().sample = String.format(
                    java.util.Locale.ROOT,
                    "box x %d y %d, %d x %d pixels (nothing written)",
                    area.getX(),
                    area.getY(),
                    area.getWidth(),
                    area.getHeight());
            UnmixImageJob.Engine solver =
                    engine != null ? engine : new PoolEngine(ApposeUnmixingService.getInstance(), null);
            solver.start(1);
            UnmixPreview.Result r = UnmixPreview.compute(
                    server,
                    name,
                    refs,
                    settings,
                    area,
                    roi == null ? null : roi.getShape(),
                    regionText,
                    corr.wrap(solver.unmixer(corr.references(), settings)),
                    canceled,
                    progress);
            double rel = r.stats().relativeResidual();
            run.build().result = String.format(
                    java.util.Locale.ROOT,
                    "relative residual %s, %d unresolved pixels",
                    Double.isFinite(rel) ? String.format(java.util.Locale.ROOT, "%.4g", rel) : "n/a",
                    r.stats().nanPixels());
            if (r.stats().rl().used()) {
                run.build().result += "; " + r.stats().rl().describe(settings.rlIterations(), settings.rlStopText());
            }
            if (r.saturation() != null) {
                run.build().saturation = r.saturation().toRecord(name);
                if (run.build().saturation.warning != null) {
                    logger.warn("Preview of {}: {}", name, run.build().saturation.warning);
                }
            }
            if (canceled != null && canceled.getAsBoolean()) {
                throw new java.util.concurrent.CancellationException("Preview stopped.");
            }
            try {
                RemixScore.Sample sample = RemixScore.samplePixels(server, area, roi == null ? null : roi.getShape());
                RemixScore score = solver.remixScore(
                        corr.subtractOffset(sample.pixels()),
                        corr.references(),
                        r.names().subList(0, refs.nComponents()),
                        settings);
                if (score == null) {
                    run.build().remixScore = RemixScore.notComputed("this solver does not compute it");
                    return r.withRemix(null, "this solver does not compute it");
                }
                score = score.withSample(sample.description());
                run.build().remixScore = score.toRecord();
                logger.info("Preview of {}: {}", name, score.text());
                return r.withRemix(score, null);
            } catch (IOException | RuntimeException e) {
                if (canceled != null && canceled.getAsBoolean()) {
                    throw new java.util.concurrent.CancellationException("Preview stopped.");
                }
                String why = e.getMessage() == null ? e.toString() : e.getMessage();
                logger.warn("Preview of {}: re-mix score not computed: {}", name, why);
                run.build().remixScore = RemixScore.notComputed(why);
                return r.withRemix(null, why);
            }
        });
    }

    /** @return the image's entry in the project */
    private static ProjectImageEntry<BufferedImage> entryOf(
            Project<BufferedImage> project, ImageData<BufferedImage> imageData) {
        ProjectImageEntry<BufferedImage> entry = project.getEntry(imageData);
        if (entry == null) {
            throw new IllegalArgumentException(
                    "This image is not in the open project. Add it to the project first: unmixing records each "
                            + "image by its project entry.");
        }
        return entry;
    }

    /** @return the selected annotations with an area, in selection order */
    public static List<PathObject> selectedAreaAnnotations(ImageData<BufferedImage> imageData) {
        List<PathObject> out = new ArrayList<>();
        for (PathObject p : imageData.getHierarchy().getSelectionModel().getSelectedObjects()) {
            if (p.isAnnotation() && p.getROI() != null && p.getROI().isArea()) {
                out.add(p);
            }
        }
        return out;
    }

    /** Facts for one entry; an image that cannot be opened becomes an E5 row, not an exception. */
    static ImageFacts readFacts(ProjectImageEntry<BufferedImage> entry, Map<String, ImageExposures> exposures) {
        String name = entry.getImageName();
        try (ImageServer<BufferedImage> server = entry.getServerBuilder().build()) {
            ImageFacts f = ImageFacts.read(name, entry.getID(), server, true);
            exposures.put(name, ImageExposures.resolve(server, entry.getMetadata(), null));
            if (UnmixedEntry.isOutput(entry)) {
                f = f.withUnmixedBy("an unmixed image made by this extension in run "
                        + entry.getMetadata().get(UnmixedEntry.KEY_RUN));
            }
            return f;
        } catch (Exception e) {
            return ImageFacts.unreadable(name, entry.getID(), e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    /** The named entries, or with null every entry that is not itself an unmixed output. */
    private static List<ProjectImageEntry<BufferedImage>> selectEntries(
            Project<BufferedImage> project, List<String> imageNames) {
        List<ProjectImageEntry<BufferedImage>> all = project.getImageList();
        if (imageNames == null) {
            return all.stream().filter(e -> !UnmixedEntry.isOutput(e)).toList();
        }
        Set<String> wanted = new LinkedHashSet<>(imageNames);
        List<ProjectImageEntry<BufferedImage>> out = new ArrayList<>();
        for (ProjectImageEntry<BufferedImage> e : all) {
            if (wanted.remove(e.getImageName())) {
                out.add(e);
            }
        }
        if (!wanted.isEmpty()) {
            throw new IllegalArgumentException("Not in the project: " + String.join(", ", wanted));
        }
        return out;
    }
}
