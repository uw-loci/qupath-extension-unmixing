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

import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.lib.images.ImageData;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.servers.ImageServers;
import qupath.lib.objects.PathObject;
import qupath.lib.objects.PathObjectTools;
import qupath.lib.objects.hierarchy.PathObjectHierarchy;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;
import qupath.lib.regions.ImagePlane;
import qupath.lib.regions.ImageRegion;

/**
 * The project entry an unmixing run adds: abundance channels written to an OME-TIFF, metadata
 * that leads back to the source entry and the reference set, and the source's annotations.
 */
public final class UnmixedEntry {

    private static final Logger logger = LoggerFactory.getLogger(UnmixedEntry.class);

    /** Marks an output entry; such entries are not unmixed again. */
    public static final String KEY_KIND = "Unmixing kind";

    public static final String VALUE_KIND = "Abundance channels";
    public static final String KEY_SOURCE_IMAGE = "Unmixing source image";
    public static final String KEY_SOURCE_ID = "Unmixing source entry ID";
    public static final String KEY_REFERENCE_SET = "Unmixing reference set";
    public static final String KEY_REFERENCES = "Unmixing references";
    public static final String KEY_REFERENCES_SHA = "Unmixing references SHA-256";
    public static final String KEY_RUN = "Unmixing run";
    public static final String KEY_LUMIC = "Unmixing LUMIC";
    public static final String KEY_NORMALIZATION = "Unmixing normalization";
    public static final String KEY_RESIDUAL = "Unmixing residual";
    public static final String KEY_REGION = "Unmixing region";
    public static final String KEY_UNMIXED_WITH = "Unmixed with";
    /**
     * Components whose reference matches a nonnegative mix of the others (cone distance below
     * {@link qupath.ext.unmixing.check.Identifiability#MATCHES_MIX_BELOW}), with that mix; absent
     * when there are none.
     */
    public static final String KEY_NOT_SEPARABLE = "Unmixing components matching a mix";
    /** SHA-256 of everything that determines the output ({@link RunFingerprint}). */
    public static final String KEY_FINGERPRINT = "Unmixing fingerprint";
    /** The fingerprint's parts ({@link RunFingerprint#partsText()}). */
    public static final String KEY_FINGERPRINT_PARTS = "Unmixing fingerprint parts";

    private UnmixedEntry() {}

    /**
     * Result of {@link #addOrRefresh}.
     *
     * @param entry the output entry
     * @param refreshed true when an earlier output entry with the same fingerprint was updated
     * @param supersededFile the file the refreshed entry pointed to before, or null
     * @param annotationsCopied annotations added to the output's hierarchy
     * @param decision what was done and why, for the run record
     * @param earlier the earlier output entry compared with (refreshed, or left alone), or null
     */
    public record Added(
            ProjectImageEntry<BufferedImage> entry,
            boolean refreshed,
            Path supersededFile,
            int annotationsCopied,
            String decision,
            ProjectImageEntry<BufferedImage> earlier) {}

    /** @return true for an entry this extension made (abundance file or linear channels) */
    public static boolean isOutput(ProjectImageEntry<?> entry) {
        if (entry == null) {
            return false;
        }
        String kind = entry.getMetadata().get(KEY_KIND);
        return VALUE_KIND.equals(kind) || LinearChannels.VALUE_KIND.equals(kind);
    }

    /** @return the output entries made from this source with this reference set name, oldest run first */
    public static List<ProjectImageEntry<BufferedImage>> findExisting(
            Project<BufferedImage> project, String sourceEntryId, String referenceSet) {
        List<ProjectImageEntry<BufferedImage>> out = new ArrayList<>();
        for (ProjectImageEntry<BufferedImage> e : project.getImageList()) {
            Map<String, String> m = e.getMetadata();
            if (VALUE_KIND.equals(m.get(KEY_KIND))
                    && sourceEntryId.equals(m.get(KEY_SOURCE_ID))
                    && referenceSet.equals(m.get(KEY_REFERENCE_SET))) {
                out.add(e);
            }
        }
        out.sort(java.util.Comparator.comparing(
                e -> String.valueOf(e.getMetadata().get(KEY_RUN))));
        return out;
    }

    /**
     * Adds the written file as an entry, or, with {@code update}, points an earlier output entry
     * of the same source and reference set name whose fingerprint equals the new one at it
     * (nothing that affects the pixels changed, so that entry's objects stay valid). When no
     * earlier entry has the same fingerprint, a new entry is added and the earlier ones are left
     * alone. A name another entry already has gets {@code (run <runId>)} added. Then annotations
     * and metadata are copied.
     *
     * @param project the project
     * @param source the source entry
     * @param annotations annotations to copy, already in output coordinates ({@link #annotationsFor})
     * @param file the written OME-TIFF
     * @param name the new entry's name
     * @param metadata keys to set (source metadata is copied first); holds {@link #KEY_FINGERPRINT},
     *     {@link #KEY_FINGERPRINT_PARTS} and {@link #KEY_RUN}
     * @param update refresh an earlier output entry with the same fingerprint
     */
    public static Added addOrRefresh(
            Project<BufferedImage> project,
            ProjectImageEntry<BufferedImage> source,
            List<PathObject> annotations,
            Path file,
            String name,
            Map<String, String> metadata,
            boolean update)
            throws IOException {
        String fingerprint = metadata.get(KEY_FINGERPRINT);
        List<ProjectImageEntry<BufferedImage>> earlierOnes =
                findExisting(project, source.getID(), metadata.get(KEY_REFERENCE_SET));
        ProjectImageEntry<BufferedImage> existing = null;
        if (update && fingerprint != null) {
            for (ProjectImageEntry<BufferedImage> e : earlierOnes) {
                if (fingerprint.equals(e.getMetadata().get(KEY_FINGERPRINT))) {
                    existing = e;
                }
            }
        }
        ProjectImageEntry<BufferedImage> latest =
                earlierOnes.isEmpty() ? null : earlierOnes.get(earlierOnes.size() - 1);
        String decision;
        if (existing != null) {
            decision = "refreshed entry " + existing.getID() + " in place, its objects kept: same fingerprint "
                    + "(source pixels, region, references, settings and versions unchanged)";
        } else if (latest == null) {
            decision = "added a new entry";
        } else if (!update) {
            decision = "added a new entry beside entry " + latest.getID() + " (existing: add)";
        } else {
            RunFingerprint now = RunFingerprint.of(RunFingerprint.parseParts(metadata.get(KEY_FINGERPRINT_PARTS)));
            List<String> why = now.differencesFrom(
                    RunFingerprint.parseParts(latest.getMetadata().get(KEY_FINGERPRINT_PARTS)));
            decision = "added a new entry; entry " + latest.getID() + " was left unchanged because "
                    + String.join("; ", why);
        }
        ImageServer<BufferedImage> server;
        try {
            server = openWritten(file);
        } catch (Exception e) {
            throw new IOException("Cannot open the written image " + file + ": " + e.getMessage(), e);
        }
        try {
            ProjectImageEntry<BufferedImage> entry;
            ImageData<BufferedImage> data;
            Path superseded = null;
            EntryState before = null;
            if (existing != null) {
                entry = existing;
                before = EntryState.keep(existing, metadata.get(KEY_RUN));
                ImageData<BufferedImage> old = existing.readImageData();
                superseded = filePath(old.getServer());
                data = new ImageData<>(server, old.getHierarchy(), ImageData.ImageType.FLUORESCENCE);
                closeQuietly(old.getServer());
            } else {
                entry = project.addImage(server.getBuilder());
                data = new ImageData<>(server, new PathObjectHierarchy(), ImageData.ImageType.FLUORESCENCE);
                if (source != null) {
                    entry.getMetadata().putAll(source.getMetadata());
                }
            }
            int copied;
            try {
                entry.setImageName(uniqueName(project, name, entry, metadata.get(KEY_RUN)));
                copied = addMissing(data.getHierarchy(), annotations);
                entry.getMetadata().putAll(metadata);
                entry.saveImageData(data);
                try {
                    entry.setThumbnail(qupath.lib.gui.commands.ProjectCommands.getThumbnailRGB(server));
                } catch (IOException | RuntimeException | LinkageError e) {
                    logger.debug("No thumbnail for {}: {}", name, e.toString());
                }
                project.syncChanges();
            } catch (IOException | RuntimeException e) {
                if (before == null) {
                    project.removeImage(entry, true);
                } else {
                    before.restore(project);
                }
                throw e;
            } finally {
                if (before != null) {
                    before.discard();
                }
            }
            logger.info(
                    "Entry '{}': {} ({} annotations copied){}",
                    entry.getImageName(),
                    decision,
                    copied,
                    superseded == null ? "" : "; earlier file kept: " + superseded);
            return new Added(
                    entry, existing != null, superseded, copied, decision, existing != null ? existing : latest);
        } finally {
            closeQuietly(server);
        }
    }

    /**
     * Opens an OME-TIFF this extension wrote, with Bio-Formats only. Letting QuPath try every
     * reader makes OpenSlide log errors on 32-bit float files ("can not handle images with 32-bit
     * samples") although Bio-Formats then opens them.
     */
    public static ImageServer<BufferedImage> openWritten(Path file) throws IOException {
        try {
            return ImageServers.buildServer(file.toUri(), "--classname", "BioFormatsServerBuilder");
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    /**
     * Copies of the source annotations that belong in the output image, shifted to its
     * coordinates. IDs and measurements are kept, so scripts can match regions across the two
     * entries; child detections are not copied.
     *
     * @param sourceAnnotations the source image's annotations
     * @param bounds the part of the source the output covers
     * @param singlePlane the output holds only the plane of {@code bounds}
     */
    public static List<PathObject> annotationsFor(
            Collection<PathObject> sourceAnnotations, ImageRegion bounds, boolean singlePlane) {
        AffineTransform shift = AffineTransform.getTranslateInstance(-bounds.getX(), -bounds.getY());
        boolean whole = bounds.getX() == 0 && bounds.getY() == 0;
        List<PathObject> out = new ArrayList<>();
        for (PathObject a : sourceAnnotations) {
            var roi = a.getROI();
            if (!a.isAnnotation() || roi == null) {
                continue;
            }
            if (singlePlane && (roi.getZ() != bounds.getZ() || roi.getT() != bounds.getT())) {
                continue;
            }
            if (roi.getBoundsX() < bounds.getX()
                    || roi.getBoundsY() < bounds.getY()
                    || roi.getBoundsX() + roi.getBoundsWidth() > bounds.getX() + bounds.getWidth()
                    || roi.getBoundsY() + roi.getBoundsHeight() > bounds.getY() + bounds.getHeight()) {
                continue;
            }
            PathObject copy = PathObjectTools.transformObject(a, whole ? null : shift, true, false);
            if (singlePlane && (roi.getZ() != 0 || roi.getT() != 0)) {
                copy = PathObjectTools.updatePlane(copy, ImagePlane.getDefaultPlane(), true, false);
            }
            out.add(copy);
        }
        return out;
    }

    /** @return {@code name}, or {@code name (run <runId>)} when another entry has that name */
    static String uniqueName(
            Project<BufferedImage> project, String name, ProjectImageEntry<BufferedImage> self, String runId) {
        boolean taken = project.getImageList().stream()
                .anyMatch(e -> e != self && !e.getID().equals(self.getID()) && name.equals(e.getImageName()));
        if (!taken || runId == null) {
            return name;
        }
        return name + " (run " + runId + ")";
    }

    private static int addMissing(PathObjectHierarchy hierarchy, List<PathObject> annotations) {
        if (annotations == null || annotations.isEmpty()) {
            return 0;
        }
        Set<UUID> present = new HashSet<>();
        for (PathObject p : hierarchy.getAnnotationObjects()) {
            present.add(p.getID());
        }
        List<PathObject> toAdd = new ArrayList<>();
        for (PathObject a : annotations) {
            if (present.add(a.getID())) {
                toAdd.add(a);
            }
        }
        if (!toAdd.isEmpty()) {
            hierarchy.addObjects(toAdd);
            hierarchy.resolveHierarchy();
        }
        return toAdd.size();
    }

    private static void closeQuietly(ImageServer<?> server) {
        try {
            server.close();
        } catch (Exception e) {
            logger.debug("Closing {} failed: {}", server.getPath(), e.toString());
        }
    }

    /**
     * What an existing entry had before a refresh: its name, metadata, image and saved files. A
     * failed refresh puts all of it back, so the entry still opens its earlier result.
     */
    private static final class EntryState {

        private static final List<String> FILES =
                List.of("data.qpdata", "summary.json", "server.json", "thumbnail.jpg");

        private final ProjectImageEntry<BufferedImage> entry;
        private final String name;
        private final Map<String, String> metadata;
        private final List<URI> uris;
        private final Path folder;
        private final String suffix;

        private EntryState(ProjectImageEntry<BufferedImage> entry, String suffix) throws IOException {
            this.entry = entry;
            this.name = entry.getImageName();
            this.metadata = new LinkedHashMap<>(entry.getMetadata());
            this.uris = List.copyOf(entry.getURIs());
            this.folder = entry.getEntryPath();
            this.suffix = suffix;
        }

        /**
         * Records the entry's state and copies its saved files beside themselves.
         *
         * @param entry the entry about to be refreshed
         * @param run the run ID, used in the copies' names
         * @throws IOException if a copy cannot be written; nothing has changed then
         */
        static EntryState keep(ProjectImageEntry<BufferedImage> entry, String run) throws IOException {
            EntryState state = new EntryState(entry, ".before-" + (run == null ? "refresh" : run));
            try {
                for (String file : FILES) {
                    Path p = state.folder.resolve(file);
                    if (Files.isRegularFile(p)) {
                        Files.copy(p, state.copyOf(file), StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            } catch (IOException | RuntimeException e) {
                state.discard();
                throw e;
            }
            return state;
        }

        private Path copyOf(String file) {
            return folder.resolve(file + suffix);
        }

        /** Puts the name, metadata, image and saved files back; a step that fails is logged. */
        void restore(Project<BufferedImage> project) {
            entry.getMetadata().clear();
            entry.getMetadata().putAll(metadata);
            entry.setImageName(name);
            try {
                List<URI> now = List.copyOf(entry.getURIs());
                if (!now.equals(uris) && now.size() == uris.size()) {
                    Map<URI, URI> back = new LinkedHashMap<>();
                    for (int i = 0; i < now.size(); i++) {
                        back.put(now.get(i), uris.get(i));
                    }
                    entry.updateURIs(back);
                }
            } catch (IOException | RuntimeException e) {
                logger.error("Could not point entry '{}' back at {}: {}", name, uris, e.toString(), e);
            }
            for (String file : FILES) {
                Path p = folder.resolve(file);
                Path copy = copyOf(file);
                try {
                    if (Files.isRegularFile(copy)) {
                        Files.move(copy, p, StandardCopyOption.REPLACE_EXISTING);
                    } else {
                        Files.deleteIfExists(p);
                    }
                } catch (IOException | RuntimeException e) {
                    logger.error("Could not restore {} of entry '{}': {}", p, name, e.toString(), e);
                }
            }
            try {
                project.syncChanges();
            } catch (IOException | RuntimeException e) {
                logger.warn("Project file not rewritten after restoring entry '{}': {}", name, e.toString());
            }
        }

        /** Deletes the copies that are still there. */
        void discard() {
            for (String file : FILES) {
                try {
                    Files.deleteIfExists(copyOf(file));
                } catch (IOException | RuntimeException e) {
                    logger.warn("Could not delete {}: {}", copyOf(file), e.toString());
                }
            }
        }
    }

    private static Path filePath(ImageServer<?> server) {
        for (var uri : server.getURIs()) {
            if ("file".equals(uri.getScheme())) {
                return Path.of(uri);
            }
        }
        return null;
    }
}
