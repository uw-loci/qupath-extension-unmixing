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
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.unmixing.service.ApposeUnmixingService;

/** Builds or rebuilds the Python environment that runs LUMIC. */
public class SetupEnvironmentDialog {

    private static final Logger logger = LoggerFactory.getLogger(SetupEnvironmentDialog.class);

    private final Stage stage;
    private final Label statusLabel = new Label();
    private final ProgressBar progressBar = new ProgressBar();
    private final Button buildButton = new Button("Build environment");
    private final Button rebuildButton = new Button("Rebuild environment");
    private final Button closeButton = new Button("Close");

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

        Path configured = ApposeUnmixingService.configuredEnvironmentPath();
        Path running = ApposeUnmixingService.getEnvironmentPath();
        String location = "Location: " + configured;
        if (!running.equals(configured)) {
            location += "\nRunning now from " + running + " until Rebuild environment or a QuPath restart.";
        }
        Label pathLabel = new Label(location);
        pathLabel.setWrapText(true);
        pathLabel.setMaxWidth(420);
        pathLabel.setStyle("-fx-opacity: 0.75; -fx-font-size: 11px;");

        statusLabel.setWrapText(true);
        statusLabel.setMaxWidth(420);

        buildButton.setOnAction(e -> runBuild(false));
        buildButton.setTooltip(new Tooltip("Download and install the Python environment (about 700 MB, once)."));
        rebuildButton.setTooltip(new Tooltip(
                "Delete the environment and install it again, for example after an " + "interrupted download."));
        rebuildButton.setOnAction(e -> runBuild(true));
        closeButton.setOnAction(e -> stage.close());
        closeButton.setCancelButton(true);

        HBox buttons = new HBox(8, buildButton, rebuildButton, closeButton);
        buttons.setAlignment(Pos.CENTER_RIGHT);

        VBox root = new VBox(10, header, about, pathLabel, statusLabel, progressBar, buttons);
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
        boolean built = ApposeUnmixingService.isEnvironmentBuilt();
        statusLabel.setText(
                built
                        ? "Status: the environment is built. Rebuild deletes it and installs it again."
                        : "Status: the environment is not built yet. Build downloads it "
                                + "(several minutes the first time).");
        buildButton.setDisable(built);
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
