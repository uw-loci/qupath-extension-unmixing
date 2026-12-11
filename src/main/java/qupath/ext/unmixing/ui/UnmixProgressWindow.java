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

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.unmixing.LumicCredits;
import qupath.ext.unmixing.analysis.BatchOutcome;
import qupath.ext.unmixing.analysis.UnmixImageJob;
import qupath.ext.unmixing.analysis.UnmixOutcome;
import qupath.fx.dialogs.Dialogs;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.gui.tools.GuiTools;

/**
 * Shows a running unmixing job and lets the user stop it. Not modal: runs take minutes and the
 * user keeps working. One run at a time.
 */
public final class UnmixProgressWindow {

    private static final Logger logger = LoggerFactory.getLogger(UnmixProgressWindow.class);
    static final String TITLE = "Unmixing Progress";

    private static UnmixProgressWindow current;

    private final QuPathGUI qupath;
    private final UnmixImageJob job;
    private final Stage stage = new Stage();
    private final Label header = new Label();
    private final Label image = new Label();
    private final ProgressBar imageBar = new ProgressBar(0);
    private final Label tiles = new Label("Unmixing tiles: starting...");
    private final ProgressBar tileBar = new ProgressBar(0);
    private final Label time = new Label();
    private final Label step = new Label();
    private final Label counts = new Label();
    private final Label file = new Label();
    private final VBox summary = new VBox(4);
    private final javafx.scene.control.ScrollPane summaryScroll = new javafx.scene.control.ScrollPane(summary);
    private final Button console = new Button("Show Python console");
    private final Button cancel = new Button("Cancel run");
    private final Button openRecord = new Button("Open run record");
    private final Button openImage = new Button("Open unmixed image");
    private final Button close = new Button("Close");
    private final Timeline poll;
    private volatile boolean finished;

    private UnmixProgressWindow(QuPathGUI qupath, UnmixImageJob job, String description) {
        this.qupath = qupath;
        this.job = job;
        header.setText("Run " + job.runId() + "   " + description);
        header.setStyle("-fx-font-weight: bold;");
        image.setText(
                "Checking " + job.targets().size() + " image" + (job.targets().size() == 1 ? "" : "s") + "...");
        imageBar.setMaxWidth(Double.MAX_VALUE);
        tileBar.setMaxWidth(Double.MAX_VALUE);
        file.setWrapText(true);
        file.setStyle("-fx-opacity: 0.8;");
        summaryScroll.setFitToWidth(true);
        summaryScroll.setVisible(false);
        summaryScroll.setManaged(false);
        VBox.setVgrow(summaryScroll, Priority.ALWAYS);

        console.setTooltip(new Tooltip("Show the messages from the Python processes."));
        console.setOnAction(e -> PythonConsoleWindow.getInstance().show());
        cancel.setTooltip(new Tooltip("Stop after the current tile. Finished images are kept."));
        cancel.setOnAction(e -> confirmCancel());
        openRecord.setTooltip(new Tooltip("Open the folder with this run's record and rerun script."));
        openRecord.setOnAction(e -> openRecord());
        openRecord.setVisible(false);
        openRecord.setManaged(false);
        openImage.setTooltip(new Tooltip("Open the new unmixed image in the viewer."));
        openImage.setVisible(false);
        openImage.setManaged(false);
        close.setTooltip(new Tooltip("Close this window."));
        close.setOnAction(e -> stage.close());
        close.setVisible(false);
        close.setManaged(false);

        Label credit = new Label(
                "Abundances computed by LUMIC " + LumicCredits.LUMIC_VERSION
                        + " (CCI, University of Gothenburg). Please cite it: Extensions > Spectral Unmixing > About LUMIC and how to cite it...");
        credit.setWrapText(true);
        credit.setStyle("-fx-font-size: 90%; -fx-opacity: 0.8;");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox buttons = new HBox(8, openRecord, openImage, spacer, console, cancel, close);
        VBox root = new VBox(
                6, header, image, imageBar, tiles, tileBar, time, step, counts, file, summaryScroll, credit, buttons);
        root.setPadding(new Insets(12));
        stage.setScene(new Scene(root, 560, 300));
        stage.setMinWidth(460);
        stage.setMinHeight(260);
        stage.setTitle(TITLE);
        if (qupath != null) {
            stage.initOwner(qupath.getStage());
        }
        stage.initModality(Modality.NONE);
        stage.setOnCloseRequest(e -> {
            if (!finished) {
                // The run keeps going; say where to find the window again.
                Dialogs.showInfoNotification(
                        TITLE, "The run continues. Extensions > Spectral Unmixing > Show run progress reopens this.");
            }
        });
        poll = new Timeline(new KeyFrame(Duration.millis(250), e -> refresh()));
        poll.setCycleCount(Timeline.INDEFINITE);
    }

    /** @return true while a run started from the dialog is going */
    public static boolean isRunning() {
        UnmixProgressWindow w = current;
        return w != null && !w.finished;
    }

    /** @return true when a run has been started in this QuPath session (running or finished) */
    public static boolean hasRun() {
        return current != null;
    }

    /** Brings the latest run's window to the front, if any. */
    public static void showCurrent() {
        UnmixProgressWindow w = current;
        if (w != null) {
            w.stage.show();
            w.stage.toFront();
        }
    }

    /**
     * Opens the window and runs the job on a background thread. Call on the FX thread.
     *
     * @param description reference set, normalization and image count, for the header
     */
    public static void start(QuPathGUI qupath, UnmixImageJob job, String description) {
        UnmixProgressWindow w = new UnmixProgressWindow(qupath, job, description);
        current = w;
        w.stage.show();
        w.poll.play();
        Thread t = new Thread(w::runJob, "unmixing-run-" + job.runId());
        t.setDaemon(true);
        t.start();
    }

    private void runJob() {
        BatchOutcome outcome = null;
        String error = null;
        try {
            outcome = job.run();
        } catch (Exception e) {
            error = e.getMessage() == null ? e.toString() : e.getMessage();
            logger.error("Unmixing run {} failed", job.runId(), e);
        }
        BatchOutcome o = outcome;
        String err = error;
        Platform.runLater(() -> showFinished(o, err));
    }

    private void refresh() {
        UnmixImageJob.Progress p = job.progress();
        NumberFormat nf = NumberFormat.getIntegerInstance();
        if (p.imageIndex() > 0) {
            image.setText("Image " + p.imageIndex() + " of " + p.imageCount() + ": " + p.imageName());
        }
        imageBar.setProgress((p.done() + p.failed() + p.skipped()) / (double) Math.max(1, p.imageCount()));
        counts.setText("Done: " + p.done() + "   Failed: " + p.failed() + "   Skipped: " + p.skipped());
        if (p.tilesTotal() > 0) {
            double f = Math.min(1.0, p.tilesDone() / (double) p.tilesTotal());
            tileBar.setProgress(f);
            tiles.setText(String.format(
                    "Unmixing tiles: %s of %s (%d %%)",
                    nf.format(p.tilesDone()), nf.format(p.tilesTotal()), Math.round(100 * f)));
            if (p.tilesDone() > 0 && p.step() == UnmixImageJob.Step.UNMIXING) {
                long left = (long) (p.imageElapsedMs() * (p.tilesTotal() - p.tilesDone()) / (double) p.tilesDone());
                time.setText(
                        "Elapsed " + duration(p.elapsedMs()) + "; about " + duration(left) + " left for this image");
            } else {
                time.setText("Elapsed " + duration(p.elapsedMs()));
            }
        } else {
            tileBar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
            time.setText("Elapsed " + duration(p.elapsedMs()));
        }
        step.setText("Python processes: " + Math.max(1, p.workers()) + ".  Step: "
                + p.step().text());
        file.setText(p.outputFile() == null ? "" : "Writing " + p.outputFile());
        if (job.isCanceled() && !finished) {
            cancel.setDisable(true);
            tiles.setText("Stopping...");
        }
    }

    private void confirmCancel() {
        Alert alert = new Alert(
                Alert.AlertType.CONFIRMATION,
                "Stop the run? Images already finished stay in the project. The image in progress is "
                        + "discarded and its partial file deleted.",
                new ButtonType("Stop run", ButtonBar.ButtonData.OK_DONE),
                new ButtonType("Keep running", ButtonBar.ButtonData.CANCEL_CLOSE));
        alert.initOwner(stage);
        alert.initModality(Modality.WINDOW_MODAL);
        alert.setTitle("Stop Unmixing Run");
        alert.setHeaderText(null);
        alert.showAndWait().ifPresent(b -> {
            if (b.getButtonData() == ButtonBar.ButtonData.OK_DONE && !finished) {
                job.cancel();
                refresh();
            }
        });
    }

    /**
     * @param o one image's outcome
     * @return its line in the finished window
     */
    static String resultLine(UnmixOutcome o) {
        return switch (o.status()) {
            case "complete" ->
                "[OK]   " + o.imageName()
                        + (o.outputEntryName() == null
                                ? ": " + o.message()
                                : " -> " + o.outputEntryName()
                                        + (o.outputChannels().isEmpty()
                                                ? ""
                                                : ": channels " + String.join(", ", o.outputChannels())
                                                        + " (32-bit abundances)"));
            case "skipped" -> "[SKIP] " + o.imageName() + ": " + o.message();
            case "canceled" -> "[STOP] " + o.imageName() + ": " + o.message();
            default ->
                "[FAIL] " + o.imageName() + ": " + o.message()
                        + " Details: Extensions > Spectral Unmixing > Python console.";
        };
    }

    private void showFinished(BatchOutcome outcome, String error) {
        finished = true;
        poll.stop();
        for (var n : new javafx.scene.Node[] {imageBar, tileBar, tiles, time, step, file, cancel}) {
            n.setVisible(false);
            n.setManaged(false);
        }
        List<String> lines = new ArrayList<>();
        String notify;
        if (outcome == null) {
            lines.add("[FAIL] The run could not start: " + error
                    + " Details: Extensions > Spectral Unmixing > Python console.");
            notify = "Unmixing failed: " + error;
        } else {
            // The message is the summary line, then one WARNING block per image with saturated pixels.
            String[] blocks = outcome.message().split("\n(?=WARNING: )");
            lines.add(blocks[0]);
            for (UnmixOutcome o : outcome.images()) {
                lines.add(resultLine(o));
            }
            for (int i = 1; i < blocks.length; i++) {
                lines.add(blocks[i]);
            }
            notify = blocks[0]
                    + (blocks.length > 1
                            ? " Saturated pixels in " + (blocks.length - 1) + " image(s): see the run window."
                            : "")
                    + " Record: " + outcome.runFolder();
        }
        summary.getChildren().clear();
        for (String line : lines) {
            Label row = new Label(line);
            row.setWrapText(true);
            summary.getChildren().add(row);
        }
        image.setText(outcome != null && "canceled".equals(outcome.status()) ? "Stopped by you." : "Finished.");
        summaryScroll.setVisible(true);
        summaryScroll.setManaged(true);
        javafx.application.Platform.runLater(this::fitHeight);
        openRecord.setVisible(true);
        openRecord.setManaged(true);
        List<UnmixOutcome> made = outcome == null
                ? List.of()
                : outcome.images().stream()
                        .filter(o -> o.isComplete() && o.outputEntryId() != null)
                        .toList();
        if (made.size() == 1 && qupath != null) {
            String id = made.get(0).outputEntryId();
            openImage.setOnAction(e -> openEntry(id));
            openImage.setVisible(true);
            openImage.setManaged(true);
        }
        close.setVisible(true);
        close.setManaged(true);
        close.setDefaultButton(true);
        if (qupath != null) {
            qupath.refreshProject();
        }
        Dialogs.showInfoNotification(TITLE, notify);
    }

    /** Grows the window to show the whole summary, up to 80 % of the screen's height. */
    private void fitHeight() {
        var root = stage.getScene().getRoot();
        root.applyCss();
        root.layout();
        double width = summaryScroll.getViewportBounds().getWidth();
        if (!(width > 0)) {
            width = stage.getScene().getWidth() - 30;
        }
        summaryScroll.setPrefViewportHeight(summary.prefHeight(width));
        root.applyCss();
        root.layout();
        double chrome = stage.getHeight() - stage.getScene().getHeight();
        double want = root.prefHeight(stage.getScene().getWidth()) + (Double.isNaN(chrome) ? 0 : chrome);
        double max = javafx.stage.Screen.getPrimary().getVisualBounds().getHeight() * 0.8;
        if (want > stage.getHeight()) {
            stage.setHeight(Math.min(want, max));
        }
    }

    private void openEntry(String entryId) {
        var project = qupath.getProject();
        var entry = project == null
                ? null
                : project.getImageList().stream()
                        .filter(e -> entryId.equals(e.getID()))
                        .findFirst()
                        .orElse(null);
        if (entry == null) {
            Dialogs.showWarningNotification(TITLE, "The unmixed image is no longer in the open project.");
            return;
        }
        qupath.openImageEntry(entry);
    }

    private void openRecord() {
        var txt = job.paths().runText(job.runId()).toFile();
        if (!txt.exists() || !GuiTools.openFile(txt)) {
            Dialogs.showPlainMessage("Unmixing Run Record", "Run record: " + txt);
        }
    }

    static String duration(long ms) {
        long s = ms / 1000;
        if (s < 60) {
            return s + " s";
        }
        long m = s / 60;
        if (m < 60) {
            return String.format(Locale.ROOT, "%d min %d s", m, s % 60);
        }
        return String.format(Locale.ROOT, "%d h %d min", m / 60, m % 60);
    }
}
