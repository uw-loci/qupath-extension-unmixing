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

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.unmixing.analysis.UnmixedEntry;
import qupath.ext.unmixing.run.RunHistory;
import qupath.ext.unmixing.run.RunRecord;
import qupath.ext.unmixing.run.UnmixingPaths;
import qupath.fx.dialogs.Dialogs;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.gui.tools.GuiTools;
import qupath.lib.images.ImageData;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;

/**
 * Unmixing Run History: the project's runs from {@code unmixing/runs/}, with each run's record,
 * rerun script and reference set. Follows the open project and image.
 */
public final class RunHistoryWindow {

    private static final Logger logger = LoggerFactory.getLogger(RunHistoryWindow.class);

    static final String TITLE = "Unmixing Run History";

    private static RunHistoryWindow instance;
    private static Consumer<Path> loadReferencesHandler;

    private final QuPathGUI qupath;
    private final Stage stage = new Stage();
    private final TextField filter = new TextField();
    private final CheckBox thisImageOnly = new CheckBox("Show runs for this image only");
    private final Label note = new Label();
    private final TableView<RunHistory.Row> table = new TableView<>();
    private final TextArea details = new TextArea();
    private final Button openFolder = new Button("Open run folder");
    private final Button rerun = new Button("Show rerun script");
    private final Button loadRefs = new Button("Load its reference set");
    private final Button copy = new Button("Copy details");
    private final Button copyRedacted = new Button("Copy without image names");
    private List<RunHistory.Row> rows = List.of();

    /** Sets what Load its reference set does with the run's copy of the set; null disables the button. */
    public static void setLoadReferencesHandler(Consumer<Path> handler) {
        loadReferencesHandler = handler;
        if (instance != null) {
            Platform.runLater(instance::updateButtons);
        }
    }

    /** Opens the window, or brings it to the front and reloads it. Call on the FX thread. */
    public static void show(QuPathGUI qupath) {
        if (instance == null) {
            instance = new RunHistoryWindow(qupath);
        }
        instance.reload();
        instance.stage.show();
        instance.stage.toFront();
    }

    private RunHistoryWindow(QuPathGUI qupath) {
        this.qupath = qupath;
        filter.setPromptText("Filter");
        filter.setTooltip(new Tooltip("Show only runs with this text in any column."));
        filter.textProperty().addListener((v, o, n) -> applyFilter());
        thisImageOnly.setTooltip(new Tooltip("Show only runs that read or wrote the open image."));
        thisImageOnly.selectedProperty().addListener((v, o, n) -> applyFilter());
        Region topSpacer = new Region();
        HBox.setHgrow(topSpacer, Priority.ALWAYS);
        HBox.setHgrow(filter, Priority.SOMETIMES);
        filter.setPrefWidth(280);
        HBox top = new HBox(10, filter, topSpacer, thisImageOnly);
        top.setAlignment(Pos.CENTER_LEFT);
        note.setWrapText(true);

        table.getColumns().add(column("Started (local)", RunHistory.Row::started, 145));
        table.getColumns().add(column("Run", r -> kindText(r.kind()), 145));
        table.getColumns().add(column("Images", RunHistory.Row::images, 150));
        table.getColumns().add(column("Reference set", RunHistory.Row::referenceSet, 135));
        table.getColumns().add(column("Components", RunHistory.Row::components, 100));
        table.getColumns().add(column("Normalization", RunHistory.Row::normalization, 110));
        table.getColumns().add(column("LUMIC", RunHistory.Row::lumic, 55));
        table.getColumns().add(column("Outcome", RunHistory.Row::outcome, 90));
        table.setPlaceholder(new Label("No unmixing runs in this project yet."));
        table.getSelectionModel().selectedItemProperty().addListener((v, o, n) -> showDetails(n));
        table.setAccessibleText("Unmixing runs");

        details.setEditable(false);
        details.setWrapText(true);
        details.setStyle("-fx-font-family: monospace;");
        details.setAccessibleText("Run details");
        SplitPane split = new SplitPane(table, new VBox(4, new Label("Details"), details));
        VBox.setVgrow(details, Priority.ALWAYS);
        split.setOrientation(Orientation.VERTICAL);
        split.setDividerPositions(0.5);
        VBox.setVgrow(split, Priority.ALWAYS);

        openFolder.setTooltip(new Tooltip("Open this run's folder in the file browser."));
        openFolder.setOnAction(e -> openRunFolder());
        rerun.setTooltip(new Tooltip("Show the script that replays this run."));
        rerun.setOnAction(e -> showRerunScript());
        loadRefs.setOnAction(e -> loadReferences());
        copy.setTooltip(new Tooltip("Copy the run details to the clipboard. They name every image and the "
                + "project folder: use Copy without image names for anything public, such as a GitHub issue."));
        copy.setOnAction(e -> toClipboard(details.getText()));
        copyRedacted.setTooltip(new Tooltip("Copy the run details with image names, file names and folders replaced "
                + "by labels (image 1, <project folder>), for a public bug report. Set, component and class names "
                + "stay: read the text before posting it."));
        copyRedacted.setOnAction(e -> copyWithoutNames());
        Button close = new Button("Close");
        close.setCancelButton(true);
        close.setOnAction(e -> stage.close());
        // The action buttons wrap onto a second line in a narrow window instead of being cut.
        javafx.scene.layout.FlowPane actions =
                new javafx.scene.layout.FlowPane(8, 6, openFolder, rerun, loadRefs, copy, copyRedacted);
        for (Button button : List.of(openFolder, rerun, loadRefs, copy, copyRedacted, close)) {
            button.setMinWidth(Region.USE_PREF_SIZE);
        }
        HBox.setHgrow(actions, Priority.ALWAYS);
        actions.setPrefWrapLength(760);
        HBox buttons = new HBox(8, actions, close);
        buttons.setAlignment(Pos.BOTTOM_LEFT);

        VBox root = new VBox(8, top, note, split, buttons);
        root.setPadding(new Insets(10));
        stage.setScene(new Scene(root, 960, 560));
        stage.setMinWidth(640);
        stage.setMinHeight(360);
        stage.setTitle(TITLE);
        stage.initOwner(qupath.getStage());
        stage.initModality(Modality.NONE);
        // Focus the table, not the filter box, whose prompt text a focused field hides.
        stage.setOnShown(e -> table.requestFocus());

        qupath.projectProperty().addListener((v, o, n) -> {
            if (stage.isShowing()) {
                reload();
            }
        });
        qupath.imageDataProperty().addListener((v, o, n) -> {
            if (stage.isShowing()) {
                applyFilter();
            }
        });
        // Runs finished while the window was in the background show up when it is used again.
        stage.focusedProperty().addListener((v, o, n) -> {
            if (n) {
                reload();
            }
        });
        updateButtons();
    }

    private static TableColumn<RunHistory.Row, String> column(
            String name, Function<RunHistory.Row, String> value, double width) {
        TableColumn<RunHistory.Row, String> c = new TableColumn<>(name);
        c.setCellValueFactory(cd -> new ReadOnlyStringWrapper(value.apply(cd.getValue())));
        c.setPrefWidth(width);
        return c;
    }

    /** The run's kind in words, for the Run column. */
    static String kindText(String kind) {
        return switch (kind == null ? "" : kind) {
            case RunRecord.KIND_UNMIX -> "Unmix";
            case RunRecord.KIND_REFERENCES_FROM_ANNOTATIONS -> "Measure annotations";
            case RunRecord.KIND_REFERENCES_FROM_LIBRARY -> "Curves to references";
            case RunRecord.KIND_CANDIDATE_SPECTRA -> "Find candidates";
            case RunRecord.KIND_MCR_ALS -> "MCR-ALS";
            case RunRecord.KIND_REFERENCES_SAVED -> "Save reference set";
            case RunRecord.KIND_FPBASE_DOWNLOAD -> "FPbase download";
            case RunRecord.KIND_PREVIEW -> "Preview";
            case RunRecord.KIND_LINEAR_CHANNELS -> "Linear channels";
            default -> kind == null ? "" : kind;
        };
    }

    private void reload() {
        Project<BufferedImage> project = qupath.getProject();
        if (project == null) {
            rows = List.of();
            note.setText("Open a project to see its unmixing runs.");
        } else {
            try {
                rows = RunHistory.read(UnmixingPaths.forProject(project));
                note.setText("");
            } catch (IOException e) {
                logger.error("Could not read the unmixing runs: {}", e.getMessage(), e);
                rows = List.of();
                note.setText("Could not read this project's unmixing runs: " + e.getMessage());
            }
        }
        note.setVisible(!note.getText().isEmpty());
        note.setManaged(note.isVisible());
        applyFilter();
    }

    private void applyFilter() {
        String selectedId = selectedRunId();
        ProjectImageEntry<BufferedImage> entry = activeEntry();
        thisImageOnly.setDisable(entry == null);
        boolean byImage = thisImageOnly.isSelected() && entry != null;
        table.getItems()
                .setAll(RunHistory.filter(
                        rows, filter.getText(), byImage ? entry.getID() : null, byImage ? entry.getImageName() : null));
        // An unmixed output selects the run that made it; otherwise keep the selection.
        String wanted = entry != null && UnmixedEntry.isOutput(entry)
                ? entry.getMetadata().get(UnmixedEntry.KEY_RUN)
                : selectedId;
        RunHistory.Row match = null;
        for (RunHistory.Row r : table.getItems()) {
            if (r.runId().equals(wanted)) {
                match = r;
            }
        }
        if (match != null) {
            table.getSelectionModel().select(match);
            table.scrollTo(match);
        } else if (!table.getItems().isEmpty()) {
            table.getSelectionModel().selectFirst();
        } else {
            showDetails(null);
        }
    }

    private String selectedRunId() {
        RunHistory.Row r = table.getSelectionModel().getSelectedItem();
        return r == null ? null : r.runId();
    }

    private ProjectImageEntry<BufferedImage> activeEntry() {
        Project<BufferedImage> project = qupath.getProject();
        ImageData<BufferedImage> data = qupath.getImageData();
        return project == null || data == null ? null : project.getEntry(data);
    }

    private void showDetails(RunHistory.Row row) {
        details.setText(row == null ? "" : row.details());
        updateButtons();
    }

    private void updateButtons() {
        RunHistory.Row r = table.getSelectionModel().getSelectedItem();
        openFolder.setDisable(r == null);
        copy.setDisable(r == null);
        copyRedacted.setDisable(r == null || !r.readable());
        rerun.setDisable(r == null || r.rerunScript() == null);
        boolean canLoad = loadReferencesHandler != null && r != null && r.referencesFile() != null;
        loadRefs.setDisable(!canLoad);
        loadRefs.setTooltip(new Tooltip(
                loadReferencesHandler == null
                        ? "Open this run's reference set. Not available in this version."
                        : "Open this run's reference set."));
    }

    private static void toClipboard(String text) {
        ClipboardContent c = new ClipboardContent();
        c.putString(text);
        Clipboard.getSystemClipboard().setContent(c);
    }

    private void copyWithoutNames() {
        RunHistory.Row r = table.getSelectionModel().getSelectedItem();
        if (r == null) {
            return;
        }
        try {
            RunRecord rec = RunRecord.read(r.runDir().resolve("run.json"));
            toClipboard(RecordRedactor.redact(details.getText(), rec, System.getProperty("user.home")));
            Dialogs.showInfoNotification(TITLE, "Copied without image names. Read it before posting it.");
        } catch (IOException | RuntimeException e) {
            logger.error("Could not read the record of run {}: {}", r.runId(), e.getMessage(), e);
            Dialogs.showErrorMessage(
                    TITLE + " - Error", "Could not read this run's record, so nothing was copied: " + e.getMessage());
        }
    }

    private void openRunFolder() {
        RunHistory.Row r = table.getSelectionModel().getSelectedItem();
        if (r == null) {
            return;
        }
        Path dir = r.runDir();
        Thread t = new Thread(
                () -> {
                    if (!GuiTools.browseDirectory(dir.toFile())) {
                        logger.error("Could not open the run folder {}", dir);
                        Platform.runLater(() -> Dialogs.showWarningNotification(TITLE, "Could not open " + dir));
                    }
                },
                "unmixing-open-run-folder");
        t.setDaemon(true);
        t.start();
    }

    private void showRerunScript() {
        RunHistory.Row r = table.getSelectionModel().getSelectedItem();
        if (r == null || r.rerunScript() == null) {
            return;
        }
        try {
            String script = Files.readString(r.rerunScript(), StandardCharsets.UTF_8);
            ProjectScriptWindow.show(
                    qupath,
                    qupath.getProject(),
                    script,
                    "This script replays run " + r.runId() + ".",
                    "Rerun " + r.runId(),
                    false);
        } catch (IOException e) {
            logger.error("Could not read the rerun script {}: {}", r.rerunScript(), e.getMessage(), e);
            Dialogs.showErrorMessage(TITLE + " - Error", "Could not read the rerun script: " + e.getMessage());
        }
    }

    private void loadReferences() {
        RunHistory.Row r = table.getSelectionModel().getSelectedItem();
        Consumer<Path> handler = loadReferencesHandler;
        if (r != null && r.referencesFile() != null && handler != null) {
            handler.accept(r.referencesFile());
        }
    }
}
