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
import java.util.function.Consumer;
import org.apposed.appose.NDArray;
import org.apposed.appose.Service.Task;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.unmixing.LumicCredits;
import qupath.ext.unmixing.inputs.InputCorrection;
import qupath.ext.unmixing.service.ApposeArrays;
import qupath.ext.unmixing.service.ApposeUnmixingService;
import qupath.ext.unmixing.spectra.ReferenceSet;
import qupath.lib.images.ImageData;
import qupath.lib.objects.PathObject;

/** {@link UnmixImageJob.Engine} on the extension's pool of Python processes running LUMIC. */
public final class PoolEngine implements UnmixImageJob.Engine {

    private static final Logger logger = LoggerFactory.getLogger(PoolEngine.class);

    private final ApposeUnmixingService service;
    private final Consumer<String> status;

    /**
     * @param service the service (set up on first use)
     * @param status receives set-up progress; may be null
     */
    public PoolEngine(ApposeUnmixingService service, Consumer<String> status) {
        this.service = service;
        this.status = status;
    }

    @Override
    public int start(int wanted) throws IOException {
        if (!service.isAvailable() || service.solverModeChanged()) {
            service.initialize(msg -> {
                logger.info("[setup] {}", msg);
                if (status != null) {
                    status.accept(msg);
                }
            });
        }
        return service.ensureWorkers(wanted);
    }

    @Override
    public TileUnmixer unmixer(double[][] basis, UnmixingSettings settings) {
        return new PoolTileUnmixer(service, basis, settings);
    }

    @Override
    public UnmixResult measure(
            ImageData<BufferedImage> imageData, PathObject annotation, ReferenceSet refs, String norm)
            throws IOException {
        return RegionMeasurements.measure(service, imageData, annotation, refs, norm);
    }

    @Override
    public UnmixResult measure(
            ImageData<BufferedImage> imageData,
            PathObject annotation,
            ReferenceSet refs,
            String norm,
            InputCorrection corr)
            throws IOException {
        return RegionMeasurements.measure(
                service, imageData, annotation, refs, norm, corr == null ? InputCorrection.NONE : corr);
    }

    @Override
    public UnmixResult measure(
            ImageData<BufferedImage> imageData,
            PathObject annotation,
            ReferenceSet refs,
            UnmixingSettings settings,
            InputCorrection corr)
            throws IOException {
        return RegionMeasurements.measure(
                service,
                imageData,
                annotation,
                refs,
                settings.normalization(),
                corr == null ? InputCorrection.NONE : corr,
                PoolTileUnmixer.solverInputs(settings));
    }

    @Override
    public void cancelRunning() {
        service.restartBusy();
    }

    @Override
    public void finish() {
        service.shrinkToCore();
    }

    @Override
    public Map<String, String> pythonVersions() {
        return service.getPythonVersions();
    }

    @Override
    public RemixScore remixScore(double[][] pixels, double[][] basis, List<String> names, UnmixingSettings settings)
            throws IOException {
        if (pixels.length < 2) {
            throw new IOException("fewer than two sampled pixels have signal");
        }
        NDArray sample = null;
        NDArray refs = null;
        try {
            sample = ApposeArrays.float64Matrix(pixels, pixels.length, pixels[0].length);
            refs = ApposeArrays.float64Matrix(basis, basis.length, basis[0].length);
            Map<String, Object> inputs = new LinkedHashMap<>();
            inputs.put("pixels", sample);
            inputs.put("basis", refs);
            inputs.put("normalization", settings.normalization());
            inputs.put("seed", RemixScore.SEED);
            inputs.putAll(PoolTileUnmixer.solverInputs(settings));
            Task task = service.runTask("remix_score", inputs);
            return RemixScore.parse(
                    String.valueOf(task.outputs.get("result_json")), names, settings.normalization(), null);
        } finally {
            ApposeArrays.closeQuietly(sample, refs);
        }
    }

    @Override
    public String gpuStatus() {
        return service.getGpuStatus();
    }

    @Override
    public String lumicVersion() {
        String v = service.getLumicVersion();
        return v == null ? LumicCredits.LUMIC_VERSION : v;
    }
}
