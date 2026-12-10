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
import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Spinner;
import javafx.scene.control.TextField;
import javafx.scene.control.TitledPane;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.unmixing.LumicCredits;
import qupath.ext.unmixing.UnmixingExtension;
import qupath.ext.unmixing.analysis.LinearChannels;
import qupath.ext.unmixing.analysis.LinearEntry;
import qupath.ext.unmixing.analysis.UnmixImageJob;
import qupath.ext.unmixing.analysis.UnmixedEntry;
import qupath.ext.unmixing.analysis.UnmixingSettings;
import qupath.ext.unmixing.check.PreflightReport;
import qupath.ext.unmixing.inputs.ImageExposures;
import qupath.ext.unmixing.inputs.InputCorrection;
import qupath.ext.unmixing.preferences.UnmixingPreferences;
import qupath.ext.unmixing.run.RunRecord;
import qupath.ext.unmixing.run.UnmixingPaths;
import qupath.ext.unmixing.scripting.UnmixingScripts;
import qupath.ext.unmixing.service.ApposeUnmixingService;
import qupath.ext.unmixing.service.WorkerSizing;
import qupath.ext.unmixing.spectra.ReferenceSet;
import qupath.fx.dialogs.Dialogs;
import qupath.fx.dialogs.FileChoosers;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.images.ImageData;
import qupath.lib.objects.hierarchy.events.PathObjectSelectionListener;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;

/**
 * Unmix Images: the current image, its reference set and settings, the live data check, and
 * Run. Not modal, so the viewer stays usable (selecting annotations for the region); it follows
 * the active image. Every action goes through {@link UnmixingScripts}.
 */
public final class UnmixImagesDialog {

    private static final Logger logger = LoggerFactory.getLogger(UnmixImagesDialog.class);
    static final String TITLE = "Unmix Images";

    private static UnmixImagesDialog instance;

    private final QuPathGUI qupath;
    private final Stage stage = new Stage();
    private final Label banner = new Label();
    private final ComboBox<String> refsCombo = new ComboBox<>();
    private final Label refsSummary = new Label();
    private final ComboBox<String> normCombo = new ComboBox<>();
    private final Label normHelp = new Label();
    private final RadioButton scopeCurrent = new RadioButton("Current image");
    private final RadioButton scopeProject = new RadioButton("Project images");
    private final VBox selectorBox = new VBox();
    private ProjectImageSelector selector;
    private Project<BufferedImage> selectorProject;
    private final RadioButton regionImage = new RadioButton("Whole image");
    private final RadioButton regionAnnotations = new RadioButton("Inside selected annotations");
    private final RadioButton regionClass = new RadioButton("Inside annotations of class");
    private final ComboBox<String> classCombo = new ComboBox<>();
    private final Button scriptButton = new Button("Create script...");
    private final Button previewButton = new Button("Preview...");
    private final Button linearButton = new Button("Linear channels...");
    private final Tooltip linearTip = new Tooltip();
    private final Tooltip previewTip = new Tooltip();
    private final Tooltip scriptTip = new Tooltip();
    private final RadioButton planesCurrent = new RadioButton("Current plane");
    private final RadioButton planesAll = new RadioButton("All z-slices and time points");
    private final HBox planesRow;
    private final Label planesLabel = new Label("Planes:");
    private final RadioButton outputImage = new RadioButton("New image with abundance channels (recommended)");
    private final RadioButton outputMeasurements = new RadioButton("Mean abundances as annotation measurements");
    private final TextField nameField = new TextField();
    private final Label nameExample = new Label();
    private final CheckBox residualBox = new CheckBox("Add a residual channel");
    private final CheckBox copyBox = new CheckBox("Copy annotations to the new image");
    private final ComboBox<String> existingCombo = new ComboBox<>();
    private final Spinner<Integer> workersSpinner;
    private final Label workersNote = new Label();
    /** True until the user changes the process count: runs and scripts then use the automatic count. */
    private boolean workersAuto;

    private final ComboBox<String> unfitCombo = new ComboBox<>();
    private final ComboBox<String> offsetCombo = new ComboBox<>();
    private final ComboBox<String> offsetClassCombo = new ComboBox<>();
    private final TextField offsetField = new TextField();
    private final Label exposuresLine = new Label();
    private final Button exposuresButton = new Button("Enter image exposures...");
    private final ComboBox<String> solverCombo = new ComboBox<>();
    private final Label solverHelp = new Label();
    private final Spinner<Integer> rlIterationsSpinner =
            new Spinner<>(1, UnmixingSettings.RL_MAX_ITERATIONS, UnmixingSettings.RL_DEFAULT_ITERATIONS);
    private final TextField rlToleranceField = new TextField();
    private final Label rlIterationsLabel = new Label("Richardson-Lucy iterations (most):");
    private final Label rlToleranceLabel = new Label("Richardson-Lucy tolerance:");
    private final VBox checkRows = new VBox(3);
    private final CheckBox acknowledge = new CheckBox();
    private final Label runOff = new Label();
    private final Button runButton = new Button("Run");
    private final PauseTransition debounce = new PauseTransition(Duration.millis(300));
    private final AtomicLong checkGeneration = new AtomicLong();
    private final PathObjectSelectionListener selectionListener =
            (selected, previous, all) -> Platform.runLater(this::validate);

    private ImageData<BufferedImage> imageData;
    private PreflightReport report;
    private String checkError;
    private ReferenceSet refs;
    private String refsError;
    /** The project the reference list was last filled for. */
    private Project<BufferedImage> listedProject;

    private static final Map<String, String> NORMS = new LinkedHashMap<>();
    private static final Map<String, String> NORM_HELP = new LinkedHashMap<>();

    private static final Map<String, String> SOLVERS = new LinkedHashMap<>();
    private static final Map<String, String> SOLVER_HELP = new LinkedHashMap<>();

    static {
        SOLVERS.put(UnmixingSettings.SOLVER_NNLS, "Least squares, nonnegative (LUMIC)");
        SOLVERS.put(UnmixingSettings.SOLVER_RL, "Poisson, Richardson-Lucy");
        SOLVER_HELP.put(
                UnmixingSettings.SOLVER_NNLS,
                "The best fit if the noise is the same everywhere (the default). LUMIC does the fit.");
        SOLVER_HELP.put(
                UnmixingSettings.SOLVER_RL,
                "The most likely abundances if the noise is photon noise (Kumar et al. 2025). Needs pixel values "
                        + "with any camera offset subtracted; slower on the CPU. See the user guide.");
        NORMS.put("L1", "L1 (sum to 1)");
        NORMS.put("L2", "L2 (length 1)");
        NORMS.put("none", "None (as stored)");
        NORM_HELP.put(
                "L1",
                "Abundance = that component's signal summed over all channels, where the fit is good. Same scale "
                        + "for every component.");
        NORM_HELP.put(
                "L2",
                "Each reference has length 1; abundance = signal along that spectrum. Not comparable between "
                        + "components whose spectra differ in width; use L1 for that.");
        NORM_HELP.put(
                "none",
                "Abundance 1 = as bright as the reference as stored (for annotation references: that region's mean).");
    }

    /** Opens the dialog, or brings it to the front. Call on the FX thread. */
    public static void show(QuPathGUI qupath) {
        if (instance == null) {
            instance = new UnmixImagesDialog(qupath);
        }
        instance.stage.show();
        instance.stage.toFront();
        instance.followImage(qupath.getImageData());
    }

    private UnmixImagesDialog(QuPathGUI qupath) {
        this.qupath = qupath;
        int maxWorkers = Math.max(1, Runtime.getRuntime().availableProcessors() - 1);
        // No reference set yet, so no memory check here; the job checks it when the run starts.
        int initialWorkers = Math.min(
                maxWorkers,
                WorkerSizing.resolve(UnmixingPreferences.getWorkers(), 0, 0).count());
        workersSpinner = new Spinner<>(1, maxWorkers, Math.max(1, initialWorkers));
        workersAuto = UnmixingPreferences.getWorkers() <= 0;
        workersSpinner.setEditable(true);
        workersSpinner.setPrefWidth(80);
        workersSpinner.setMinWidth(Region.USE_PREF_SIZE);

        banner.setMaxWidth(Double.MAX_VALUE);
        banner.setPadding(new Insets(6, 10, 6, 10));
        banner.setWrapText(true);

        // Reference set
        refsCombo.setEditable(true);
        refsCombo.setPrefWidth(320);
        refsCombo.setTooltip(
                new Tooltip("Choose the reference spectra to unmix with. Sets saved in this project are listed."));
        refsCombo.valueProperty().addListener((v, o, n) -> {
            readReferences();
            scheduleCheck();
        });
        refsCombo.setMinWidth(160);
        Button browse = new Button("Browse...");
        browse.setMinWidth(Region.USE_PREF_SIZE);
        browse.setTooltip(
                new Tooltip("Open a reference set from a file, such as one made in LUMIC or another project."));
        browse.setOnAction(e -> browseReferences());
        refsSummary.setWrapText(true);

        // Normalization
        normCombo.getItems().addAll(NORMS.values());
        normCombo.setTooltip(
                new Tooltip("Scale each reference before the fit. This sets what an abundance value means."));
        normCombo.valueProperty().addListener((v, o, n) -> normHelp.setText(NORM_HELP.get(normKey())));
        normHelp.setWrapText(true);

        // Offset and exposures
        offsetCombo.getItems().addAll(OFFSET_NONE, OFFSET_CLASS, OFFSET_TYPED);
        offsetCombo.setValue(OFFSET_NONE);
        offsetCombo.setTooltip(new Tooltip("A value every pixel reads with no light (camera dark level, background "
                + "glow on glass) is subtracted from each channel before the fit."));
        offsetClassCombo.setPromptText("class");
        offsetClassCombo.setTooltip(
                new Tooltip("Draw annotations of this class on background; the median of each channel inside them "
                        + "is the offset, measured on each image."));
        offsetField.setPromptText("e.g. 100, 100, 102");
        offsetField.setTooltip(new Tooltip("One value per channel, in channel order, separated by commas."));
        offsetField.setPrefColumnCount(18);
        offsetClassCombo.managedProperty().bind(offsetClassCombo.visibleProperty());
        offsetField.managedProperty().bind(offsetField.visibleProperty());
        Runnable offsetShown = () -> {
            offsetClassCombo.setVisible(OFFSET_CLASS.equals(offsetCombo.getValue()));
            offsetField.setVisible(OFFSET_TYPED.equals(offsetCombo.getValue()));
        };
        offsetShown.run();
        offsetCombo.valueProperty().addListener((v, o, n) -> {
            offsetShown.run();
            validate();
        });
        offsetClassCombo.valueProperty().addListener((v, o, n) -> validate());
        offsetField.textProperty().addListener((v, o, n) -> validate());
        exposuresLine.setWrapText(true);
        exposuresButton.setMinWidth(Region.USE_PREF_SIZE);
        exposuresButton.setTooltip(new Tooltip("Type this image's exposure per channel when its file does not "
                + "record them. Saved with the project image and used by runs and scripts."));
        exposuresButton.setOnAction(e -> enterExposures());
        // Solver
        solverCombo.getItems().addAll(SOLVERS.values());
        solverCombo.setTooltip(new Tooltip("How the abundances are fit to each pixel."));
        solverCombo.valueProperty().addListener((v, o, n) -> {
            solverHelp.setText(SOLVER_HELP.get(solverKey()));
            boolean rl = UnmixingSettings.SOLVER_RL.equals(solverKey());
            rlIterationsSpinner.setDisable(!rl);
            rlToleranceField.setDisable(!rl);
            rlIterationsLabel.setDisable(!rl);
            rlToleranceLabel.setDisable(!rl);
            scheduleCheck();
            validate();
        });
        solverHelp.setWrapText(true);
        rlIterationsSpinner.setEditable(true);
        rlIterationsSpinner.setPrefWidth(100);
        rlIterationsSpinner.setMinWidth(Region.USE_PREF_SIZE);
        rlIterationsSpinner.setTooltip(new Tooltip("Most Richardson-Lucy iterations for any one pixel."));
        rlToleranceField.setPrefColumnCount(7);
        rlToleranceField.setTooltip(new Tooltip("A pixel stops once an iteration changes its abundances by at most "
                + "this fraction of their sum. 0 = always run every iteration."));
        rlToleranceField.textProperty().addListener((v, o, n) -> validate());

        // Scope
        ToggleGroup scopeGroup = new ToggleGroup();
        scopeCurrent.setToggleGroup(scopeGroup);
        scopeProject.setToggleGroup(scopeGroup);
        scopeCurrent.setTooltip(new Tooltip("Unmix the open image."));
        scopeProject.setTooltip(new Tooltip("Unmix the images checked below."));
        scopeCurrent.setSelected(true);
        scopeGroup.selectedToggleProperty().addListener((v, o, n) -> scopeChanged());

        // Region, planes, output
        ToggleGroup regionGroup = new ToggleGroup();
        regionImage.setToggleGroup(regionGroup);
        regionAnnotations.setToggleGroup(regionGroup);
        regionClass.setToggleGroup(regionGroup);
        Tooltip regionTip =
                new Tooltip("Unmix the whole image, or only the pixels inside these annotations (the rest is 0).");
        regionImage.setTooltip(regionTip);
        regionAnnotations.setTooltip(regionTip);
        regionClass.setTooltip(regionTip);
        classCombo.setPromptText("class");
        classCombo.setTooltip(new Tooltip("Use every area annotation of this class in each image."));
        classCombo.valueProperty().addListener((v, o, n) -> validate());
        regionGroup.selectedToggleProperty().addListener((v, o, n) -> validate());

        ToggleGroup planesGroup = new ToggleGroup();
        planesCurrent.setToggleGroup(planesGroup);
        planesAll.setToggleGroup(planesGroup);
        Tooltip planesTip = new Tooltip("Unmix the plane shown, or every z-slice and time point.");
        planesCurrent.setTooltip(planesTip);
        planesAll.setTooltip(planesTip);
        planesGroup.selectedToggleProperty().addListener((v, o, n) -> scheduleCheck());
        planesRow = new HBox(12, planesCurrent, planesAll);

        ToggleGroup outputGroup = new ToggleGroup();
        outputImage.setToggleGroup(outputGroup);
        outputMeasurements.setToggleGroup(outputGroup);
        outputImage.setTooltip(
                new Tooltip("Add a new project image with one channel per component, ready for cell detection."));
        outputMeasurements.setTooltip(
                new Tooltip("Add each component's mean abundance to the annotations; no new image."));
        outputGroup.selectedToggleProperty().addListener((v, o, n) -> {
            boolean measurements = outputMeasurements.isSelected();
            if (measurements) {
                regionAnnotations.setSelected(true);
            }
            regionImage.setDisable(measurements);
            nameField.setDisable(measurements);
            residualBox.setDisable(measurements);
            copyBox.setDisable(measurements);
            existingCombo.setDisable(measurements);
            updateRefsSummary();
            rerender();
        });

        nameField.setTooltip(new Tooltip("Name of the new image. {image}, {refs} and {date} are filled in."));
        nameField.textProperty().addListener((v, o, n) -> validate());
        nameExample.setStyle("-fx-opacity: 0.75;");
        residualBox.setTooltip(new Tooltip("Add a channel showing what the references could not explain."));
        residualBox.selectedProperty().addListener((v, o, n) -> updateRefsSummary());
        copyBox.setTooltip(new Tooltip("Copy this image's annotations to the new image."));
        existingCombo.getItems().addAll("Update it if nothing changed, else add", "Add another");
        existingCombo.setTooltip(
                new Tooltip("Update: when the image pixels, region, reference values and settings are all the same "
                        + "as for the earlier unmixed image, refresh that image and keep its detections. When "
                        + "anything that changes the pixels differs, add a new image and leave the earlier one "
                        + "and its detections alone. Old files are always kept on disk."));
        existingCombo.valueProperty().addListener((v, o, n) -> rerender());

        // Advanced
        workersSpinner.setTooltip(
                new Tooltip("Run several Python processes at once. Faster above 6 components; uses more memory."));
        workersSpinner.valueProperty().addListener((v, o, n) -> {
            workersAuto = false; // the user chose a number; it is kept and written into scripts
            updateWorkersNote();
        });
        workersNote.setWrapText(true);
        unfitCombo.getItems().addAll("Write 0 and count them", "Leave them empty (NaN)");
        unfitCombo.setTooltip(new Tooltip("Write these pixels as 0 (counted in the record) or leave them empty."));
        GridPane adv = grid();
        adv.addRow(0, labelFor("Python processes:", workersSpinner), new HBox(8, workersSpinner, workersNote));
        adv.addRow(1, labelFor("Pixels that cannot be fit:", unfitCombo), unfitCombo);
        rlIterationsLabel.setLabelFor(rlIterationsSpinner);
        rlIterationsLabel.setMinWidth(Region.USE_PREF_SIZE);
        rlToleranceLabel.setLabelFor(rlToleranceField);
        rlToleranceLabel.setMinWidth(Region.USE_PREF_SIZE);
        rlToleranceField.setMaxWidth(Region.USE_PREF_SIZE);
        adv.addRow(2, rlIterationsLabel, rlIterationsSpinner);
        adv.addRow(3, rlToleranceLabel, rlToleranceField);
        TitledPane advanced = new TitledPane("Advanced", adv);
        advanced.setExpanded(false);

        // Data check
        Button recheck = new Button("Re-check");
        recheck.setTooltip(new Tooltip("Run the data check again."));
        recheck.setOnAction(e -> runCheck());
        Button copy = new Button("Copy report");
        copy.setTooltip(new Tooltip("Copy the data check to the clipboard."));
        copy.setOnAction(e -> {
            ClipboardContent c = new ClipboardContent();
            c.putString(report == null ? "" : report.toText());
            Clipboard.getSystemClipboard().setContent(c);
        });
        acknowledge.setTooltip(new Tooltip("Required to run while the data check shows warnings."));
        acknowledge.selectedProperty().addListener((v, o, n) -> validate());
        acknowledge.setWrapText(true);
        VBox checkBox = new VBox(6, new HBox(8, recheck, copy), checkRows, acknowledge);
        TitledPane check = new TitledPane("Data check", checkBox);
        check.setCollapsible(false);

        // Layout
        GridPane form = grid();
        int r = 0;
        Button edit = new Button("Edit...");
        edit.setMinWidth(Region.USE_PREF_SIZE);
        edit.setTooltip(new Tooltip("Open Reference Spectra to change or build the set."));
        edit.setOnAction(e -> {
            java.nio.file.Path f =
                    refsCombo.getValue() == null || refsCombo.getValue().isBlank() || project() == null
                            ? null
                            : UnmixingPaths.forProject(project()).resolveReferences(refsCombo.getValue());
            if (f != null && java.nio.file.Files.isRegularFile(f)) {
                ReferenceSpectraWindow.showWith(qupath, f);
            } else {
                ReferenceSpectraWindow.show(qupath);
            }
        });
        form.addRow(r++, labelFor("Reference set:", refsCombo), new HBox(8, refsCombo, browse, edit));
        form.add(refsSummary, 1, r++);
        form.addRow(r++, labelFor("Normalize references:", normCombo), normCombo);
        form.add(normHelp, 1, r++);
        form.addRow(r++, labelFor("Solver:", solverCombo), solverCombo);
        form.add(solverHelp, 1, r++);
        HBox offsetRow = new HBox(8, offsetCombo, offsetClassCombo, offsetField);
        offsetRow.setAlignment(Pos.CENTER_LEFT);
        form.addRow(r++, labelFor("Subtract offset:", offsetCombo), offsetRow);
        form.addRow(r++, new Label("Exposures:"), new VBox(4, exposuresLine, exposuresButton));
        form.addRow(r++, new Label("Unmix:"), new HBox(12, scopeCurrent, scopeProject));
        form.add(selectorBox, 1, r++);
        form.addRow(
                r++,
                new Label("Region:"),
                new VBox(4, new HBox(12, regionImage, regionAnnotations), new HBox(8, regionClass, classCombo)));
        form.addRow(r++, planesLabel, planesRow);
        form.addRow(r++, new Label("Output:"), new VBox(4, outputImage, outputMeasurements));
        form.addRow(r++, labelFor("Name:", nameField), new VBox(2, nameField, nameExample));
        FlowPane boxes = new FlowPane(16, 4, residualBox, copyBox);
        // A FlowPane in a GridPane asks for the height it needs at its preferred wrap length (400 by
        // default); these rows fit on one line at the default width, so ask for that.
        boxes.setPrefWrapLength(470);
        form.add(boxes, 1, r++);
        Label existingLabel = new Label("If an unmixed image already exists:");
        existingLabel.setMinWidth(Region.USE_PREF_SIZE);
        existingLabel.setLabelFor(existingCombo);
        existingCombo.setMinWidth(Region.USE_PREF_SIZE);
        FlowPane existingRow = new FlowPane(8, 4, existingLabel, existingCombo);
        existingRow.setAlignment(Pos.CENTER_LEFT);
        existingRow.setPrefWrapLength(470);
        form.add(existingRow, 1, r++);

        VBox center = new VBox(10, form, advanced, check);
        center.setPadding(new Insets(10));
        ScrollPane scroll = new ScrollPane(center);
        scroll.setFitToWidth(true);

        Label credit = new Label(
                "Unmixing by LUMIC (CCI, Univ. of Gothenburg). Please cite LUMIC " + LumicCredits.LUMIC_VERSION + " ");
        credit.setStyle("-fx-font-size: 90%;");
        Hyperlink about = new Hyperlink("(About...)");
        about.setTooltip(new Tooltip("About LUMIC, its authors and how to cite it."));
        about.setOnAction(e -> UnmixingExtension.showAbout());
        HBox creditRow = new HBox(0, credit, about);
        creditRow.setAlignment(Pos.CENTER_LEFT);

        runOff.setWrapText(true);
        runOff.setStyle("-fx-font-weight: bold;");
        runOff.managedProperty().bind(runOff.textProperty().isNotEmpty());
        runOff.visibleProperty().bind(runOff.managedProperty());
        Button cancel = new Button("Cancel");
        cancel.setCancelButton(true);
        cancel.setOnAction(e -> stage.close());
        runButton.setDefaultButton(true);
        runButton.setTooltip(new Tooltip("Start unmixing. Progress opens in its own window."));
        runButton.setOnAction(e -> run());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        scriptButton.setOnAction(e -> createScript());
        previewButton.setOnAction(e -> preview());
        linearButton.setOnAction(e -> linearChannels());
        linearTip.setWrapText(true);
        linearTip.setMaxWidth(420);
        HBox buttons = new HBox(
                8,
                withTooltipWhenOff(previewButton, previewTip),
                withTooltipWhenOff(scriptButton, scriptTip),
                withTooltipWhenOff(linearButton, linearTip),
                spacer,
                cancel,
                runButton);
        VBox bottom = new VBox(6, creditRow, runOff, buttons);
        bottom.setPadding(new Insets(8, 10, 10, 10));

        BorderPane root = new BorderPane(scroll, banner, null, bottom, null);
        stage.setScene(new Scene(root, 720, 760));
        stage.setMinWidth(600);
        stage.setMinHeight(560);
        stage.setTitle(TITLE);
        stage.initOwner(qupath.getStage());
        stage.initModality(Modality.NONE);
        stage.setOnHidden(e -> setImage(null));

        debounce.setOnFinished(e -> runCheck());
        qupath.imageDataProperty().addListener((v, o, n) -> {
            if (stage.isShowing()) {
                followImage(n);
            }
        });
        loadSettings();
    }

    /**
     * Wraps a button so its tooltip also shows while it is off. JavaFX shows no tooltip on a
     * disabled control, so while the button is off the tooltip moves to the wrapper and the button
     * lets the pointer through to it; while it is on, the tooltip sits on the button.
     */
    static StackPane withTooltipWhenOff(Button button, Tooltip tip) {
        StackPane wrap = new StackPane(button);
        Runnable place = () -> {
            boolean off = button.isDisabled();
            button.setMouseTransparent(off);
            if (off) {
                button.setTooltip(null);
                Tooltip.install(wrap, tip);
            } else {
                Tooltip.uninstall(wrap, tip);
                button.setTooltip(tip);
            }
        };
        place.run();
        button.disabledProperty().addListener((v, o, n) -> place.run());
        return wrap;
    }

    /** A form label tied to its control, so screen readers announce it with the control. */
    private static Label labelFor(String text, javafx.scene.Node control) {
        Label l = new Label(text);
        l.setLabelFor(control);
        return l;
    }

    /** Two columns: labels at their full width, controls taking the rest. */
    private static GridPane grid() {
        GridPane g = new GridPane();
        g.setHgap(8);
        g.setVgap(6);
        ColumnConstraints labels = new ColumnConstraints();
        labels.setMinWidth(Region.USE_PREF_SIZE);
        ColumnConstraints controls = new ColumnConstraints();
        controls.setHgrow(Priority.ALWAYS);
        controls.setFillWidth(true);
        g.getColumnConstraints().addAll(labels, controls);
        return g;
    }

    private void loadSettings() {
        Map<String, Object> s = UnmixingPreferences.getDialogSettings();
        normCombo.setValue(NORMS.getOrDefault(UnmixingPreferences.getNormalization(), NORMS.get("L1")));
        normHelp.setText(NORM_HELP.get(normKey()));
        rlIterationsSpinner.getValueFactory().setValue(Math.max(1, UnmixingPreferences.getRlIterations()));
        rlToleranceField.setText(UnmixingSettings.formatTolerance(UnmixingPreferences.getRlTolerance()));
        solverCombo.setValue(SOLVERS.get(UnmixingPreferences.getSolver()));
        ("annotations".equals(s.get("region")) ? regionAnnotations : regionImage).setSelected(true);
        ("all".equals(s.get("planes")) ? planesAll : planesCurrent).setSelected(true);
        ("measurements".equals(s.get("output")) ? outputMeasurements : outputImage).setSelected(true);
        nameField.setText(String.valueOf(s.get("name")));
        residualBox.setSelected(Boolean.TRUE.equals(s.get("residual")));
        copyBox.setSelected(Boolean.TRUE.equals(s.get("copyAnnotations")));
        existingCombo.getSelectionModel().select("add".equals(s.get("existing")) ? 1 : 0);
        unfitCombo.getSelectionModel().select("nan".equals(s.get("nanPolicy")) ? 1 : 0);
        updateWorkersNote();
    }

    private void saveSettings() {
        UnmixingPreferences.setNormalization(normKey());
        UnmixingPreferences.setSolver(solverKey());
        Double tolerance = rlTolerance();
        if (tolerance != null) {
            UnmixingPreferences.setRlStop(rlIterationsSpinner.getValue(), tolerance);
        }
        UnmixingPreferences.setLastReferenceSet(refsCombo.getValue());
        UnmixingPreferences.setDialogSettings(
                regionAnnotations.isSelected() ? "annotations" : "image",
                planesAll.isSelected() ? "all" : "current",
                outputMeasurements.isSelected() ? "measurements" : "image",
                nameField.getText(),
                residualBox.isSelected(),
                copyBox.isSelected(),
                existingCombo.getSelectionModel().getSelectedIndex() == 1 ? "add" : "update",
                unfitCombo.getSelectionModel().getSelectedIndex() == 1 ? "nan" : "zero");
    }

    private String solverKey() {
        for (var e : SOLVERS.entrySet()) {
            if (e.getValue().equals(solverCombo.getValue())) {
                return e.getKey();
            }
        }
        return UnmixingSettings.SOLVER_NNLS;
    }

    /** @return the tolerance typed in, or null when it is not a number from 0 to below 1 */
    private Double rlTolerance() {
        try {
            double t = Double.parseDouble(rlToleranceField.getText().strip());
            return t >= 0 && t < 1 ? t : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private String normKey() {
        for (var e : NORMS.entrySet()) {
            if (e.getValue().equals(normCombo.getValue())) {
                return e.getKey();
            }
        }
        return "L1";
    }

    private void updateWorkersNote() {
        int n = workersSpinner.getValue() == null ? 1 : workersSpinner.getValue();
        String memory = n > 1 ? " Each process uses about 0.3 GB (5 channels) to 0.65 GB (32 channels)." : "";
        workersNote.setText(
                workersAuto
                        ? "Automatic: " + n + " on this computer (fewer if memory is short). One is enough for up to "
                                + "6 components; more help above 6." + memory
                        : "One is enough for up to 6 components; more help above 6." + memory);
    }

    private void followImage(ImageData<BufferedImage> data) {
        setImage(data);
        refreshReferenceList();
        refreshProjectParts();
        boolean stack = data != null
                && (data.getServer().nZSlices() > 1 || data.getServer().nTimepoints() > 1);
        planesRow.setVisible(stack);
        planesRow.setManaged(stack);
        planesLabel.setVisible(stack);
        planesLabel.setManaged(stack);
        String name = data == null ? null : imageName(data);
        banner.setText(name == null ? "Open an image or a project first." : "Current image: " + name);
        runCheck();
    }

    private void setImage(ImageData<BufferedImage> data) {
        if (imageData != null) {
            imageData.getHierarchy().getSelectionModel().removePathObjectSelectionListener(selectionListener);
        }
        imageData = data;
        if (data != null) {
            data.getHierarchy().getSelectionModel().addPathObjectSelectionListener(selectionListener);
        }
    }

    private String imageName(ImageData<BufferedImage> data) {
        ProjectImageEntry<BufferedImage> e = entry(data);
        return e != null ? e.getImageName() : data.getServer().getMetadata().getName();
    }

    private Project<BufferedImage> project() {
        return qupath.getProject();
    }

    private ProjectImageEntry<BufferedImage> entry(ImageData<BufferedImage> data) {
        Project<BufferedImage> p = project();
        return p == null || data == null ? null : p.getEntry(data);
    }

    private void refreshReferenceList() {
        Project<BufferedImage> p = project();
        boolean projectChanged = p != listedProject;
        listedProject = p;
        String keep = setName(
                setToShow(refsCombo.getValue(), UnmixingPreferences.getLastReferenceSet(), p != null, projectChanged));
        List<String> items = new ArrayList<>();
        if (p != null) {
            Path dir = UnmixingPaths.forProject(p).references();
            if (Files.isDirectory(dir)) {
                try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "*.json")) {
                    files.forEach(f -> items.add(setName(f.getFileName().toString())));
                } catch (IOException e) {
                    logger.error("Could not list the reference sets in {}: {}", dir, e.getMessage(), e);
                }
            }
        }
        items.sort(String::compareToIgnoreCase);
        if (keep != null && !keep.isBlank() && !items.contains(keep)) {
            items.add(0, keep);
        }
        refsCombo.getItems().setAll(items);
        refsCombo.setValue(keep == null || keep.isBlank() ? null : keep);
        readReferences();
    }

    /**
     * The reference set the list shows. A set name means a file in the project's references
     * folder, so without a project only a file path (chosen with Browse...) is shown. When the
     * project changes, the remembered set replaces the one chosen for the previous project.
     *
     * @param current the value in the list now
     * @param remembered the set used last ({@code unmixing.lastReferenceSet})
     */
    static String setToShow(String current, String remembered, boolean hasProject, boolean projectChanged) {
        String keep = current == null || current.isBlank() || projectChanged ? remembered : current;
        if (keep == null || keep.isBlank()) {
            return null;
        }
        if (!hasProject && !isAbsolutePath(keep)) {
            return null;
        }
        return keep;
    }

    private static boolean isAbsolutePath(String value) {
        try {
            return Path.of(value).isAbsolute();
        } catch (java.nio.file.InvalidPathException e) {
            return false;
        }
    }

    private void browseReferences() {
        Project<BufferedImage> p = project();
        File dir = p != null ? UnmixingPaths.forProject(p).references().toFile() : null;
        File f = FileChoosers.promptForFile(
                stage,
                "Reference set",
                dir != null && dir.isDirectory() ? dir : null,
                FileChoosers.createExtensionFilter("Reference sets (*.json)", "*.json"));
        if (f == null) {
            return;
        }
        String value = f.getAbsolutePath();
        if (dir != null
                && f.toPath()
                        .toAbsolutePath()
                        .normalize()
                        .getParent()
                        .equals(dir.toPath().toAbsolutePath().normalize())) {
            value = setName(f.getName());
        }
        if (!refsCombo.getItems().contains(value)) {
            refsCombo.getItems().add(0, value);
        }
        refsCombo.setValue(value);
    }

    /**
     * A set in the project's references folder is shown by its name, as Reference Spectra and the
     * new image's name show it; ".json" can be left off when resolving it.
     */
    private static String setName(String value) {
        if (value == null || value.contains("/") || value.contains("\\")) {
            return value;
        }
        return value.toLowerCase(java.util.Locale.ROOT).endsWith(".json")
                ? value.substring(0, value.length() - 5)
                : value;
    }

    private Path resolveReferences(String value) {
        Project<BufferedImage> p = project();
        return p != null
                ? UnmixingPaths.forProject(p).resolveReferences(value)
                : Path.of(value).toAbsolutePath();
    }

    private void readReferences() {
        String v = refsCombo.getValue();
        refs = null;
        refsError = null;
        if (v == null || v.isBlank()) {
            refsSummary.setText("No reference set chosen.");
        } else {
            try {
                refs = ReferenceSet.read(resolveReferences(v));
                updateRefsSummary();
            } catch (java.nio.file.NoSuchFileException e) {
                refsError = e.getMessage();
                refsSummary.setText("No reference set named " + v + " here. Choose one from the list, or build one "
                        + "with Edit... (Reference Spectra).");
            } catch (IOException | RuntimeException e) {
                refsError = e.getMessage();
                refsSummary.setText("Could not read the reference set " + v + ": " + e.getMessage()
                        + ". Is it a LUMIC reference file?");
            }
        }
        validate();
    }

    /** Shows the chosen set's components and channels, and what the output will hold. */
    private void updateRefsSummary() {
        if (refs == null) {
            return;
        }
        List<String> names = new ArrayList<>();
        for (int i = 0; i < refs.nComponents(); i++) {
            names.add(refs.displayName(i));
        }
        refsSummary.setText(
                referenceSummary(names, refs.nChannels(), residualBox.isSelected(), outputImage.isSelected()));
    }

    /**
     * @param names component names
     * @param nChannels the set's channel count
     * @param residual whether a residual channel is added
     * @param imageOutput true for a new image, false for annotation measurements
     * @return the line shown under the reference set
     */
    static String referenceSummary(List<String> names, int nChannels, boolean residual, boolean imageOutput) {
        String set = String.format(
                Locale.ROOT, "%d components: %s; %d channels.", names.size(), String.join(", ", names), nChannels);
        if (!imageOutput) {
            return set + " Each annotation gets the mean abundance of each component.";
        }
        if (residual) {
            return String.format(
                    Locale.ROOT,
                    "%s The new image gets %d channels: the %d components, then Residual.",
                    set,
                    names.size() + 1,
                    names.size());
        }
        return String.format(Locale.ROOT, "%s The new image gets %d channels, one per component.", set, names.size());
    }

    static final String OFFSET_NONE = "None";
    static final String OFFSET_CLASS = "Median of background annotations of class";
    static final String OFFSET_TYPED = "Typed per channel";

    /**
     * @param image the image's exposures, or null when not read (no image)
     * @param refs the reference set, or null
     * @return the read-only Exposures line: what was found for the image and for the set
     */
    static String exposureLine(ImageExposures image, ReferenceSet refs) {
        StringBuilder sb = new StringBuilder();
        if (image != null) {
            sb.append("Image: ");
            if (image.known()) {
                double[] ms = image.ms();
                double lo = java.util.Arrays.stream(ms).min().orElse(0);
                double hi = java.util.Arrays.stream(ms).max().orElse(0);
                sb.append(
                                lo == hi
                                        ? InputCorrection.num(lo, 4) + " ms in every channel"
                                        : InputCorrection.num(lo, 4) + "-" + InputCorrection.num(hi, 4)
                                                + " ms per channel")
                        .append(" (")
                        .append(sourceText(image.source()))
                        .append("). ");
            } else {
                String why = image.source().startsWith("unknown: ")
                        ? image.source().substring("unknown: ".length())
                        : image.source();
                sb.append("not known (").append(why).append("). ");
            }
        }
        if (refs != null) {
            double[][] recorded = refs.componentExposuresMs();
            boolean[] free = refs.componentExposureFree();
            int known = 0;
            int nFree = 0;
            List<String> none = new ArrayList<>();
            for (int i = 0; i < free.length; i++) {
                if (free[i]) {
                    nFree++;
                } else if (recorded[i] != null) {
                    known++;
                } else {
                    none.add(refs.displayName(i));
                }
            }
            int k = refs.nComponents();
            sb.append("Reference set: ");
            if (nFree == k) {
                sb.append(k)
                        .append(" exposure-free curve")
                        .append(k == 1 ? "" : "s")
                        .append('.');
            } else {
                sb.append(
                        known == k
                                ? "recorded for all " + k + " components"
                                : "recorded for " + known + " of " + k + " components");
                if (nFree > 0) {
                    sb.append("; ").append(nFree).append(" exposure-free curve").append(nFree == 1 ? "" : "s");
                }
                if (!none.isEmpty()) {
                    sb.append("; none for ").append(String.join(", ", none));
                }
                sb.append('.');
            }
        }
        return sb.toString().strip();
    }

    private static String sourceText(String source) {
        if (ImageExposures.SOURCE_IM3.equals(source)) {
            return "from the .im3 file";
        }
        if (ImageExposures.SOURCE_OME.equals(source)) {
            return "from the file's OME metadata";
        }
        if (ImageExposures.SOURCE_METADATA.equals(source)) {
            return "entered for this image";
        }
        return source;
    }

    /**
     * @param choice {@link #OFFSET_NONE}, {@link #OFFSET_CLASS} or {@link #OFFSET_TYPED}
     * @param typed the typed values
     * @param cls the chosen background class, or null
     * @param nChannels the open image's channel count, or -1 when several images are run
     * @param hasClass whether the open image has an area annotation of {@code cls}
     * @return why Run is off because of the offset, or null
     */
    static String offsetProblem(String choice, String typed, String cls, int nChannels, boolean hasClass) {
        if (OFFSET_CLASS.equals(choice)) {
            if (cls == null || cls.isBlank()) {
                return "choose the class of the background annotations for the offset.";
            }
            if (nChannels > 0 && !hasClass) {
                return "this image has no area annotation of class " + cls + " for the offset; draw one on background.";
            }
            return null;
        }
        if (OFFSET_TYPED.equals(choice)) {
            double[] v;
            try {
                v = InputCorrection.numbers(typed, "offset");
            } catch (IllegalArgumentException e) {
                return typed == null || typed.isBlank()
                        ? "type the offset, one value per channel."
                        : "the offset must be numbers separated by commas.";
            }
            if (nChannels > 0 && v.length != nChannels) {
                return String.format(
                        Locale.ROOT, "type one offset value per channel (%d channels; %d given).", nChannels, v.length);
            }
        }
        return null;
    }

    /**
     * @param key {@code L1}, {@code L2} or {@code none}
     * @return the line shown under the normalization choice
     */
    static String normHelp(String key) {
        return NORM_HELP.get(key);
    }

    private void scheduleCheck() {
        debounce.playFromStart();
    }

    private void runCheck() {
        long gen = checkGeneration.incrementAndGet();
        ImageData<BufferedImage> data = imageData;
        String refsValue = refsCombo.getValue();
        report = null;
        checkError = null;
        acknowledge.setSelected(false);
        acknowledge.setVisible(false);
        acknowledge.setManaged(false);
        if (isProjectMode()) {
            List<String> names = selectedNames();
            if (refsValue == null || refsValue.isBlank() || names.isEmpty()) {
                showRows(List.of(names.isEmpty() ? "Select at least one image." : "Choose a reference set."));
                validate();
                return;
            }
            showRows(List.of("Checking " + names.size() + " images..."));
            exposuresLine.setText(exposureLine(null, refs)
                    + " Each image's exposures are read when it runs; the data check names any that differ.");
            exposuresButton.setDisable(true);
            validate();
            Project<BufferedImage> proj = project();
            String solver = solverKey();
            Thread t = new Thread(
                    () -> {
                        PreflightReport r;
                        try {
                            r = UnmixingScripts.check(proj, names, refsValue, solver);
                        } catch (RuntimeException ex) {
                            logger.error("Data check failed: {}", ex.getMessage(), ex);
                            Platform.runLater(() -> showCheckFailure(gen, ex));
                            return;
                        }
                        Platform.runLater(() -> {
                            if (gen == checkGeneration.get()) {
                                showReport(r);
                            }
                        });
                    },
                    "unmixing-data-check");
            t.setDaemon(true);
            t.start();
            return;
        }
        exposuresButton.setDisable(data == null || entry(data) == null);
        if (data == null || refsValue == null || refsValue.isBlank()) {
            showRows(List.of(data == null ? "Open an image or a project first." : "Choose a reference set."));
            exposuresLine.setText(
                    data == null ? "" : exposureLine(UnmixingScripts.imageExposures(project(), data), null));
            validate();
            return;
        }
        showRows(List.of("Checking..."));
        validate();
        Project<BufferedImage> p = project();
        ProjectImageEntry<BufferedImage> e = entry(data);
        String planes = planesAll.isSelected() ? "all" : "current";
        ReferenceSet set = refs;
        String solver = solverKey();
        Thread t = new Thread(
                () -> {
                    PreflightReport r;
                    try {
                        String line = exposureLine(UnmixingScripts.imageExposures(p, data), set);
                        Platform.runLater(() -> {
                            if (gen == checkGeneration.get()) {
                                exposuresLine.setText(line);
                            }
                        });
                        r = UnmixingScripts.checkImage(p, e, data, refsValue, planes, solver);
                    } catch (RuntimeException ex) {
                        logger.error("Data check failed: {}", ex.getMessage(), ex);
                        Platform.runLater(() -> showCheckFailure(gen, ex));
                        return;
                    }
                    Platform.runLater(() -> {
                        if (gen == checkGeneration.get()) {
                            showReport(r);
                        }
                    });
                },
                "unmixing-data-check");
        t.setDaemon(true);
        t.start();
    }

    private void showCheckFailure(long gen, RuntimeException ex) {
        if (gen != checkGeneration.get()) {
            return;
        }
        checkError = ex.getMessage() == null ? ex.toString() : ex.getMessage();
        showRows(List.of("[FAIL] The data check failed: " + checkError + ". Details are in the QuPath log."));
        validate();
    }

    private void showReport(PreflightReport r) {
        report = r;
        List<String> lines = new ArrayList<>(List.of(r.toText().split("\n")));
        ProjectImageEntry<BufferedImage> e = entry(imageData);
        Project<BufferedImage> p = project();
        if (isProjectMode() && outputImage.isSelected() && refs != null) {
            long n = selector.getSelectedEntries().stream()
                    .filter(x -> !UnmixedEntry.findExisting(p, x.getID(), refs.name())
                            .isEmpty())
                    .count();
            if (n > 0) {
                lines.add(
                        String.format(
                                "[NOTE]    %d image%s already ha%s an unmixed image; %s.",
                                n,
                                n == 1 ? "" : "s",
                                n == 1 ? "s" : "ve",
                                existingCombo.getSelectionModel().getSelectedIndex() == 1
                                        ? "another will be added"
                                        : (n == 1 ? "it is" : "they are")
                                                + " updated if nothing that affects the pixels changed, else a new one is added"));
            }
        } else if (!isProjectMode()
                && outputImage.isSelected()
                && p != null
                && e != null
                && refs != null
                && !UnmixedEntry.findExisting(p, e.getID(), refs.name()).isEmpty()) {
            lines.add(
                    existingCombo.getSelectionModel().getSelectedIndex() == 1
                            ? "[NOTE]    This image already has an unmixed image; another will be added."
                            : "[NOTE]    This image already has an unmixed image. It is updated if nothing that "
                                    + "changes the pixels differs; otherwise a new one is added beside it.");
        }
        showRows(lines);
        long warnings = r.rows().stream()
                .filter(row -> row.severity() == PreflightReport.Severity.WARNING)
                .count();
        acknowledge.setText(
                "I have read the " + warnings + " warning" + (warnings == 1 ? "" : "s") + " and want to run anyway");
        acknowledge.setVisible(warnings > 0);
        acknowledge.setManaged(warnings > 0);
        validate();
    }

    /** Shows the current report again after a setting that only changes its notes. */
    private void rerender() {
        if (report != null) {
            boolean ack = acknowledge.isSelected();
            showReport(report);
            acknowledge.setSelected(ack);
        } else {
            validate();
        }
    }

    private void showRows(List<String> lines) {
        checkRows.getChildren().clear();
        for (String line : lines) {
            Label l = new Label(line);
            l.setWrapText(true);
            checkRows.getChildren().add(l);
        }
    }

    /** Sets Run on or off and says why it is off. */
    private void validate() {
        String why = whyOff();
        runButton.setDisable(why != null);
        runOff.setText(why == null ? "" : "Run is off: " + why);
        String imageName = imageData == null ? null : imageName(imageData);
        boolean warn = report != null && report.hasWarnings() && !acknowledge.isSelected();
        boolean refused = !isProjectMode() && report != null && imageName != null && report.isRefused(imageName);
        String warnText = refused
                ? "   [REFUSED] This image cannot be unmixed with this set; see the data check"
                : warn ? "   [WARNING] Warnings need your acknowledgment" : "";
        if (isProjectMode()) {
            banner.setText("Project: " + selector.getSelectedCount() + " of " + selector.getTotalCount()
                    + " images selected" + warnText);
        } else {
            banner.setText(
                    imageName == null ? "Open an image or a project first." : "Current image: " + imageName + warnText);
        }
        String color = refused ? "#f2a29b" : warn ? "#f0c36d" : isProjectMode() ? "#a8d5a2" : "#9cc3e6";
        banner.setStyle("-fx-background-color: " + color + "; -fx-text-fill: black;");
        String noPreview = whyNoPreview();
        previewButton.setDisable(noPreview != null);
        previewTip.setText(
                noPreview == null
                        ? "Unmix a small region now and show the result without saving it."
                        : "Preview is off: " + noPreview);
        String noLinear = whyNoLinear();
        linearButton.setDisable(noLinear != null || linearBusy);
        linearTip.setText(
                noLinear == null
                        ? "Add an entry whose channels QuPath computes from this image with fixed weights (the "
                                + "pseudo-inverse of the references). No file is written. Linear and unconstrained: "
                                + "values can be negative, and they are not Run's result."
                        : "Linear channels are off: " + noLinear);
        String noScript = whyNoScript();
        scriptButton.setDisable(noScript != null);
        scriptTip.setText(
                noScript == null
                        ? "Make a script that repeats these settings, to save or run later."
                        : "Create script is off: " + noScript);
        String template = nameField.getText() == null ? "" : nameField.getText();
        nameExample.setText(
                imageName == null
                        ? ""
                        : "e.g. \""
                                + template.replace("{image}", imageName)
                                        .replace("{refs}", refs == null ? "refs" : refs.name())
                                        .replace("{date}", LocalDate.now().toString())
                                + "\"");
    }

    private String whyOff() {
        if (UnmixProgressWindow.isRunning()) {
            return "a run is in progress (Extensions > Spectral Unmixing > Show run progress).";
        }
        if (UnmixingSettings.SOLVER_RL.equals(solverKey()) && rlTolerance() == null) {
            return "enter a Richardson-Lucy tolerance from 0 to below 1 (Advanced).";
        }
        if (isProjectMode()) {
            String why = whyNoScript();
            if (why != null) {
                return why;
            }
            if (report == null) {
                return checkError != null ? "the data check failed; press Re-check." : "the data check is running.";
            }
            if (report.imagesToRun().isEmpty()) {
                return "every selected image is refused by the data check.";
            }
            if (report.hasWarnings() && !acknowledge.isSelected()) {
                return "check the box to confirm you have read the warnings.";
            }
            return offsetProblem(offsetCombo.getValue(), offsetField.getText(), offsetClassCombo.getValue(), -1, false);
        }
        if (imageData == null) {
            return "open an image first.";
        }
        if (project() == null) {
            return "open a project first.";
        }
        if (entry(imageData) == null) {
            return "the open image is not in the project.";
        }
        if (refs == null) {
            return refsError != null ? "the reference set cannot be read." : "choose a reference set.";
        }
        if (report == null) {
            return checkError != null ? "the data check failed; press Re-check." : "the data check is running.";
        }
        if (report.isRefused(imageName(imageData))) {
            return "this image is refused by the data check.";
        }
        if (report.hasWarnings() && !acknowledge.isSelected()) {
            return "check the box to confirm you have read the warnings.";
        }
        if (regionAnnotations.isSelected()
                && UnmixingScripts.selectedAreaAnnotations(imageData).isEmpty()) {
            return "select at least one area annotation, or choose Whole image.";
        }
        if (regionClass.isSelected()
                && (classCombo.getValue() == null || classCombo.getValue().isBlank())) {
            return "choose the annotation class.";
        }
        if (outputImage.isSelected()
                && (nameField.getText() == null || nameField.getText().isBlank())) {
            return "enter a name for the new image.";
        }
        String cls = offsetClassCombo.getValue();
        boolean hasClass = cls != null
                && imageData.getHierarchy().getAnnotationObjects().stream()
                        .anyMatch(a -> a.getROI() != null
                                && a.getROI().isArea()
                                && a.getPathClass() != null
                                && cls.equals(a.getPathClass().toString()));
        return offsetProblem(
                offsetCombo.getValue(),
                offsetField.getText(),
                cls,
                imageData.getServer().nChannels(),
                hasClass);
    }

    private Map<String, Object> options() {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("normalization", normKey());
        o.put("residual", residualBox.isSelected() ? "rms" : "none");
        o.put("nanPolicy", unfitCombo.getSelectionModel().getSelectedIndex() == 1 ? "nan" : "zero");
        if (UnmixingSettings.SOLVER_RL.equals(solverKey())) {
            o.put("solver", UnmixingSettings.SOLVER_RL);
            o.put("rlIterations", rlIterationsSpinner.getValue());
            Double tolerance = rlTolerance();
            o.put("rlTolerance", tolerance == null ? UnmixingSettings.RL_DEFAULT_TOLERANCE : tolerance);
        }
        o.put("planes", planesAll.isSelected() ? "all" : "current");
        var viewer = qupath.getViewer();
        o.put("z", viewer == null ? 0 : Math.max(0, viewer.getZPosition()));
        o.put("t", viewer == null ? 0 : Math.max(0, viewer.getTPosition()));
        o.put("region", regionImage.isSelected() ? "image" : "annotations");
        o.put("regionClass", regionClass.isSelected() && classCombo.getValue() != null ? classCombo.getValue() : "");
        o.put("output", outputMeasurements.isSelected() ? "measurements" : "image");
        o.put("name", nameField.getText());
        o.put("copyAnnotations", copyBox.isSelected());
        o.put("existing", existingCombo.getSelectionModel().getSelectedIndex() == 1 ? "add" : "update");
        o.put("workers", workersAuto ? 0 : workersSpinner.getValue());
        o.putAll(inputOptions(offsetCombo.getValue(), offsetClassCombo.getValue(), offsetField.getText()));
        o.put("trigger", RunRecord.TRIGGER_DIALOG);
        return o;
    }

    /**
     * The offset options for the choice in the dialog, shared by Run and Linear channels.
     *
     * @param choice the Subtract offset choice
     * @param offsetClass the background class, or null
     * @param typed the typed offset values
     * @return {@code offsetClass} or {@code offset}, or nothing for None
     */
    static Map<String, Object> inputOptions(String choice, String offsetClass, String typed) {
        Map<String, Object> o = new LinkedHashMap<>();
        if (OFFSET_CLASS.equals(choice) && offsetClass != null) {
            o.put("offsetClass", offsetClass);
        } else if (OFFSET_TYPED.equals(choice)) {
            o.put("offset", typed);
        }
        return o;
    }

    private void run() {
        validate();
        if (runButton.isDisabled()) {
            return;
        }
        if (!ApposeUnmixingService.isEnvironmentBuilt() && !confirmSetup()) {
            return;
        }
        ImageData<BufferedImage> data = imageData;
        Map<String, Object> options = options();
        UnmixImageJob job;
        int count = 1;
        try {
            if (isProjectMode()) {
                // The open image runs on its live data (not saved behind the viewer); the others are
                // read, unmixed and saved one by one.
                ProjectImageEntry<BufferedImage> open = data == null ? null : entry(data);
                List<UnmixImageJob.Target> targets = new ArrayList<>();
                for (ProjectImageEntry<BufferedImage> e : selector.getSelectedEntries()) {
                    targets.add(new UnmixImageJob.Target(e, e.equals(open) ? data : null, null));
                }
                count = targets.size();
                job = UnmixingScripts.createJob(project(), targets, refsCombo.getValue(), options, null);
            } else {
                job = UnmixingScripts.createJob(
                        project() != null && entry(data) != null ? project() : null,
                        entry(data),
                        data,
                        refsCombo.getValue(),
                        options,
                        UnmixingScripts.selectedAreaAnnotations(data),
                        null);
            }
        } catch (IOException | IllegalArgumentException e) {
            showError(e);
            return;
        }
        if (workersSpinner.getValue() != null && !workersAuto) {
            UnmixingPreferences.setWorkers(workersSpinner.getValue());
        }
        saveSettings();
        String description = refs.name() + ", " + normKey() + ", " + count + " image" + (count == 1 ? "" : "s");
        stage.close();
        UnmixProgressWindow.start(qupath, job, description);
    }

    private boolean isProjectMode() {
        return scopeProject.isSelected() && project() != null && selector != null;
    }

    private List<String> selectedNames() {
        List<String> names = new ArrayList<>();
        if (selector != null) {
            selector.getSelectedEntries().forEach(e -> names.add(e.getImageName()));
        }
        return names;
    }

    /** Settings problems that also stop Create script; null when the settings are complete. */
    private String whyNoPreview() {
        return previewBlocker(
                project() != null,
                isProjectMode(),
                imageData != null,
                refs != null,
                refsError,
                refs == null ? 0 : refs.nChannels(),
                imageData == null ? 0 : imageData.getServer().nChannels(),
                imageData == null
                        ? 0
                        : UnmixingScripts.selectedAreaAnnotations(imageData).size());
    }

    /**
     * Why Preview is off, or null when it can run. Preview writes a run record into the project,
     * so it needs one, like Run and Create script.
     */
    static String previewBlocker(
            boolean hasProject,
            boolean projectMode,
            boolean hasImage,
            boolean refsRead,
            String refsError,
            int refsChannels,
            int imageChannels,
            int selectedAreas) {
        if (!hasProject) {
            return "open a project first.";
        }
        if (projectMode) {
            return "preview works on the current image; choose Current image.";
        }
        if (!hasImage) {
            return "open an image first.";
        }
        if (!refsRead) {
            return refsError != null ? "the reference set cannot be read." : "choose a reference set.";
        }
        if (refsChannels != imageChannels) {
            return "the reference set does not have this image's channels.";
        }
        if (selectedAreas > 1) {
            return "select one area annotation, or none to preview the visible part of the viewer.";
        }
        return null;
    }

    /** True while linear channels are being made. */
    private boolean linearBusy;

    private String whyNoLinear() {
        return linearBlocker(
                project() != null,
                isProjectMode(),
                imageData != null,
                imageData != null && entry(imageData) != null,
                refs != null,
                refsError,
                refs == null ? 0 : refs.nComponents(),
                refs == null ? 0 : refs.nChannels(),
                imageData == null ? 0 : imageData.getServer().nChannels());
    }

    /** Why Linear channels is off, or null when it can run. */
    static String linearBlocker(
            boolean hasProject,
            boolean projectMode,
            boolean hasImage,
            boolean inProject,
            boolean refsRead,
            String refsError,
            int components,
            int refsChannels,
            int imageChannels) {
        if (!hasProject) {
            return "open a project first.";
        }
        if (projectMode) {
            return "linear channels are made for the current image; choose Current image.";
        }
        if (!hasImage) {
            return "open an image first.";
        }
        if (!inProject) {
            return "the open image is not in the project.";
        }
        if (!refsRead) {
            return refsError != null ? "the reference set cannot be read." : "choose a reference set.";
        }
        if (refsChannels != imageChannels) {
            return "the reference set does not have this image's channels.";
        }
        if (components > imageChannels) {
            return String.format(
                    java.util.Locale.ROOT,
                    "the set has %d components and the image %d channels. A linear result needs at least as many "
                            + "channels as components; with fewer, many mixes fit each pixel equally well. Run "
                            + "writes the unmixed image to a file with the default solver instead.",
                    components,
                    imageChannels);
        }
        return null;
    }

    /** Asks, then adds the linear-channels entry in the background and reports what was made. */
    private void linearChannels() {
        if (whyNoLinear() != null || linearBusy) {
            return;
        }
        ButtonType compareType = new ButtonType("Add and compare", ButtonBar.ButtonData.OK_DONE);
        ButtonType onlyType = new ButtonType("Add only", ButtonBar.ButtonData.OTHER);
        Alert alert = new Alert(
                Alert.AlertType.CONFIRMATION,
                LinearChannels.ABOUT + "\n\nThe set has " + refs.nComponents() + " components and the image "
                        + imageData.getServer().nChannels() + " channels. \"Add and compare\" also unmixes a "
                        + "sample of pixels with the default solver and reports, per component, how many linear "
                        + "values are negative and how closely they follow the solver's result (Pearson r).",
                compareType,
                onlyType,
                ButtonType.CANCEL);
        alert.initOwner(stage);
        alert.initModality(Modality.WINDOW_MODAL);
        alert.setTitle(TITLE + " - Linear channels");
        alert.setHeaderText("Add linear, unconstrained channels (no file)?");
        alert.getDialogPane().setPrefWidth(560);
        ButtonType choice = alert.showAndWait().orElse(ButtonType.CANCEL);
        if (choice != compareType && choice != onlyType) {
            return;
        }
        boolean compare = choice == compareType;
        if (compare && !ApposeUnmixingService.isEnvironmentBuilt() && !confirmSetup()) {
            compare = false;
        }
        Project<BufferedImage> project = project();
        ImageData<BufferedImage> data = imageData;
        String references = refsCombo.getValue();
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("normalization", normKey());
        var viewer = qupath.getViewer();
        options.put("z", viewer == null ? 0 : Math.max(0, viewer.getZPosition()));
        options.put("t", viewer == null ? 0 : Math.max(0, viewer.getTPosition()));
        options.put("copyAnnotations", copyBox.isSelected());
        options.putAll(inputOptions(offsetCombo.getValue(), offsetClassCombo.getValue(), offsetField.getText()));
        options.put("trigger", RunRecord.TRIGGER_DIALOG);
        options.put(LinearEntry.OPTION_COMPARE, compare);
        linearBusy = true;
        linearButton.setText("Adding...");
        stage.getScene().setCursor(javafx.scene.Cursor.WAIT);
        validate();
        Thread worker = new Thread(
                () -> {
                    try {
                        LinearEntry.Created made =
                                UnmixingScripts.linearChannels(project, data, references, options, null);
                        Platform.runLater(() -> {
                            linearDone();
                            qupath.refreshProject();
                            Dialogs.builder()
                                    .owner(stage)
                                    .title(TITLE + " - Linear channels added")
                                    .contentText(made.summary())
                                    .alertType(Alert.AlertType.INFORMATION)
                                    .resizable()
                                    .show();
                        });
                    } catch (IOException | RuntimeException e) {
                        Platform.runLater(() -> {
                            linearDone();
                            showError(e);
                        });
                    }
                },
                "unmixing-linear-channels");
        worker.setDaemon(true);
        worker.start();
    }

    private void linearDone() {
        linearBusy = false;
        linearButton.setText("Linear channels...");
        stage.getScene().setCursor(null);
        validate();
    }

    private void preview() {
        if (whyNoPreview() != null) {
            return;
        }
        try {
            UnmixPreviewWindow.Area area = UnmixPreviewWindow.areaFromViewer(qupath, imageData);
            UnmixPreviewWindow.start(qupath, project(), imageData, refsCombo.getValue(), options(), area);
        } catch (IllegalArgumentException e) {
            showError(e);
        }
    }

    private String whyNoScript() {
        if (project() == null) {
            return "open a project first.";
        }
        if (UnmixingSettings.SOLVER_RL.equals(solverKey()) && rlTolerance() == null) {
            return "enter a Richardson-Lucy tolerance from 0 to below 1 (Advanced).";
        }
        if (refs == null) {
            return refsError != null ? "the reference set cannot be read." : "choose a reference set.";
        }
        if (isProjectMode()) {
            if (selector.getSelectedCount() == 0) {
                return "select at least one image.";
            }
            if (regionAnnotations.isSelected()) {
                return "for project images, choose Whole image or Inside annotations of class.";
            }
        } else if (imageData == null || entry(imageData) == null) {
            return "the open image is not in the project.";
        }
        if (regionClass.isSelected()
                && (classCombo.getValue() == null || classCombo.getValue().isBlank())) {
            return "choose the annotation class.";
        }
        if (outputImage.isSelected()
                && (nameField.getText() == null || nameField.getText().isBlank())) {
            return "enter a name for the new image.";
        }
        if (isProjectMode() && outputImage.isSelected() && !nameField.getText().contains("{image}")) {
            return "the name must contain {image}, or the new images would share one name.";
        }
        return null;
    }

    private void scopeChanged() {
        // Without a project, Current image is forced; that is not the user's choice to remember.
        if (project() != null) {
            UnmixingPreferences.setScope(scopeProject.isSelected() ? "project" : "current");
        }
        applyScope();
        runCheck();
    }

    private void applyScope() {
        boolean project = scopeProject.isSelected();
        selectorBox.setVisible(project);
        selectorBox.setManaged(project);
        regionAnnotations.setDisable(project);
        regionClass.setDisable(!project);
        classCombo.setDisable(!project);
        if (project && regionAnnotations.isSelected()) {
            regionImage.setSelected(true);
        }
        if (!project && regionClass.isSelected()) {
            regionImage.setSelected(true);
        }
    }

    /** Rebuilds the image list when the project changed, and the class list. */
    private void refreshProjectParts() {
        Project<BufferedImage> p = project();
        scopeProject.setDisable(p == null);
        if (p == null && scopeProject.isSelected()) {
            scopeCurrent.setSelected(true);
        }
        if (p != selectorProject) {
            selectorProject = p;
            selector = null;
            selectorBox.getChildren().clear();
            if (p != null) {
                List<ProjectImageEntry<BufferedImage>> inputs = new ArrayList<>();
                for (ProjectImageEntry<BufferedImage> e : p.getImageList()) {
                    if (!UnmixedEntry.isOutput(e)) {
                        inputs.add(e);
                    }
                }
                selector = new ProjectImageSelector(p, inputs);
                selector.selectedCountProperty().addListener((v, o, n) -> scheduleCheck());
                selectorBox.getChildren().add(selector);
                ("project".equals(UnmixingPreferences.getScope()) ? scopeProject : scopeCurrent).setSelected(true);
            }
        }
        String keep = classCombo.getValue();
        List<String> classes = new ArrayList<>();
        qupath.getAvailablePathClasses().forEach(pc -> {
            if (pc != null && pc.getName() != null) {
                classes.add(pc.toString());
            }
        });
        classCombo.getItems().setAll(classes);
        classCombo.setValue(keep);
        String keepOffset = offsetClassCombo.getValue();
        List<String> offsetClasses = new ArrayList<>(classes);
        if (imageData != null) {
            imageData.getHierarchy().getAnnotationObjects().stream()
                    .filter(a -> a.getROI() != null && a.getROI().isArea() && a.getPathClass() != null)
                    .map(a -> a.getPathClass().toString())
                    .distinct()
                    .sorted()
                    .filter(c -> !offsetClasses.contains(c))
                    .forEach(offsetClasses::add);
        }
        offsetClassCombo.getItems().setAll(offsetClasses);
        offsetClassCombo.setValue(keepOffset);
        applyScope();
    }

    private void createScript() {
        String why = whyNoScript();
        if (why != null) {
            return;
        }
        List<String> names =
                isProjectMode() ? selectedNames() : List.of(entry(imageData).getImageName());
        Map<String, Object> options = options();
        // options() already writes workers 0 (automatic) unless the user changed the count.
        // Run needs the warnings acknowledged; a script made without that skips the warned images.
        options.put("failOnWarnings", report != null && report.hasWarnings() && !acknowledge.isSelected());
        if (!isProjectMode() && regionAnnotations.isSelected()) {
            Dialogs.showWarningNotification(
                    TITLE, "A script cannot reuse a selection; it unmixes the whole image unless a class is chosen.");
            options.put("region", "image");
        }
        try {
            String script = UnmixingScripts.projectScript(project(), names, refsCombo.getValue(), options);
            ProjectScriptWindow.show(qupath, project(), script, names.size());
        } catch (IOException | IllegalArgumentException e) {
            showError(e);
        }
    }

    /** Logs at ERROR, then shows the message, owned by this dialog. */
    /** Asks for the open image's exposures and saves them with its project entry (empty removes them). */
    private void enterExposures() {
        ImageData<BufferedImage> data = imageData;
        ProjectImageEntry<BufferedImage> e = entry(data);
        if (data == null || e == null) {
            return;
        }
        int c = data.getServer().nChannels();
        String current = e.getMetadata().getOrDefault(ImageExposures.KEY_METADATA, "");
        javafx.scene.control.TextInputDialog d = new javafx.scene.control.TextInputDialog(current.replace(",", ", "));
        d.initOwner(stage);
        d.setTitle(TITLE + " - Image exposures");
        d.setHeaderText("Exposure of each of the " + c + " channels of " + e.getImageName()
                + ", in milliseconds, separated by commas.\nLeave empty to use what the file records.");
        d.getEditor().setPrefColumnCount(40);
        d.showAndWait().ifPresent(text -> {
            try {
                List<Double> ms = text.isBlank()
                        ? null
                        : java.util.Arrays.stream(InputCorrection.numbers(text, "exposures"))
                                .boxed()
                                .toList();
                UnmixingScripts.setImageExposures(project(), e, ms);
                runCheck();
            } catch (IOException | RuntimeException ex) {
                showError(ex);
            }
        });
    }

    private void showError(Exception e) {
        String msg = e.getMessage() == null ? e.toString() : e.getMessage();
        logger.error("{}: {}", TITLE, msg, e);
        Dialogs.builder()
                .owner(stage)
                .title(TITLE + " - Error")
                .contentText(msg)
                .alertType(Alert.AlertType.ERROR)
                .show();
    }

    private boolean confirmSetup() {
        Alert alert = new Alert(
                Alert.AlertType.CONFIRMATION,
                "Unmixing needs its Python environment, which is not set up yet. Download about 700 MB now "
                        + "(several minutes, once)?",
                new ButtonType("Set up and run", ButtonBar.ButtonData.OK_DONE),
                ButtonType.CANCEL);
        alert.initOwner(stage);
        alert.initModality(Modality.WINDOW_MODAL);
        alert.setTitle("Spectral Unmixing Setup");
        alert.setHeaderText(null);
        return alert.showAndWait()
                .map(b -> b.getButtonData() == ButtonBar.ButtonData.OK_DONE)
                .orElse(false);
    }
}
