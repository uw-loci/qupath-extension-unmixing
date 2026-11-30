/*
 * Copyright 2026 Mike Nelson and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.analysis;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javafx.application.Platform;
import org.apposed.appose.NDArray;
import org.apposed.appose.Service.Task;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.unmixing.preferences.UnmixingPreferences;
import qupath.ext.unmixing.service.ApposeArrays;
import qupath.ext.unmixing.service.ApposeUnmixingService;
import qupath.fx.dialogs.Dialogs;
import qupath.fx.dialogs.FileChoosers;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.images.ImageData;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.objects.PathObject;
import qupath.lib.regions.RegionRequest;
import qupath.lib.roi.interfaces.ROI;

/**
 * Unmixes the selected annotation with reference spectra from a LUMIC JSON file and writes the
 * mean abundance of each component, and the fit's relative residual, as measurements.
 */
public final class UnmixAnnotationCommand {

    private static final Logger logger = LoggerFactory.getLogger(UnmixAnnotationCommand.class);
    private static final String TITLE = "Unmix Selected Annotation";

    private UnmixAnnotationCommand() {}

    /** Runs the command for the current image; call on the FX thread. */
    public static void run(QuPathGUI qupath) {
        ImageData<BufferedImage> imageData = qupath.getImageData();
        if (imageData == null) {
            Dialogs.showErrorMessage(TITLE, "Open a spectral image first.");
            return;
        }
        PathObject selected = imageData.getHierarchy().getSelectionModel().getSelectedObject();
        if (selected == null
                || !selected.isAnnotation()
                || selected.getROI() == null
                || !selected.getROI().isArea()) {
            Dialogs.showErrorMessage(TITLE, "Select one area annotation to unmix.");
            return;
        }
        ImageServer<BufferedImage> server = imageData.getServer();
        if (server.isRGB() || server.nChannels() < 2) {
            Dialogs.showErrorMessage(
                    TITLE,
                    "Spectral unmixing needs a multichannel image with one channel per detector band."
                            + " This image has " + server.nChannels() + " channel(s)"
                            + (server.isRGB() ? " and is RGB." : "."));
            return;
        }
        ROI roi = selected.getROI();
        RegionPlan plan = RegionPlan.of(roi, server.getWidth(), server.getHeight(), server.nChannels());
        String problem = plan.problem();
        if (problem != null) {
            Dialogs.showErrorMessage(TITLE, problem);
            return;
        }

        File spectra = promptForSpectra(qupath);
        if (spectra == null) {
            return;
        }
        String normalization = Dialogs.showChoiceDialog(
                TITLE,
                "Normalize the reference spectra before the fit (abundances are on the scale of the"
                        + " normalized spectra):",
                UnmixingPreferences.NORMALIZATIONS,
                UnmixingPreferences.getNormalization());
        if (normalization == null) {
            return;
        }
        UnmixingPreferences.setNormalization(normalization);

        Thread worker = new Thread(
                () -> unmixInBackground(imageData, selected, plan, spectra, normalization), "Unmixing-Annotation");
        worker.setDaemon(true);
        worker.start();
        Dialogs.showInfoNotification(TITLE, "Unmixing " + plan.width() + " x " + plan.height() + " pixels...");
    }

    private static File promptForSpectra(QuPathGUI qupath) {
        String last = UnmixingPreferences.getLastSpectraFile();
        File initialDir = null;
        if (!last.isBlank()) {
            File parent = new File(last).getParentFile();
            if (parent != null && parent.isDirectory()) {
                initialDir = parent;
            }
        }
        File file = FileChoosers.promptForFile(
                qupath.getStage(),
                "Reference spectra (LUMIC SpectrumCollection JSON)",
                initialDir,
                FileChoosers.createExtensionFilter("LUMIC spectra (*.json)", "*.json"));
        if (file != null) {
            UnmixingPreferences.setLastSpectraFile(file.getAbsolutePath());
        }
        return file;
    }

    private static void unmixInBackground(
            ImageData<BufferedImage> imageData, PathObject annotation, RegionPlan plan, File spectra, String norm) {
        try {
            UnmixResult result = unmix(imageData, annotation, plan, spectra, norm);
            Platform.runLater(() -> {
                writeMeasurements(imageData, annotation, result);
                Dialogs.showInfoNotification(
                        TITLE,
                        String.format(
                                Locale.ROOT,
                                "Unmixed %d pixels into %d components (relative residual %.3g).",
                                result.pixels(),
                                result.names().size(),
                                result.relativeResidual()));
            });
        } catch (Exception e) {
            logger.error("Unmixing failed", e);
            String message = e.getMessage() != null ? e.getMessage() : e.toString();
            Platform.runLater(() -> Dialogs.showErrorMessage(TITLE, "Unmixing failed: " + message));
        }
    }

    /**
     * Unmixes one area annotation and writes its measurements, without any dialog. For scripts:
     * {@code qupath.ext.unmixing.analysis.UnmixAnnotationCommand.unmixAndMeasure(getCurrentImageData(),
     * getSelectedObject(), new File("refs.json"), "none")}. Sets up the Python environment first
     * if needed, which can take minutes the first time.
     *
     * @param normalization "none", "L1" or "L2"
     * @return the result, already written to the annotation
     */
    public static UnmixResult unmixAndMeasure(
            ImageData<BufferedImage> imageData, PathObject annotation, File spectra, String normalization)
            throws IOException {
        if (annotation == null
                || annotation.getROI() == null
                || !annotation.getROI().isArea()) {
            throw new IllegalArgumentException("An area annotation is required");
        }
        ImageServer<BufferedImage> server = imageData.getServer();
        RegionPlan plan = RegionPlan.of(annotation.getROI(), server.getWidth(), server.getHeight(), server.nChannels());
        String problem = plan.problem();
        if (problem != null) {
            throw new IllegalArgumentException(problem);
        }
        UnmixResult result = unmix(imageData, annotation, plan, spectra, normalization);
        writeMeasurements(imageData, annotation, result);
        return result;
    }

    private static void writeMeasurements(
            ImageData<BufferedImage> imageData, PathObject annotation, UnmixResult result) {
        try (var ml = annotation.getMeasurementList()) {
            result.measurements().forEach(ml::put);
        }
        imageData.getHierarchy().fireObjectMeasurementsChangedEvent(null, List.of(annotation));
    }

    private static UnmixResult unmix(
            ImageData<BufferedImage> imageData, PathObject annotation, RegionPlan plan, File spectra, String norm)
            throws IOException {
        NDArray image = null;
        NDArray mask = null;
        try {
            ApposeUnmixingService svc = ApposeUnmixingService.getInstance();
            if (!svc.isAvailable()) {
                svc.initialize(msg -> logger.info("[setup] {}", msg));
            }
            ROI roi = annotation.getROI();
            ImageServer<BufferedImage> server = imageData.getServer();
            RegionRequest request = RegionRequest.createInstance(
                    server.getPath(), 1.0, plan.x(), plan.y(), plan.width(), plan.height(), roi.getZ(), roi.getT());
            BufferedImage img = server.readRegion(request);
            int[] bands = new int[server.nChannels()];
            for (int i = 0; i < bands.length; i++) {
                bands[i] = i;
            }
            image = ApposeArrays.bandsFloat32CHW(img, bands);
            mask = ApposeArrays.roiMaskUint8HW(roi, plan.x(), plan.y(), plan.width(), plan.height());

            Map<String, Object> inputs = new LinkedHashMap<>();
            inputs.put("image", image);
            inputs.put("mask", mask);
            inputs.put("spectra_json", spectra.getAbsolutePath());
            inputs.put("normalization", norm);
            Task task = svc.runTask("unmix_region", inputs);
            UnmixResult result = UnmixResult.parse(String.valueOf(task.outputs.get("result_json")));
            logger.info(
                    "Unmixed annotation {} with {} (LUMIC {}, normalization {}): {}",
                    annotation.getDisplayedName(),
                    spectra,
                    result.lumicVersion(),
                    norm,
                    result.measurements());
            return result;
        } finally {
            ApposeArrays.closeQuietly(image, mask);
        }
    }
}
