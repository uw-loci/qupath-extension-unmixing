/*
 * Copyright 2026 Mike Nelson and contributors.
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.unmixing.analysis.PoolEngine;
import qupath.ext.unmixing.analysis.UnmixImageJob;
import qupath.ext.unmixing.analysis.UnmixOutcome;
import qupath.ext.unmixing.analysis.UnmixResult;
import qupath.ext.unmixing.analysis.UnmixingSettings;
import qupath.ext.unmixing.check.ImageFacts;
import qupath.ext.unmixing.check.Preflight;
import qupath.ext.unmixing.check.PreflightReport;
import qupath.ext.unmixing.run.UnmixingPaths;
import qupath.ext.unmixing.service.ApposeUnmixingService;
import qupath.ext.unmixing.spectra.ReferenceSet;
import qupath.lib.images.ImageData;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.objects.PathObject;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;
import qupath.lib.scripting.QP;

/**
 * Scripting entry points of the Spectral Unmixing extension. Every dialog action goes through
 * these methods, so a dialog run and a script run share one code path.
 *
 * <pre>{@code
 * import qupath.ext.unmixing.scripting.UnmixingScripts
 * println UnmixingScripts.check(getProject(), null, 'my_refs.json').toText()
 * println UnmixingScripts.unmixImage(getCurrentImageData(), 'my_refs.json', [normalization: 'L1'])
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
     * @param imageNames image names to check, or null for every image
     * @param references reference file: absolute, or relative to {@code <project>/unmixing/references/}
     *     or the project folder
     * @return the report; {@code report.toText()} gives the readable form
     * @throws IllegalArgumentException if a name in {@code imageNames} is not in the project
     */
    public static PreflightReport check(Project<BufferedImage> project, List<String> imageNames, String references) {
        UnmixingPaths paths = UnmixingPaths.forProject(project);
        List<ProjectImageEntry<BufferedImage>> entries = selectEntries(project, imageNames);
        List<ImageFacts> facts = new ArrayList<>();
        for (ProjectImageEntry<BufferedImage> entry : entries) {
            facts.add(readFacts(entry));
        }
        Preflight.Options opts = new Preflight.Options("all", paths.freeBytes(), paths);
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
     * @param imageData the image; it must belong to the current project, or be a local file
     * @param references reference file: absolute, or relative to {@code <project>/unmixing/references/}
     *     or the project folder
     * @param options see {@link UnmixingSettings}; null for the defaults
     * @return what the run did; canceled and refused runs return, failed runs throw
     */
    public static UnmixOutcome unmixImage(ImageData<BufferedImage> imageData, String references, Map<String, ?> options)
            throws IOException {
        Project<BufferedImage> project = QP.getProject();
        ProjectImageEntry<BufferedImage> entry = project == null ? null : project.getEntry(imageData);
        if (entry == null) {
            project = null;
        }
        return unmixEntry(project, entry, imageData, references, options, selectedAreaAnnotations(imageData));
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
        return createJob(project, entry, imageData, references, options, regionAnnotations, null)
                .run();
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
        Project<BufferedImage> project = QP.getProject();
        ProjectImageEntry<BufferedImage> entry = project == null ? null : project.getEntry(imageData);
        UnmixOutcome outcome =
                unmixEntry(entry == null ? null : project, entry, imageData, references, opts, List.of(annotation));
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
        UnmixingSettings settings = UnmixingSettings.fromOptions(options);
        Path refsPath = project != null
                ? UnmixingPaths.forProject(project).resolveReferences(references)
                : Path.of(references).toAbsolutePath();
        ReferenceSet refs = ReferenceSet.read(refsPath);
        List<PathObject> region = "annotations".equals(settings.region())
                ? new ArrayList<>(regionAnnotations == null ? List.of() : regionAnnotations)
                : List.of();
        return new UnmixImageJob(
                project,
                entry,
                imageData,
                refs,
                settings,
                region,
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
        Preflight.Options opts = new Preflight.Options(planes, paths == null ? -1 : paths.freeBytes(), paths);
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
    static ImageFacts readFacts(ProjectImageEntry<BufferedImage> entry) {
        String name = entry.getImageName();
        try (ImageServer<BufferedImage> server = entry.getServerBuilder().build()) {
            return ImageFacts.read(name, entry.getID(), server, true);
        } catch (Exception e) {
            return ImageFacts.unreadable(name, entry.getID(), e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    private static List<ProjectImageEntry<BufferedImage>> selectEntries(
            Project<BufferedImage> project, List<String> imageNames) {
        List<ProjectImageEntry<BufferedImage>> all = project.getImageList();
        if (imageNames == null) {
            return all;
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
