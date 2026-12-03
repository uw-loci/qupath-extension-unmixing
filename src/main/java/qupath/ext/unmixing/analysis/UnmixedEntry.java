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
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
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

    private UnmixedEntry() {}

    /**
     * Result of {@link #addOrRefresh}.
     *
     * @param entry the output entry
     * @param refreshed true when an earlier output entry was updated
     * @param supersededFile the file the refreshed entry pointed to before, or null
     * @param annotationsCopied annotations added to the output's hierarchy
     */
    public record Added(
            ProjectImageEntry<BufferedImage> entry, boolean refreshed, Path supersededFile, int annotationsCopied) {}

    /** @return true for an entry this extension made */
    public static boolean isOutput(ProjectImageEntry<?> entry) {
        return entry != null && VALUE_KIND.equals(entry.getMetadata().get(KEY_KIND));
    }

    /** @return the output entry made from this source with this reference set, or null */
    public static ProjectImageEntry<BufferedImage> findExisting(
            Project<BufferedImage> project, String sourceEntryId, String referenceSet) {
        for (ProjectImageEntry<BufferedImage> e : project.getImageList()) {
            Map<String, String> m = e.getMetadata();
            if (isOutput(e)
                    && sourceEntryId.equals(m.get(KEY_SOURCE_ID))
                    && referenceSet.equals(m.get(KEY_REFERENCE_SET))) {
                return e;
            }
        }
        return null;
    }

    /**
     * Adds the written file as an entry, or points an earlier output entry of the same source and
     * reference set at it (keeping that entry's objects), then copies annotations and metadata.
     *
     * @param project the project
     * @param source the source entry, or null when the image was opened outside the project
     * @param annotations annotations to copy, already in output coordinates ({@link #annotationsFor})
     * @param file the written OME-TIFF
     * @param name the new entry's name
     * @param metadata keys to set (source metadata is copied first)
     * @param update refresh an existing output entry when there is one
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
        ProjectImageEntry<BufferedImage> existing = update && source != null
                ? findExisting(project, source.getID(), metadata.get(KEY_REFERENCE_SET))
                : null;
        ImageServer<BufferedImage> server;
        try {
            server = ImageServers.buildServer(file.toUri());
        } catch (Exception e) {
            throw new IOException("Cannot open the written image " + file + ": " + e.getMessage(), e);
        }
        try {
            ProjectImageEntry<BufferedImage> entry;
            ImageData<BufferedImage> data;
            Path superseded = null;
            if (existing != null) {
                entry = existing;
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
            entry.setImageName(name);
            int copied = addMissing(data.getHierarchy(), annotations);
            entry.getMetadata().putAll(metadata);
            entry.saveImageData(data);
            try {
                entry.setThumbnail(qupath.lib.gui.commands.ProjectCommands.getThumbnailRGB(server));
            } catch (IOException | RuntimeException | LinkageError e) {
                logger.debug("No thumbnail for {}: {}", name, e.toString());
            }
            project.syncChanges();
            logger.info(
                    "{} entry '{}' ({} annotations copied){}",
                    existing == null ? "Added" : "Refreshed",
                    name,
                    copied,
                    superseded == null ? "" : "; earlier file kept: " + superseded);
            return new Added(entry, existing != null, superseded, copied);
        } finally {
            closeQuietly(server);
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

    private static Path filePath(ImageServer<?> server) {
        for (var uri : server.getURIs()) {
            if ("file".equals(uri.getScheme())) {
                return Path.of(uri);
            }
        }
        return null;
    }
}
