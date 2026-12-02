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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.unmixing.check.ImageFacts;
import qupath.ext.unmixing.check.Preflight;
import qupath.ext.unmixing.check.PreflightReport;
import qupath.ext.unmixing.run.UnmixingPaths;
import qupath.ext.unmixing.spectra.ReferenceSet;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;

/**
 * Scripting entry points of the Spectral Unmixing extension. Every dialog action goes through
 * these methods, so a dialog run and a script run share one code path.
 *
 * <pre>{@code
 * def report = qupath.ext.unmixing.scripting.UnmixingScripts.check(getProject(), null, 'my_refs.json')
 * println report.toText()
 * }</pre>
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
