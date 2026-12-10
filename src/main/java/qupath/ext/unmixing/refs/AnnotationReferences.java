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

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import org.apposed.appose.NDArray;
import qupath.ext.unmixing.analysis.RegionPlan;
import qupath.ext.unmixing.check.ImageFacts;
import qupath.ext.unmixing.inputs.ImageExposures;
import qupath.ext.unmixing.inputs.OffsetSpec;
import qupath.ext.unmixing.service.ApposeArrays;
import qupath.ext.unmixing.spectra.ReferenceSet;
import qupath.lib.images.ImageData;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.servers.PixelType;
import qupath.lib.objects.PathObject;
import qupath.lib.regions.RegionRequest;
import qupath.lib.roi.interfaces.ROI;

/** References from annotations: the mean spectrum of the pixels inside each one (or each class). */
public final class AnnotationReferences {

    /** One component per annotation class (pooled pixels). */
    public static final String GROUP_CLASS = "class";
    /** One component per annotation. */
    public static final String GROUP_ANNOTATION = "annotation";
    /** Per class when every annotation has a class, otherwise per annotation. */
    public static final String GROUP_AUTO = "auto";
    /** One component per image: every annotation pooled, named after the image (single-stain controls). */
    public static final String GROUP_IMAGE = "image";

    /**
     * @param grouping {@link #GROUP_CLASS}, {@link #GROUP_ANNOTATION}, {@link #GROUP_AUTO} or
     *     {@link #GROUP_IMAGE}
     * @param brighterHalf keep only the brighter half of each annotation's pixels
     * @param skipSaturated leave out pixels at the pixel type's maximum
     * @param offset subtracted from every measured spectrum (values, or the median of background
     *     annotations of a class, which are then not measured as components); never null
     */
    public record Options(String grouping, boolean brighterHalf, boolean skipSaturated, OffsetSpec offset) {
        public Options {
            offset = offset == null ? OffsetSpec.NONE : offset;
        }

        /** Options without an offset. */
        public Options(String grouping, boolean brighterHalf, boolean skipSaturated) {
            this(grouping, brighterHalf, skipSaturated, OffsetSpec.NONE);
        }

        public static Options defaults() {
            return new Options(GROUP_AUTO, false, true);
        }
    }

    /** Components plus the set-level facts they came with. */
    public record Result(
            List<ReferenceDraft.Component> components,
            double[] wavelengthsNm,
            Map<String, Object> detectorProvenance,
            Map<String, Object> imageProvenance) {}

    private AnnotationReferences() {}

    /**
     * Measures the annotations, one task per annotation.
     *
     * @param imageName name recorded in the provenance
     * @param entryId project entry ID, or null
     * @param progress receives (annotations done, total); may be null
     * @param canceled checked between annotations; may be null
     * @throws IllegalArgumentException for no annotations, an annotation without an area, one
     *     that is too large, or class grouping with an unclassified annotation
     */
    public static Result measure(
            ScriptRunner runner,
            ImageData<BufferedImage> imageData,
            String imageName,
            String entryId,
            Collection<PathObject> annotations,
            Options options,
            BiConsumer<Integer, Integer> progress,
            BooleanSupplier canceled)
            throws IOException {
        return measure(runner, imageData, imageName, entryId, null, annotations, options, progress, canceled);
    }

    /**
     * As {@link #measure(ScriptRunner, ImageData, String, String, Collection, Options, BiConsumer,
     * BooleanSupplier)}; each component also records the image's exposures (from {@code
     * entryMetadata} or the file, when known) and the offset subtracted.
     *
     * @param entryMetadata the project entry's metadata, or null
     */
    public static Result measure(
            ScriptRunner runner,
            ImageData<BufferedImage> imageData,
            String imageName,
            String entryId,
            Map<String, String> entryMetadata,
            Collection<PathObject> annotations,
            Options options,
            BiConsumer<Integer, Integer> progress,
            BooleanSupplier canceled)
            throws IOException {
        List<PathObject> list = new ArrayList<>(annotations == null ? List.of() : annotations);
        list.removeIf(options.offset()::isBackground);
        if (list.isEmpty()) {
            throw new IllegalArgumentException(
                    options.offset().backgroundClass().isEmpty()
                            ? "Select at least one area annotation."
                            : "Select at least one area annotation that is not of the background class "
                                    + options.offset().backgroundClass() + ".");
        }
        OffsetSpec.Resolved offset = options.offset().resolve(imageData, imageName);
        ImageExposures exposures = ImageExposures.resolve(imageData.getServer(), entryMetadata, null);
        String grouping = resolveGrouping(options.grouping(), list);
        ImageServer<BufferedImage> server = imageData.getServer();
        double typeMax = typeMax(server.getPixelType());
        List<Group> groups = new ArrayList<>();
        Map<String, Group> byClass = new LinkedHashMap<>();
        int unnamed = 0;
        for (PathObject a : list) {
            ROI roi = a.getROI();
            if (roi == null || !roi.isArea()) {
                throw new IllegalArgumentException(a.getDisplayedName() + " has no area.");
            }
            String problem = RegionPlan.of(roi, server.getWidth(), server.getHeight(), server.nChannels())
                    .problem();
            if (problem != null) {
                throw new IllegalArgumentException(a.getDisplayedName() + ": " + problem);
            }
            if (GROUP_IMAGE.equals(grouping)) {
                if (groups.isEmpty()) {
                    groups.add(new Group(ReferenceBuilders.stripExtension(imageName), null));
                }
                groups.get(0).annotations.add(a);
            } else if (GROUP_CLASS.equals(grouping)) {
                String cls = a.getPathClass().toString();
                byClass.computeIfAbsent(cls, c -> {
                            Group g = new Group(c, c);
                            groups.add(g);
                            return g;
                        })
                        .annotations
                        .add(a);
            } else {
                String name = a.getName();
                if (name == null || name.isBlank()) {
                    name = a.getPathClass() != null ? a.getPathClass().toString() : "Annotation " + (++unnamed);
                }
                Group g = new Group(
                        name, a.getPathClass() == null ? null : a.getPathClass().toString());
                g.annotations.add(a);
                groups.add(g);
            }
        }
        uniqueNames(groups);
        int done = 0;
        List<ReferenceDraft.Component> out = new ArrayList<>();
        for (Group g : groups) {
            for (PathObject a : g.annotations) {
                if (canceled != null && canceled.getAsBoolean()) {
                    throw new CancellationException("Stopped by you.");
                }
                g.add(readOne(runner, server, a, typeMax, options), a);
                done++;
                if (progress != null) {
                    progress.accept(done, list.size());
                }
            }
            ReferenceDraft.Component comp = g.component(offset.values());
            if (offset.values() != null) {
                comp.putProvenance(ReferenceSet.KEY_OFFSET, boxed(offset.values()));
                comp.putProvenance("offset_source", offset.source());
            }
            if (exposures.known()) {
                comp.putProvenance(ReferenceSet.KEY_EXPOSURES, boxed(exposures.ms()));
                comp.putProvenance("exposure_source", exposures.source());
            }
            out.add(comp);
        }
        ImageFacts facts = ImageFacts.read(imageName, entryId, server, false);
        PathObject first = list.get(0);
        Map<String, Object> image = ImageProvenance.of(
                facts, server, first.getROI().getZ(), first.getROI().getT());
        Map<String, Object> detector = null;
        if (facts.wavelengthsNm() != null) {
            detector = new LinkedHashMap<>();
            detector.put("kind", "centers");
            detector.put(
                    "centers_nm",
                    java.util.Arrays.stream(facts.wavelengthsNm()).boxed().toList());
            detector.put("source", facts.wavelengthSource());
        }
        return new Result(out, facts.wavelengthsNm(), detector, image);
    }

    /** {@code auto} becomes {@code class} only when every annotation has a class. */
    static String resolveGrouping(String grouping, List<PathObject> annotations) {
        String g = grouping == null ? GROUP_AUTO : grouping.toLowerCase(Locale.ROOT);
        boolean allClassed = annotations.stream().allMatch(a -> a.getPathClass() != null);
        switch (g) {
            case GROUP_AUTO:
                return allClassed ? GROUP_CLASS : GROUP_ANNOTATION;
            case GROUP_CLASS:
                if (!allClassed) {
                    throw new IllegalArgumentException("One component per class needs a class on every annotation. "
                            + "Classify them, or choose one component per annotation.");
                }
                return g;
            case GROUP_ANNOTATION:
            case GROUP_IMAGE:
                return g;
            default:
                throw new IllegalArgumentException(
                        "grouping must be 'class', 'annotation', 'image' or 'auto', not '" + grouping + "'");
        }
    }

    /** The largest value of an integer pixel type; -1 for floating point (no saturation value). */
    static double typeMax(PixelType type) {
        return switch (type) {
            case UINT8 -> 255;
            case INT8 -> 127;
            case UINT16 -> 65535;
            case INT16 -> 32767;
            case UINT32 -> 4294967295.0;
            case INT32 -> Integer.MAX_VALUE;
            default -> -1;
        };
    }

    private static JsonObject readOne(
            ScriptRunner runner, ImageServer<BufferedImage> server, PathObject a, double typeMax, Options o)
            throws IOException {
        ROI roi = a.getROI();
        RegionPlan plan = RegionPlan.of(roi, server.getWidth(), server.getHeight(), server.nChannels());
        RegionRequest request = RegionRequest.createInstance(
                server.getPath(), 1.0, plan.x(), plan.y(), plan.width(), plan.height(), roi.getZ(), roi.getT());
        BufferedImage img = server.readRegion(request);
        int[] bands = new int[server.nChannels()];
        for (int i = 0; i < bands.length; i++) {
            bands[i] = i;
        }
        NDArray image = null;
        NDArray mask = null;
        try {
            image = ApposeArrays.bandsFloat32CHW(img, bands);
            mask = ApposeArrays.roiMaskUint8HW(roi, plan.x(), plan.y(), plan.width(), plan.height());
            Map<String, Object> inputs = new LinkedHashMap<>();
            inputs.put("image", image);
            inputs.put("mask", mask);
            inputs.put("type_max", typeMax);
            inputs.put("skip_saturated", o.skipSaturated());
            inputs.put("brighter_half", o.brighterHalf());
            try {
                return runner.run("region_spectrum", inputs, null);
            } catch (IOException e) {
                throw new IOException(a.getDisplayedName() + ": " + e.getMessage(), e);
            }
        } finally {
            ApposeArrays.closeQuietly(image, mask);
        }
    }

    private static List<Double> boxed(double[] v) {
        return java.util.Arrays.stream(v).boxed().toList();
    }

    private static void uniqueNames(List<Group> groups) {
        Set<String> seen = new HashSet<>();
        for (Group g : groups) {
            String base = g.name;
            String n = base;
            for (int i = 2; !seen.add(n.toLowerCase(Locale.ROOT)) || n.equalsIgnoreCase("Residual"); i++) {
                n = base + " " + i;
            }
            g.name = n;
        }
    }

    /** Pixels pooled over one class (or one annotation): exact pooled mean and population std. */
    static final class Group {
        String name;
        final String classification;
        final List<PathObject> annotations = new ArrayList<>();
        final List<String> ids = new ArrayList<>();
        final List<String> annotationNames = new ArrayList<>();
        final List<Integer> zt = new ArrayList<>();
        double[] sum;
        double[] sumSq;
        long n;
        long saturated;
        long excludedDim;

        Group(String name, String classification) {
            this.name = name;
            this.classification = classification;
        }

        void add(JsonObject r, PathObject a) {
            double[] s = doubles(r.getAsJsonArray("sum"));
            double[] s2 = doubles(r.getAsJsonArray("sum_sq"));
            if (sum == null) {
                sum = new double[s.length];
                sumSq = new double[s.length];
            }
            for (int i = 0; i < s.length; i++) {
                sum[i] += s[i];
                sumSq[i] += s2[i];
            }
            n += r.get("n").getAsLong();
            saturated += r.get("saturated").getAsLong();
            excludedDim += r.get("excluded_dim").getAsLong();
            ids.add(a.getID().toString());
            annotationNames.add(a.getDisplayedName());
            zt.add(a.getROI().getZ());
            zt.add(a.getROI().getT());
        }

        /** @param offset subtracted from the mean (the std does not change), or null */
        ReferenceDraft.Component component(double[] offset) {
            double[] mean = new double[sum.length];
            List<Double> std = new ArrayList<>();
            for (int i = 0; i < sum.length; i++) {
                mean[i] = sum[i] / n;
                std.add(Math.sqrt(Math.max(0, sumSq[i] / n - mean[i] * mean[i])));
                if (offset != null) {
                    mean[i] -= offset[i];
                }
            }
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("source", "annotation");
            p.put("annotation_ids", ids);
            p.put("annotation_names", annotationNames);
            if (classification != null) {
                p.put("classification", classification);
            }
            p.put("pixels", n);
            p.put("saturated_pixels", saturated);
            if (excludedDim > 0) {
                p.put("excluded_dim_pixels", excludedDim);
            }
            p.put("std", std);
            p.put("planes_zt", zt);
            return new ReferenceDraft.Component(name, mean, p, ReferenceDraft.sourceLabel(p), true);
        }

        private static double[] doubles(JsonArray a) {
            double[] d = new double[a.size()];
            for (int i = 0; i < d.length; i++) {
                d[i] = a.get(i).getAsDouble();
            }
            return d;
        }
    }
}
