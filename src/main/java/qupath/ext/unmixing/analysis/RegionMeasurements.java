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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apposed.appose.NDArray;
import org.apposed.appose.Service.Task;
import qupath.ext.unmixing.inputs.InputCorrection;
import qupath.ext.unmixing.service.ApposeArrays;
import qupath.ext.unmixing.service.ApposeUnmixingService;
import qupath.ext.unmixing.spectra.ReferenceSet;
import qupath.lib.images.ImageData;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.objects.PathObject;
import qupath.lib.regions.RegionRequest;
import qupath.lib.roi.interfaces.ROI;

/**
 * The "measurements" output: each annotation's mean abundance per component, its relative
 * residual and its pixel counts, written as annotation measurements by {@code unmix_region.py}.
 */
public final class RegionMeasurements {

    private static final org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(RegionMeasurements.class);

    private RegionMeasurements() {}

    /**
     * Unmixes one area annotation with LUMIC's NNLS and writes its measurements.
     *
     * @return the result, already written to the annotation
     * @throws IllegalArgumentException if the annotation has no area or is too large to read at once
     */
    public static UnmixResult measure(
            ApposeUnmixingService service,
            ImageData<BufferedImage> imageData,
            PathObject annotation,
            ReferenceSet refs,
            String normalization)
            throws IOException {
        return measure(service, imageData, annotation, refs, normalization, InputCorrection.NONE, Map.of());
    }

    /**
     * As {@link #measure(ApposeUnmixingService, ImageData, PathObject, ReferenceSet, String)}, with
     * the image's offset subtracted and the references rescaled as {@code corr} says.
     */
    public static UnmixResult measure(
            ApposeUnmixingService service,
            ImageData<BufferedImage> imageData,
            PathObject annotation,
            ReferenceSet refs,
            String normalization,
            InputCorrection corr)
            throws IOException {
        return measure(service, imageData, annotation, refs, normalization, corr, Map.of());
    }

    /**
     * Unmixes one area annotation with the run's solver and writes its measurements.
     *
     * @param corr offset and reference rescaling ({@link InputCorrection#NONE} for none)
     * @param solverInputs {@link PoolTileUnmixer#solverInputs}; empty = NNLS
     * @return the result, already written to the annotation
     * @throws IllegalArgumentException if the annotation has no area or is too large to read at once
     */
    public static UnmixResult measure(
            ApposeUnmixingService service,
            ImageData<BufferedImage> imageData,
            PathObject annotation,
            ReferenceSet refs,
            String normalization,
            InputCorrection corr,
            Map<String, Object> solverInputs)
            throws IOException {
        ROI roi = annotation == null ? null : annotation.getROI();
        if (roi == null || !roi.isArea()) {
            throw new IllegalArgumentException("An area annotation is required");
        }
        ImageServer<BufferedImage> server = imageData.getServer();
        RegionPlan plan = RegionPlan.of(roi, server.getWidth(), server.getHeight(), server.nChannels());
        String problem = plan.problem();
        if (problem != null) {
            throw new IllegalArgumentException(annotation.getDisplayedName() + ": " + problem);
        }
        NDArray image = null;
        NDArray mask = null;
        NDArray basis = null;
        try {
            RegionRequest request = RegionRequest.createInstance(
                    server.getPath(), 1.0, plan.x(), plan.y(), plan.width(), plan.height(), roi.getZ(), roi.getT());
            BufferedImage img = server.readRegion(request);
            int[] bands = new int[server.nChannels()];
            for (int i = 0; i < bands.length; i++) {
                bands[i] = i;
            }
            image = ApposeArrays.bandsFloat32CHW(img, bands);
            InputCorrection.subtractOffset(
                    ApposeArrays.bytes(image), bands.length, plan.width() * plan.height(), corr.offset());
            mask = ApposeArrays.roiMaskUint8HW(roi, plan.x(), plan.y(), plan.width(), plan.height());
            double[][] values = corr.references() != null ? corr.references() : refs.values();
            basis = ApposeArrays.float64Matrix(values, refs.nComponents(), refs.nChannels());
            Map<String, Object> inputs = new LinkedHashMap<>();
            inputs.put("image", image);
            inputs.put("mask", mask);
            inputs.put("basis", basis);
            inputs.put("names", displayNames(refs));
            inputs.put("normalization", normalization);
            inputs.putAll(solverInputs);
            Task task = service.runTask("unmix_region", inputs);
            String json = String.valueOf(task.outputs.get("result_json"));
            UnmixResult result = UnmixResult.parse(json);
            logRichardsonLucy(annotation, json, solverInputs);
            try (var ml = annotation.getMeasurementList()) {
                result.measurements().forEach(ml::put);
            }
            imageData.getHierarchy().fireObjectMeasurementsChangedEvent(null, List.of(annotation));
            return result;
        } finally {
            ApposeArrays.closeQuietly(image, mask, basis);
        }
    }

    /** Logs what the Richardson-Lucy solver did on this annotation, when it ran. */
    private static void logRichardsonLucy(PathObject annotation, String json, Map<String, Object> solverInputs) {
        try {
            var counts = PoolTileUnmixer.parseRl(
                    com.google.gson.JsonParser.parseString(json).getAsJsonObject());
            if (counts.used()) {
                Object it = solverInputs.get("rl_iterations");
                Object tol = solverInputs.get("rl_tolerance");
                logger.info(
                        "{}: {}",
                        annotation.getDisplayedName(),
                        counts.describe(
                                it instanceof Number n ? n.intValue() : UnmixingSettings.RL_DEFAULT_ITERATIONS,
                                "tolerance " + tol));
            }
        } catch (RuntimeException e) {
            logger.debug("No Richardson-Lucy counts in the region result: {}", e.toString());
        }
    }

    static List<String> displayNames(ReferenceSet refs) {
        String[] names = new String[refs.nComponents()];
        for (int i = 0; i < names.length; i++) {
            names[i] = refs.displayName(i);
        }
        return List.of(names);
    }
}
