/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.ui;

import java.nio.file.Path;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.Separator;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.unmixing.analysis.UnmixingSettings;
import qupath.ext.unmixing.preferences.UnmixingPreferences;
import qupath.ext.unmixing.service.ApposeEnvLocation;
import qupath.ext.unmixing.service.ApposeUnmixingService;
import qupath.fx.dialogs.Dialogs;

/** Builds or rebuilds the Python environment that runs LUMIC, and the optional GPU environment. */
public class SetupEnvironmentDialog {

    private static final Logger logger = LoggerFactory.getLogger(SetupEnvironmentDialog.class);

    private final Stage stage;
    private final Label statusLabel = new Label();
    private final Label runningNote = new Label();
    private javafx.scene.Node locationRow;
    private final ProgressBar progressBar = new ProgressBar();
    private final Button buildButton = new Button("Build environment");
    private final Button rebuildButton = new Button("Rebuild environment");
    private final Button closeButton = new Button("Close");
    private final Label gpuStatusLabel = new Label();
    private final CheckBox useGpu = new CheckBox("Use the GPU solver");
    private final Button installGpuButton = new Button("Install GPU solver");
    private final Button removeGpuButton = new Button("Remove GPU solver");

    public SetupEnvironmentDialog(Window owner) {
        stage = new Stage();
        stage.setTitle("Spectral Unmixing Environment");
        stage.initModality(Modality.NONE);
        if (owner != null) {
            stage.initOwner(owner);
        }
        stage.setResizable(false);

        progressBar.setPrefWidth(400);
        progressBar.setVisible(false);
        progressBar.setProgress(-1);

        Label header = new Label("Python environment for LUMIC");
        header.setStyle("-fx-font-weight: bold; -fx-font-size: 13px;");

        Label about = new Label("Downloads Python 3.12, LUMIC 0.1.0 and their dependencies "
                + "(about 700 MB on Linux) into a private environment. Nothing is installed system-wide.");
        about.setWrapText(true);
        about.setMaxWidth(420);

        Label locationHeader = new Label("Location:");
        locationRow = ApposeEnvLocation.locationRow(
                stage, UnmixingPreferences::getEnvBaseDir, UnmixingPreferences::setEnvBaseDir, this::refreshStatus);
        runningNote.setWrapText(true);
        runningNote.setMaxWidth(420);
        runningNote.setStyle("-fx-opacity: 0.75; -fx-font-size: 11px;");
        runningNote.managedProperty().bind(runningNote.textProperty().isNotEmpty());
        runningNote.visibleProperty().bind(runningNote.managedProperty());

        statusLabel.setWrapText(true);
        statusLabel.setMaxWidth(420);

        buildButton.setOnAction(e -> runBuild(false));
        buildButton.setTooltip(new Tooltip("Download and install the Python environment (about 700 MB, once)."));
        rebuildButton.setTooltip(new Tooltip(
                "Delete the environment and install it again, for example after an " + "interrupted download."));
        rebuildButton.setOnAction(e -> runBuild(true));
        closeButton.setTooltip(new Tooltip("Close this window."));
        closeButton.setOnAction(e -> stage.close());
        closeButton.setCancelButton(true);

        HBox buttons = new HBox(8, buildButton, rebuildButton);
        buttons.setAlignment(Pos.CENTER_RIGHT);

        Label gpuHeader = new Label("Optional GPU solver (NVIDIA only)");
        gpuHeader.setStyle("-fx-font-weight: bold; -fx-font-size: 13px;");
        Label gpuAbout = new Label("Solves the abundances on an NVIDIA graphics card with this extension's own "
                + "solver (LUMIC's exact method for a few components, run on the GPU) instead of LUMIC on the "
                + "processor. LUMIC still solves a sample of every tile to check it; a tile that differs is solved "
                + "by LUMIC. Up to " + UnmixingSettings.GPU_MAX_COMPONENTS + " components. Installs a second "
                + "environment with CuPy: " + ApposeUnmixingService.GPU_ENV_SIZE + ". Not for macOS.");
        gpuAbout.setWrapText(true);
        gpuAbout.setMaxWidth(420);
        gpuStatusLabel.setWrapText(true);
        gpuStatusLabel.setMaxWidth(420);
        useGpu.selectedProperty().bindBidirectional(UnmixingPreferences.gpuSolverProperty());
        useGpu.setTooltip(new Tooltip("Takes effect at the next run. Off by default."));
        installGpuButton.setTooltip(new Tooltip("Download and install the GPU environment ("
                + ApposeUnmixingService.GPU_ENV_SIZE + "), then check the solver on this card."));
        installGpuButton.setOnAction(e -> runGpuInstall());
        removeGpuButton.setTooltip(new Tooltip("Delete the GPU environment and turn the GPU solver off."));
        removeGpuButton.setOnAction(e -> removeGpu());
        HBox gpuButtons = new HBox(8, installGpuButton, removeGpuButton);
        gpuButtons.setAlignment(Pos.CENTER_RIGHT);
        HBox closeRow = new HBox(closeButton);
        closeRow.setAlignment(Pos.CENTER_RIGHT);

        VBox root = new VBox(
                10,
                header,
                about,
                new VBox(4, locationHeader, locationRow, runningNote),
                statusLabel,
                buttons,
                new Separator(),
                gpuHeader,
                gpuAbout,
                gpuStatusLabel,
                useGpu,
                gpuButtons,
                progressBar,
                closeRow);
        root.setPadding(new Insets(16));
        root.setPrefWidth(460);

        refreshStatus();
        stage.setScene(new Scene(root));
        // Never smaller than its first layout, where every line fits.
        stage.setOnShown(e -> {
            stage.setMinWidth(stage.getWidth());
            stage.setMinHeight(stage.getHeight());
        });
    }

    public void show() {
        stage.show();
        stage.toFront();
    }

    private void refreshStatus() {
        Path configured = ApposeUnmixingService.configuredEnvironmentPath();
        Path running = ApposeUnmixingService.getEnvironmentPath();
        runningNote.setText(
                running.equals(configured)
                        ? ""
                        : "Running now from " + running + " until Rebuild environment or a QuPath restart.");
        boolean built = ApposeUnmixingService.isEnvironmentBuilt();
        statusLabel.setText(
                built
                        ? "Status: the environment is built. Rebuild deletes it and installs it again."
                        : "Status: the environment is not built yet. Build downloads it "
                                + "(several minutes the first time).");
        buildButton.setDisable(built);
        refreshGpuStatus(null);
    }

    /** @param checked the install check's outcome to show, or null */
    private void refreshGpuStatus(String checked) {
        String unsupported = ApposeUnmixingService.gpuUnsupportedReason();
        boolean built = ApposeUnmixingService.isGpuEnvironmentBuilt();
        boolean current = ApposeUnmixingService.isGpuEnvironmentCurrent();
        String text;
        if (unsupported != null) {
            text = "Not available on this computer: " + unsupported + ".";
        } else if (checked != null) {
            text = checked.startsWith("on")
                    ? "Installed and checked: " + checked.substring(4) + ". Tick \"Use the GPU solver\" to use it."
                    : "Installed, but the check failed: " + checked + ". Runs stay on LUMIC.";
        } else if (!built) {
            text = "Not installed.";
        } else if (!current) {
            text = "Installed by another version of this extension: install it again to use it.";
        } else {
            String running = ApposeUnmixingService.getInstance().getGpuStatus();
            text = "Installed at " + ApposeUnmixingService.gpuEnvironmentPath() + "."
                    + (running == null ? "" : " Running processes: GPU solver " + running + ".");
        }
        gpuStatusLabel.setText(text);
        installGpuButton.setText(built && current ? "Reinstall GPU solver" : "Install GPU solver");
        installGpuButton.setDisable(unsupported != null);
        removeGpuButton.setDisable(!built);
        useGpu.setDisable(unsupported != null || !built || !current);
    }

    private void runGpuInstall() {
        setBusy(true);
        Thread t = new Thread(
                () -> {
                    try {
                        String result =
                                ApposeUnmixingService.getInstance().installGpuEnvironment(this::updateGpuStatus);
                        Platform.runLater(() -> {
                            refreshGpuStatus(result);
                            setBusy(false);
                        });
                    } catch (Exception ex) {
                        logger.error("GPU environment install failed", ex);
                        Platform.runLater(() -> {
                            refreshGpuStatus(null);
                            gpuStatusLabel.setText("Install failed: " + ex.getMessage());
                            setBusy(false);
                        });
                    }
                },
                "Unmixing-GPU-Setup");
        t.setDaemon(true);
        t.start();
    }

    private void removeGpu() {
        if (!Dialogs.showConfirmDialog(
                "Remove GPU solver - Spectral Unmixing",
                "Delete the GPU environment at " + ApposeUnmixingService.gpuEnvironmentPath()
                        + " and turn the GPU solver off?")) {
            return;
        }
        UnmixingPreferences.setGpuSolver(false);
        setBusy(true);
        Thread t = new Thread(
                () -> {
                    String error = null;
                    try {
                        ApposeUnmixingService.getInstance().deleteGpuEnvironment();
                    } catch (Exception ex) {
                        logger.error("Removing the GPU environment failed", ex);
                        error = ex.getMessage();
                    }
                    String shown = error;
                    Platform.runLater(() -> {
                        refreshGpuStatus(null);
                        if (shown != null) {
                            gpuStatusLabel.setText("Remove failed: " + shown);
                        }
                        setBusy(false);
                    });
                },
                "Unmixing-GPU-Remove");
        t.setDaemon(true);
        t.start();
    }

    private void setBusy(boolean busy) {
        progressBar.setVisible(busy);
        installGpuButton.setDisable(busy);
        removeGpuButton.setDisable(busy);
        buildButton.setDisable(busy || ApposeUnmixingService.isEnvironmentBuilt());
        rebuildButton.setDisable(busy);
        closeButton.setDisable(busy);
        locationRow.setDisable(busy);
        stage.getScene().setCursor(busy ? javafx.scene.Cursor.WAIT : javafx.scene.Cursor.DEFAULT);
    }

    private void updateGpuStatus(String msg) {
        Platform.runLater(() -> gpuStatusLabel.setText(msg));
    }

    private void runBuild(boolean forceRebuild) {
        buildButton.setDisable(true);
        rebuildButton.setDisable(true);
        closeButton.setDisable(true);
        progressBar.setVisible(true);

        Thread t = new Thread(
                () -> {
                    try {
                        ApposeUnmixingService svc = ApposeUnmixingService.getInstance();
                        if (forceRebuild) {
                            updateStatus("Stopping the running Python processes...");
                            svc.shutdown();
                            updateStatus("Deleting the environment...");
                            svc.deleteEnvironment();
                        }
                        svc.initialize(this::updateStatus);
                        Platform.runLater(() -> {
                            refreshStatus();
                            statusLabel.setText("Setup complete: LUMIC " + svc.getLumicVersion());
                            finish();
                        });
                    } catch (Exception ex) {
                        logger.error("Environment setup failed", ex);
                        Platform.runLater(() -> {
                            statusLabel.setText("Setup failed: " + ex.getMessage());
                            buildButton.setDisable(false);
                            finish();
                        });
                    }
                },
                "Unmixing-Setup");
        t.setDaemon(true);
        t.start();
    }

    private void finish() {
        progressBar.setVisible(false);
        rebuildButton.setDisable(false);
        closeButton.setDisable(false);
    }

    private void updateStatus(String msg) {
        Platform.runLater(() -> statusLabel.setText(msg));
    }
}
