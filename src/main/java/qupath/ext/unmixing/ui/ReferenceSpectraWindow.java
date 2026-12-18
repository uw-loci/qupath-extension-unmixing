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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import javafx.application.Platform;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.chart.LineChart;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Spinner;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputDialog;
import javafx.scene.control.TitledPane;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.control.cell.CheckBoxTableCell;
import javafx.scene.control.cell.TextFieldTableCell;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Line;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.unmixing.LumicCredits;
import qupath.ext.unmixing.UnmixingExtension;
import qupath.ext.unmixing.check.ImageFacts;
import qupath.ext.unmixing.model.JobOutcome;
import qupath.ext.unmixing.preferences.UnmixingPreferences;
import qupath.ext.unmixing.refs.AnnotationReferences;
import qupath.ext.unmixing.refs.CandidateSearch;
import qupath.ext.unmixing.refs.LibraryReferences;
import qupath.ext.unmixing.refs.ReferenceBuilders;
import qupath.ext.unmixing.refs.ReferenceDraft;
import qupath.ext.unmixing.refs.ReferenceRuns;
import qupath.ext.unmixing.refs.ScriptRunner;
import qupath.ext.unmixing.run.RunHistory;
import qupath.ext.unmixing.run.RunRecord;
import qupath.ext.unmixing.run.UnmixingPaths;
import qupath.ext.unmixing.service.ApposeEnvLocation;
import qupath.ext.unmixing.service.ApposeUnmixingService;
import qupath.ext.unmixing.spectra.DetectorSpec;
import qupath.ext.unmixing.spectra.FpbaseClient;
import qupath.ext.unmixing.spectra.ReferenceSet;
import qupath.ext.unmixing.spectra.SpectrumCache;
import qupath.fx.dialogs.Dialogs;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.images.ImageData;
import qupath.lib.objects.PathObject;
import qupath.lib.objects.hierarchy.events.PathObjectSelectionListener;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;

/**
 * The Reference Spectra window (02a section 2): build a reference set from annotations, from
 * fluorophore curves or from the image itself (MCR-ALS), look at it, and save it with LUMIC's
 * writer. Not modal; follows the active image.
 */
public final class ReferenceSpectraWindow {

    private static final Logger logger = LoggerFactory.getLogger(ReferenceSpectraWindow.class);

    static final String TITLE = "Reference Spectra";

    /** Help text on the From annotations tab. */
    static final String ANNOTATION_HELP = "Draw each annotation on a region that holds only one dye (a single-stained "
            + "control, or an unstained region for autofluorescence). The mean spectrum of its pixels becomes "
            + "the reference. On a section stained with many dyes such regions rarely exist: a reference that "
            + "holds other dyes too makes that dye's abundances too bright, by about 1 / its share of the "
            + "region's light. Use single-stain control slides then.";

    /** Tooltip of the This image's channels detector choice. */
    private static final Map<String, String> TAB_TIPS = Map.of(
            "From annotations", "Measure references from annotated single-stain areas.",
            "From fluorophore curves", "Build references from published emission curves.",
            "Find in image", "Find spectra in the image itself, then refine them with MCR-ALS.");

    static final String CURVES_IMAGE_TIP =
            "Use this image's channel wavelengths. Spectral detectors only; filter channels need control slides.";

    private static final String[] COLORS = {
        "#E69F00",
        "#56B4E9",
        "#009E73",
        "#F0E442",
        "#0072B2",
        "#D55E00",
        "#CC79A7",
        // Okabe-Ito black, white on a dark theme so the line stays visible
        "ladder(-fx-background, #f0f0f0 49%, #000000 50%)"
    };
    /** Names of {@link #COLORS} for screen readers. */
    private static final String[] COLOR_NAMES = {
        "orange", "sky blue", "bluish green", "yellow", "blue", "vermilion", "reddish purple", "black or white"
    };

    private static final String[] DASHES = {"", "8 5", "2 4"};
    /** Dark red on a light theme, light red on a dark one (contrast above 4.5:1 on both). */
    private static final String ERROR_TEXT = "-fx-text-fill: ladder(-fx-background, #ff8a80 49%, #a8281c 50%);";

    private static final String CONSENT = "Find and Download connect to https://www.fpbase.org. The first Find "
            + "fetches FPbase's list of emission spectra (what you type is not sent); Download sends only the "
            + "number of the spectrum you choose. Both are cached on this computer, and the run record notes the "
            + "source address and date.";

    private static ReferenceSpectraWindow instance;

    private final QuPathGUI qupath;
    private final Stage stage = new Stage();
    private final ReferenceDraft draft = new ReferenceDraft();
    private final ObservableList<Row> rows = FXCollections.observableArrayList();
    private final TableView<Row> table = new TableView<>(rows);
    private final Label banner = new Label();
    private final ComboBox<String> setCombo = new ComboBox<>();
    private final Label unsaved = new Label();
    private final Label matchLine = new Label();
    private final Label errors = new Label();
    private final Button saveButton = new Button("Save");
    private final CheckBox withoutNames = new CheckBox("Without image names");
    private final LineChart<Number, Number> chart = new LineChart<>(new NumberAxis(), new NumberAxis());
    private final ComboBox<String> yScale = new ComboBox<>();
    private final ComboBox<String> xAxis = new ComboBox<>();
    private final Label status = new Label();
    private final ProgressBar progress = new ProgressBar(0);
    private final Button cancelTask = new Button("Cancel");
    private final List<Button> taskButtons = new ArrayList<>();

    // From annotations
    private final RadioButton useSelected = new RadioButton("Selected");
    private final RadioButton useClass = new RadioButton("All with class");
    private final ComboBox<String> classCombo = new ComboBox<>();
    private final Label foundLabel = new Label();
    private final RadioButton perAuto = new RadioButton("Automatic");
    private final RadioButton perClass = new RadioButton("One component per class");
    private final RadioButton perAnnotation = new RadioButton("One component per annotation");
    private final CheckBox brighterHalf = new CheckBox("Use only the brighter half of the pixels in each annotation");
    private final CheckBox skipSaturated = new CheckBox("Skip pixels at the image's maximum value (saturated)");

    // From curves
    private final RadioButton detImage = new RadioButton("This image's channels");
    private final RadioButton detProfile = new RadioButton("ZEISS LSM 980, 32 channels (LUMIC profile, idealized)");
    private final Label detImageNote = new Label();
    private final TextField curveFilter = new TextField();
    private final ObservableList<CurveRow> curves = FXCollections.observableArrayList();
    private final TableView<CurveRow> curveTable = new TableView<>();
    private final Label cacheLabel = new Label();
    private double[] typedCenters;

    // Find in image
    private final RadioButton sampleSelected = new RadioButton("Selected annotations");
    private final RadioButton sampleWhole = new RadioButton("Whole image");
    private final Spinner<Integer> pixelsSpinner = new Spinner<>(1000, CandidateSearch.MAX_PIXELS, 50_000, 5000);
    private final Spinner<Integer> componentsSpinner = new Spinner<>(1, 32, 4);
    private final RadioButton startCandidates = new RadioButton("Candidates found in the image");
    private final RadioButton startChecked = new RadioButton("The checked components above");
    private final Spinner<Integer> npcSpinner = new Spinner<>(2, CandidateSearch.MAX_NPC, 4);
    private final Spinner<Double> noiseSpinner = new Spinner<>(0.0, 50.0, 1.0, 0.5);
    private final Spinner<Integer> itersSpinner = new Spinner<>(1, 1000, 50);
    private final Spinner<Double> tolSpinner = new Spinner<>(0.001, 10.0, 0.1, 0.05);
    private final Label mcrResult = new Label();

    private final PathObjectSelectionListener selectionListener =
            (selected, previous, all) -> Platform.runLater(this::updateFound);
    private ImageData<BufferedImage> imageData;
    private ImageFacts facts;
    private Path loadedFile;
    private boolean dirty;
    private volatile Thread taskThread;
    private final AtomicBoolean taskCanceled = new AtomicBoolean();
    /** True while a step waits for the Python environment to be built or started. */
    private volatile boolean settingUp;

    private CandidateSearch.Sample lastSample;
    private double[][] lastCandidates;

    /** A component as the table shows it. */
    static final class Row {
        final ReferenceDraft.Component component;
        final SimpleBooleanProperty include;
        final SimpleStringProperty name;

        Row(ReferenceDraft.Component c) {
            component = c;
            include = new SimpleBooleanProperty(c.included());
            name = new SimpleStringProperty(c.name());
        }
    }

    /** A curve in the curve list. */
    static final class CurveRow {
        final SpectrumCache.Curve curve;
        final SimpleBooleanProperty checked = new SimpleBooleanProperty();

        CurveRow(SpectrumCache.Curve curve) {
            this.curve = curve;
        }
    }

    /** Shows the window (one per QuPath). Call on the FX thread. */
    public static void show(QuPathGUI qupath) {
        if (instance == null) {
            instance = new ReferenceSpectraWindow(qupath);
        }
        instance.stage.show();
        instance.stage.toFront();
        instance.followImage(qupath.getImageData());
    }

    /** Shows the window with a saved set loaded (Run history, Unmix Images). */
    public static void showWith(QuPathGUI qupath, Path file) {
        show(qupath);
        instance.load(file);
    }

    private ReferenceSpectraWindow(QuPathGUI qupath) {
        this.qupath = qupath;
        banner.setMaxWidth(Double.MAX_VALUE);
        banner.setPadding(new Insets(6, 10, 6, 10));
        banner.setStyle("-fx-background-color: #9cc3e6; -fx-text-fill: black;");

        setCombo.setEditable(true);
        setCombo.setPrefWidth(260);
        setCombo.setPromptText("name of the set");
        setCombo.setTooltip(
                new Tooltip("Choose the reference spectra to unmix with. Sets saved in this project are listed."));
        setCombo.setOnAction(e -> {
            String v = setCombo.getValue();
            if (v != null && project() != null) {
                Path f = UnmixingPaths.forProject(project()).references().resolve(v + ".json");
                if (Files.isRegularFile(f) && !f.equals(loadedFile) && confirmDiscard()) {
                    load(f);
                }
            }
            validate();
        });
        setCombo.getEditor().textProperty().addListener((v, o, n) -> validate());
        Button loadButton = new Button("Load...");
        loadButton.setTooltip(
                new Tooltip("Open a reference set from a file, such as one made in LUMIC or another project."));
        loadButton.setOnAction(e -> chooseAndLoad());
        saveButton.setTooltip(new Tooltip("Save the checked components as a reference set in this project."));
        saveButton.setOnAction(e -> save(false));
        Button saveAs = new Button("Save as...");
        saveAs.setTooltip(new Tooltip("Save the checked components under a new name, keeping the set you loaded."));
        saveAs.setOnAction(e -> save(true));
        unsaved.setStyle("-fx-font-weight: bold;");
        withoutNames.setTooltip(
                new Tooltip("Leave out image, file and annotation names, to share the set. Component names stay."));
        withoutNames.setSelected(
                Boolean.parseBoolean(UnmixingPreferences.getReferenceSetting("refs.withoutNames", "false")));
        withoutNames
                .selectedProperty()
                .addListener(
                        (v, o, n) -> UnmixingPreferences.setReferenceSetting("refs.withoutNames", String.valueOf(n)));
        Label setLabel = new Label("Reference set:");
        setLabel.setMinWidth(Region.USE_PREF_SIZE);
        setCombo.setMinWidth(120); // the name box gives way first in a narrow window
        for (javafx.scene.control.Control c : List.of(loadButton, saveButton, saveAs, withoutNames)) {
            c.setMinWidth(Region.USE_PREF_SIZE);
        }
        HBox setRow = new HBox(8, setLabel, setCombo, loadButton, saveButton, saveAs, withoutNames, unsaved);
        setRow.setAlignment(Pos.CENTER_LEFT);
        matchLine.setTooltip(new Tooltip(
                "Compares the set with the open image: channel count, and wavelengths when both have them."));
        errors.setStyle(ERROR_TEXT);
        errors.setWrapText(true);
        for (Label l : List.of(matchLine, errors)) {
            l.managedProperty().bind(l.textProperty().isNotEmpty());
            l.visibleProperty().bind(l.managedProperty());
        }
        VBox top = new VBox(4, banner, setRow, matchLine, errors);
        top.setPadding(new Insets(0, 0, 4, 0));
        VBox.setMargin(setRow, new Insets(4, 10, 0, 10));
        VBox.setMargin(matchLine, new Insets(0, 10, 0, 10));
        VBox.setMargin(errors, new Insets(0, 10, 0, 10));

        SplitPane split = new SplitPane(componentPane(), chartPane());
        split.setDividerPositions(0.42);
        TabPane tabs = new TabPane(annotationsTab(), curvesTab(), findTab());
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        progress.setPrefWidth(160);
        progress.setVisible(false);
        cancelTask.setDisable(true);
        cancelTask.setOnAction(e -> cancelRunningTask());
        cancelTask.setTooltip(new Tooltip("Stop the running step. Its Python process is restarted."));
        status.setWrapText(true);
        HBox statusRow = new HBox(8, status, progress, cancelTask);
        statusRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(status, Priority.ALWAYS);
        status.setMaxWidth(Double.MAX_VALUE);
        // Long messages wrap onto more lines instead of ending in "...".
        status.setMinHeight(Region.USE_PREF_SIZE);
        cancelTask.setMinWidth(Region.USE_PREF_SIZE);
        VBox addBox = new VBox(4, new Label("Add components:"), tabs, statusRow);
        addBox.setPadding(new Insets(4, 10, 0, 10));
        SplitPane vertical = new SplitPane(split, addBox);
        vertical.setOrientation(Orientation.VERTICAL);
        vertical.setDividerPositions(0.45);

        Label credit = new Label(
                "Unmixing by LUMIC (CCI, Univ. of Gothenburg). Please cite LUMIC " + LumicCredits.LUMIC_VERSION + " ");
        credit.setStyle("-fx-font-size: 90%;");
        Hyperlink about = new Hyperlink("(About...)");
        about.setTooltip(new Tooltip("About LUMIC, its authors and how to cite it."));
        about.setOnAction(e -> UnmixingExtension.showAbout());
        Button close = new Button("Close");
        close.setTooltip(new Tooltip("Close this window. Asks first if the set is not saved."));
        close.setCancelButton(true);
        close.setOnAction(e -> {
            if (confirmDiscard()) {
                stage.hide();
            }
        });
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox bottom = new HBox(0, credit, about, spacer, close);
        bottom.setAlignment(Pos.CENTER_LEFT);
        bottom.setPadding(new Insets(6, 10, 8, 10));

        // Set in reading order: BorderPane's children order is the Tab order.
        BorderPane root = new BorderPane();
        root.setTop(top);
        root.setCenter(vertical);
        root.setBottom(bottom);
        stage.setScene(new Scene(root, 980, 760));
        stage.setMinWidth(760);
        stage.setMinHeight(520);
        stage.setTitle(TITLE);
        stage.initOwner(qupath.getStage());
        stage.initModality(Modality.NONE);
        stage.setOnCloseRequest(e -> {
            if (!confirmDiscard()) {
                e.consume();
            }
        });
        qupath.imageDataProperty().addListener((v, o, n) -> {
            if (stage.isShowing()) {
                followImage(n);
            }
        });
        qupath.projectProperty().addListener((v, o, n) -> {
            refreshSetList();
            refreshCurves();
        });
        refreshSetList();
        refreshCurves();
        refresh();
    }

    // ---------------------------------------------------------------- layout

    /**
     * A tab whose options scroll and whose action row stays at the bottom, visible at any window
     * size. The options fill the height when there is room (tables grow), and scroll when not.
     */
    private static Tab tab(String title, Region content, javafx.scene.Node actions) {
        ScrollPane sp = new ScrollPane(content);
        sp.setFitToWidth(true);
        sp.setFitToHeight(true);
        BorderPane.setMargin(actions, new Insets(6, 0, 2, 0));
        Tab t = new Tab(title, new BorderPane(sp, null, null, actions, null));
        t.setTooltip(new Tooltip(TAB_TIPS.get(title)));
        return t;
    }

    private VBox componentPane() {
        table.setEditable(true);
        TableColumn<Row, Boolean> inc = new TableColumn<>("");
        inc.setCellValueFactory(c -> c.getValue().include);
        inc.setCellFactory(CheckBoxTableCell.forTableColumn(inc));
        inc.setPrefWidth(32);
        TableColumn<Row, String> name = new TableColumn<>("Name");
        name.setCellValueFactory(c -> c.getValue().name);
        name.setCellFactory(TextFieldTableCell.forTableColumn());
        name.setOnEditCommit(e -> {
            e.getRowValue().name.set(e.getNewValue());
            e.getRowValue().component.setName(e.getNewValue());
            markDirty();
        });
        name.setPrefWidth(150);
        TableColumn<Row, String> source = new TableColumn<>("Source");
        source.setCellValueFactory(
                c -> new SimpleStringProperty(c.getValue().component.sourceLabel()));
        source.setPrefWidth(120);
        TableColumn<Row, Integer> color = new TableColumn<>("Chart line");
        color.setCellValueFactory(c -> new javafx.beans.property.SimpleObjectProperty<>(rows.indexOf(c.getValue())));
        color.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(Integer index, boolean empty) {
                super.updateItem(index, empty);
                if (empty || index == null || index < 0) {
                    setGraphic(null);
                    return;
                }
                Line line = new Line(0, 0, 36, 0);
                line.setStrokeWidth(3);
                line.setStyle(lineStyle(index));
                line.setAccessibleText(COLOR_NAMES[index % COLOR_NAMES.length] + " " + dashName(index) + " line");
                setGraphic(line);
            }
        });
        color.setPrefWidth(76);
        table.getColumns().setAll(List.of(inc, name, source, color));
        Label placeholder = new Label("No components yet. Add them with the tabs below.");
        placeholder.setWrapText(true);
        placeholder.setPadding(new Insets(0, 8, 0, 8));
        table.setPlaceholder(placeholder);
        table.setTooltip(new Tooltip("Checked components are saved and unmixed. Double-click a name to rename it."));

        Button rename = new Button("Rename");
        rename.setTooltip(new Tooltip("Rename the selected component."));
        rename.setOnAction(e -> renameSelected());
        Button up = new Button("Up");
        up.setTooltip(new Tooltip("Move it up; order sets the output channel order."));
        up.setOnAction(e -> move(-1));
        Button down = new Button("Down");
        down.setTooltip(new Tooltip("Move it down."));
        down.setOnAction(e -> move(1));
        Button remove = new Button("Remove");
        remove.setTooltip(new Tooltip("Remove it from the set."));
        remove.setOnAction(e -> {
            Row r = table.getSelectionModel().getSelectedItem();
            if (r != null) {
                draft.components().remove(r.component);
                markDirty();
                refresh();
            }
        });
        VBox box = new VBox(6, new Label("Components"), table, new HBox(6, rename, up, down, remove));
        VBox.setVgrow(table, Priority.ALWAYS);
        box.setPadding(new Insets(6));
        return box;
    }

    private VBox chartPane() {
        chart.setCreateSymbols(false);
        chart.setAnimated(false);
        chart.setLegendVisible(false);
        chart.setAccessibleText("Reference spectra chart");
        yScale.getItems().setAll("As stored", "Normalized L1", "Normalized L2");
        yScale.setValue("As stored");
        yScale.setTooltip(
                new Tooltip("Show the curves as stored, or scaled the way the chosen normalization scales " + "them."));
        yScale.setOnAction(e -> refreshChart());
        xAxis.getItems().setAll("Wavelength (nm)", "Channel number");
        xAxis.setValue("Wavelength (nm)");
        xAxis.setTooltip(new Tooltip("Plot against wavelength (needs wavelengths) or channel number."));
        xAxis.setOnAction(e -> refreshChart());
        HBox controls = new HBox(8, new Label("y:"), yScale, new Label("x:"), xAxis);
        controls.setAlignment(Pos.CENTER_LEFT);
        VBox box = new VBox(4, controls, chart);
        VBox.setVgrow(chart, Priority.ALWAYS);
        box.setPadding(new Insets(6));
        return box;
    }

    private Tab annotationsTab() {
        ToggleGroup use = new ToggleGroup();
        useSelected.setToggleGroup(use);
        useClass.setToggleGroup(use);
        useSelected.setSelected(true);
        useSelected.setTooltip(new Tooltip("Measure the annotations selected in the viewer."));
        useClass.setTooltip(new Tooltip("Measure every annotation of this class on this image."));
        use.selectedToggleProperty().addListener((v, o, n) -> updateFound());
        classCombo.setOnAction(e -> updateFound());
        classCombo.setTooltip(new Tooltip("Use every area annotation of this class."));
        ToggleGroup group = new ToggleGroup();
        perAuto.setToggleGroup(group);
        perClass.setToggleGroup(group);
        perAnnotation.setToggleGroup(group);
        perAuto.setTooltip(
                new Tooltip("One component per class if every annotation has one; otherwise one per annotation."));
        perClass.setTooltip(new Tooltip(
                "Pool all annotations of a class into one reference. Every annotation " + "needs a class."));
        perAnnotation.setTooltip(new Tooltip("Make a separate reference from each annotation."));
        String g = UnmixingPreferences.getReferenceSetting("refs.grouping", AnnotationReferences.GROUP_AUTO);
        (AnnotationReferences.GROUP_ANNOTATION.equals(g)
                        ? perAnnotation
                        : AnnotationReferences.GROUP_CLASS.equals(g) ? perClass : perAuto)
                .setSelected(true);
        brighterHalf.setTooltip(
                new Tooltip("Ignore the dimmer half of each annotation's pixels, where noise dominates."));
        skipSaturated.setTooltip(
                new Tooltip("Leave out pixels at the image's maximum value; their spectra are clipped."));
        skipSaturated.setSelected(true);
        TitledPane advanced = new TitledPane("Advanced", new VBox(4, brighterHalf, skipSaturated));
        advanced.setExpanded(false);
        Label help = new Label(ANNOTATION_HELP);
        help.setWrapText(true);
        Button measure =
                taskButton("Measure spectra", "Read each annotation and add its mean spectrum as a component.");
        measure.setOnAction(e -> measureAnnotations());
        VBox content = new VBox(
                6,
                help,
                new HBox(8, new Label("Use annotations:"), useSelected, useClass, classCombo, foundLabel),
                new HBox(8, new Label("Make:"), perAuto, perClass, perAnnotation),
                advanced);
        return tab("From annotations", content, measure);
    }

    private Tab curvesTab() {
        ToggleGroup det = new ToggleGroup();
        detImage.setToggleGroup(det);
        detProfile.setToggleGroup(det);
        detImage.setTooltip(new Tooltip(CURVES_IMAGE_TIP));
        detProfile.setTooltip(
                new Tooltip("Sample the curves through LUMIC's 32-channel ZEISS LSM 980 profile (idealized bands)."));
        String d = UnmixingPreferences.getReferenceSetting("curves.detector", "image");
        (d.equals("profile") ? detProfile : detImage).setSelected(true);
        det.selectedToggleProperty()
                .addListener((v, o, n) -> UnmixingPreferences.setReferenceSetting(
                        "curves.detector", detProfile.isSelected() ? "profile" : "image"));
        Button editWl = new Button("Edit wavelengths...");
        editWl.setTooltip(new Tooltip("Enter or correct the center of each channel."));
        editWl.setOnAction(e -> editWavelengths());
        detImageNote.setStyle("-fx-opacity: 0.8;");

        curveFilter.setPromptText("Filter");
        curveFilter.setTooltip(new Tooltip("Show only curves whose name contains this text."));
        curveFilter.setAccessibleText("Filter curves by name");
        curveFilter.textProperty().addListener((v, o, n) -> applyCurveFilter());
        Button addCsv = new Button("Add CSV curve...");
        addCsv.setTooltip(new Tooltip("Add an emission curve from a CSV file in FPbase's export format."));
        addCsv.setOnAction(e -> addCsvCurve());
        Button download = new Button("Download from FPbase...");
        download.setTooltip(
                new Tooltip("Download an emission curve from fpbase.org. Asks first; nothing is sent otherwise."));
        download.setOnAction(e -> downloadFromFpbase());

        TableColumn<CurveRow, Boolean> check = new TableColumn<>("");
        check.setCellValueFactory(c -> c.getValue().checked);
        check.setCellFactory(CheckBoxTableCell.forTableColumn(check));
        check.setPrefWidth(32);
        TableColumn<CurveRow, String> name = new TableColumn<>("Curve");
        name.setCellValueFactory(
                c -> new SimpleStringProperty(c.getValue().curve.displayName()));
        name.setPrefWidth(160);
        TableColumn<CurveRow, String> note = new TableColumn<>("Source");
        note.setCellValueFactory(
                c -> new SimpleStringProperty(c.getValue().curve.note()));
        note.setPrefWidth(380);
        curveTable.getColumns().setAll(List.of(check, name, note));
        curveTable.setEditable(true);
        curveTable.setPrefHeight(150);
        curveTable.setTooltip(new Tooltip("Check the curves to add as components."));
        curveTable.setMinHeight(96);
        VBox.setVgrow(curveTable, Priority.ALWAYS);

        cacheLabel.setWrapText(true);
        cacheLabel.setMinHeight(Region.USE_PREF_SIZE);
        cacheLabel.setStyle("-fx-opacity: 0.8;");
        Label caution = new Label("[!] Curves describe the dye alone. Filters, laser lines, detector gain and your "
                + "sample change real spectra; references measured on your sample are usually closer.");
        caution.setWrapText(true);
        Button add = taskButton(
                "Add selected as components", "Turn the checked curves into references for the " + "chosen detector.");
        add.setOnAction(e -> addCurves());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        VBox content = new VBox(
                6,
                new HBox(8, new Label("Detector:"), detImage, editWl, detImageNote),
                new HBox(8, new Label("          "), detProfile),
                new HBox(8, new Label("Curves:"), curveFilter, spacer, addCsv, download),
                curveTable,
                cacheLabel);
        // The caution sits beside the action it qualifies, so it is never scrolled out of view.
        HBox actions = new HBox(10, add, caution);
        actions.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(caution, Priority.ALWAYS);
        caution.setMaxWidth(Double.MAX_VALUE);
        caution.setMinWidth(0);
        add.setMinWidth(Region.USE_PREF_SIZE);
        return tab("From fluorophore curves", content, actions);
    }

    private Tab findTab() {
        ToggleGroup sample = new ToggleGroup();
        sampleSelected.setToggleGroup(sample);
        sampleWhole.setToggleGroup(sample);
        sampleSelected.setSelected(true);
        sampleSelected.setTooltip(new Tooltip("Sample pixels from the annotations selected in the viewer."));
        sampleWhole.setTooltip(new Tooltip("Sample pixels from the whole image (random tiles if it is large)."));
        ToggleGroup start = new ToggleGroup();
        startCandidates.setToggleGroup(start);
        startChecked.setToggleGroup(start);
        startCandidates.setSelected(true);
        startCandidates.setTooltip(new Tooltip(
                "Starting spectra for MCR-ALS: candidates found in the image, or your checked components."));
        startChecked.setTooltip(startCandidates.getTooltip());
        for (Spinner<?> s :
                List.of(pixelsSpinner, componentsSpinner, npcSpinner, noiseSpinner, itersSpinner, tolSpinner)) {
            s.setEditable(true);
            s.setPrefWidth(110);
        }
        pixelsSpinner.setTooltip(
                new Tooltip("How many pixels to sample. 20,000-100,000 is usually enough; more is slower."));
        componentsSpinner.setTooltip(new Tooltip("How many spectra to find, including autofluorescence."));
        npcSpinner.setTooltip(new Tooltip("Higher finds more distinct candidates but is slower. 4 suits most images."));
        noiseSpinner.setTooltip(new Tooltip("Raise it to keep dim, noisy pixels from being picked as candidates."));
        itersSpinner.setTooltip(new Tooltip("Upper limit on refinement rounds."));
        tolSpinner.setTooltip(new Tooltip("Stop once a round improves the fit less than this."));
        restoreSpinner(pixelsSpinner, "mcr.samplePixels");
        restoreSpinner(componentsSpinner, "mcr.components");
        restoreSpinner(npcSpinner, "mcr.npc");
        restoreSpinner(itersSpinner, "mcr.maxIterations");
        GridPane adv = new GridPane();
        adv.setHgap(8);
        adv.setVgap(4);
        adv.addRow(
                0,
                new Label("Candidate search dimensions (2-8)"),
                npcSpinner,
                new Label("Noise allowance (%)"),
                noiseSpinner);
        adv.addRow(
                1, new Label("Maximum iterations"), itersSpinner, new Label("Stop when change below (%)"), tolSpinner);
        TitledPane advanced = new TitledPane("Advanced", adv);
        advanced.setExpanded(false);
        Button find = taskButton("Find candidates", "Search the sampled pixels for the most distinct spectra.");
        find.setOnAction(e -> findCandidates());
        Button refine = taskButton(
                "Refine with MCR-ALS", "Adjust the starting spectra to best explain the sampled " + "pixels.");
        refine.setOnAction(e -> refine());
        mcrResult.setWrapText(true);
        Label info = new Label("[i] MCR-ALS adjusts the starting spectra until abundances x spectra reproduce the "
                + "sampled pixels. It finds spectra that fit; check that each one looks like a real dye.");
        info.setWrapText(true);
        VBox content = new VBox(
                6,
                new HBox(
                        8,
                        new Label("Sample pixels from:"),
                        sampleSelected,
                        sampleWhole,
                        new Label("Pixels:"),
                        pixelsSpinner),
                new HBox(8, new Label("Number of components:"), componentsSpinner),
                new HBox(8, new Label("Start from:"), startCandidates, startChecked),
                advanced,
                info);
        HBox actions = new HBox(8, find, refine, mcrResult);
        actions.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(mcrResult, Priority.ALWAYS);
        mcrResult.setMaxWidth(Double.MAX_VALUE);
        return tab("Find in image", content, actions);
    }

    private Button taskButton(String text, String tooltip) {
        Button b = new Button(text);
        b.setTooltip(new Tooltip(tooltip));
        taskButtons.add(b);
        return b;
    }

    // ---------------------------------------------------------------- state

    private Project<BufferedImage> project() {
        return qupath.getProject();
    }

    private void followImage(ImageData<BufferedImage> data) {
        if (imageData != null) {
            imageData.getHierarchy().getSelectionModel().removePathObjectSelectionListener(selectionListener);
        }
        if (data != null) {
            data.getHierarchy().getSelectionModel().addPathObjectSelectionListener(selectionListener);
        }
        imageData = data;
        facts = null;
        if (data != null) {
            ProjectImageEntry<BufferedImage> entry =
                    project() == null ? null : project().getEntry(data);
            String name = entry != null
                    ? entry.getImageName()
                    : data.getServer().getMetadata().getName();
            try {
                facts = ImageFacts.read(name, entry == null ? null : entry.getID(), data.getServer(), false);
            } catch (RuntimeException e) {
                logger.warn("Cannot read image facts of {}: {}", name, e.getMessage());
            }
            TreeSet<String> classes = new TreeSet<>();
            for (PathObject p : data.getHierarchy().getAnnotationObjects()) {
                if (p.getPathClass() != null) {
                    classes.add(p.getPathClass().toString());
                }
            }
            String kept = classToShow(classCombo.getValue(), classes);
            classCombo.getItems().setAll(classes);
            classCombo.setValue(kept);
        }
        typedCenters = null;
        refresh();
    }

    private void refresh() {
        rows.setAll(draft.components().stream().map(Row::new).toList());
        for (Row r : rows) {
            r.include.addListener((v, o, n) -> {
                r.component.setIncluded(n);
                markDirty();
                refreshChart();
                validate();
            });
        }
        if (facts == null) {
            banner.setText(
                    "No image open. Annotations and Find in image need one; curves can use the LSM 980 " + "profile.");
        } else {
            double[] wl = facts.wavelengthsNm();
            banner.setText(String.format(
                    Locale.ROOT,
                    "Image: %s  (%d channels%s)",
                    facts.name(),
                    facts.nChannels(),
                    wl == null
                            ? ", no wavelengths"
                            : String.format(
                                    Locale.ROOT,
                                    ", %.0f-%.0f nm",
                                    Arrays.stream(wl).min().orElse(0),
                                    Arrays.stream(wl).max().orElse(0))));
        }
        double[] centers = imageCenters();
        detImage.setDisable(centers == null);
        if (centers == null) {
            detImageNote.setText(
                    imageData == null
                            ? "Open an image to use its channels."
                            : "No wavelengths found in this image's metadata or channel names. Use Edit wavelengths... or "
                                    + "the LSM 980 profile.");
            if (detImage.isSelected()) {
                detProfile.setSelected(true);
            }
        } else {
            detImageNote.setText(String.format(
                    Locale.ROOT,
                    "%d channels, %.0f-%.0f nm%s",
                    centers.length,
                    centers[0],
                    centers[centers.length - 1],
                    typedCenters != null ? " (typed)" : ""));
        }
        updateFound();
        refreshChart();
        validate();
    }

    /**
     * @param current the class chosen before the image changed, or null
     * @param classes the annotation classes of the new image, sorted
     * @return the class to show for the new image
     */
    static String classToShow(String current, java.util.SortedSet<String> classes) {
        if (classes.isEmpty() || (current != null && classes.contains(current))) {
            return current;
        }
        return classes.first();
    }

    private double[] imageCenters() {
        if (typedCenters != null) {
            return typedCenters;
        }
        return facts == null ? null : facts.wavelengthsNm();
    }

    private void markDirty() {
        dirty = true;
        validate();
    }

    private void validate() {
        unsaved.setText(dirty && !draft.components().isEmpty() ? "* unsaved" : "");
        List<String> problems = draft.components().isEmpty() ? List.of() : draft.problems(setName());
        // A missing name is the next step, not a mistake: say so in plain text, not red.
        boolean onlyName = setName().isEmpty() && problems.size() == 1;
        errors.setStyle(onlyName ? "" : ERROR_TEXT);
        errors.setText(
                problems.isEmpty()
                        ? ""
                        : onlyName
                                ? "Next: type a name for the set above and press Save."
                                : String.join(
                                        "\n",
                                        problems.stream()
                                                .map(p -> "[ERROR] " + p)
                                                .toList()));
        saveButton.setDisable(draft.components().isEmpty() || !problems.isEmpty());
        matchLine.setText(matchText());
    }

    private String setName() {
        String t = setCombo.getEditor().getText();
        return t == null ? "" : t.strip();
    }

    private String matchText() {
        int c = draft.nChannels();
        if (c < 0) {
            return "";
        }
        if (facts == null) {
            return "No image open to compare with.";
        }
        if (facts.nChannels() != c) {
            return String.format(
                    Locale.ROOT,
                    "[WARNING] Does not match this image: the set has %d channels, the image %d.",
                    c,
                    facts.nChannels());
        }
        double[] a = draft.wavelengthsNm();
        double[] b = facts.wavelengthsNm();
        if (a == null || b == null) {
            return String.format(Locale.ROOT, "[OK] Matches this image: %d channels (wavelengths not compared).", c);
        }
        for (int i = 0; i < c; i++) {
            double half = i + 1 < c ? Math.abs(a[i + 1] - a[i]) / 2 : Math.abs(a[i] - a[i - 1]) / 2;
            if (Math.abs(a[i] - b[i]) > half) {
                return String.format(
                        Locale.ROOT,
                        "[WARNING] Channel %d is at %.1f nm in the image but %.1f nm in the set.",
                        i + 1,
                        b[i],
                        a[i]);
            }
        }
        return String.format(
                Locale.ROOT, "[OK] Matches this image: %d channels, wavelengths agree within half a band.", c);
    }

    private void updateFound() {
        List<PathObject> list = chosenAnnotations();
        foundLabel.setText(imageData == null ? "" : list.size() + " found");
    }

    private List<PathObject> chosenAnnotations() {
        if (imageData == null) {
            return List.of();
        }
        if (useSelected.isSelected()) {
            List<PathObject> out = new ArrayList<>();
            for (PathObject p : imageData.getHierarchy().getSelectionModel().getSelectedObjects()) {
                if (p.isAnnotation() && p.getROI() != null && p.getROI().isArea()) {
                    out.add(p);
                }
            }
            return out;
        }
        String cls = classCombo.getValue();
        return imageData.getHierarchy().getAnnotationObjects().stream()
                .filter(p -> p.getROI() != null && p.getROI().isArea())
                .filter(p ->
                        p.getPathClass() != null && p.getPathClass().toString().equals(cls))
                .toList();
    }

    // ---------------------------------------------------------------- chart

    private void refreshChart() {
        chart.getData().clear();
        boolean useWl = xAxis.getValue().startsWith("Wave") && draft.wavelengthsNm() != null;
        double[] wl = draft.wavelengthsNm();
        ((NumberAxis) chart.getXAxis()).setLabel(useWl ? "wavelength (nm)" : "channel number");
        ((NumberAxis) chart.getXAxis()).setForceZeroInRange(false);
        ((NumberAxis) chart.getYAxis())
                .setLabel(
                        yScale.getValue().startsWith("As")
                                ? "signal (as stored)"
                                : "signal (" + yScale.getValue().toLowerCase(Locale.ROOT) + ")");
        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            if (!r.include.get()) {
                continue;
            }
            double[] v = scaled(r.component.values());
            XYChart.Series<Number, Number> s = new XYChart.Series<>();
            s.setName(r.name.get());
            for (int c = 0; c < v.length; c++) {
                s.getData().add(new XYChart.Data<>(useWl ? wl[c] : c + 1, v[c]));
            }
            chart.getData().add(s);
            String style = lineStyle(i);
            if (s.getNode() != null) {
                s.getNode().setStyle(style);
            }
            s.nodeProperty().addListener((obs, o, n) -> {
                if (n != null) {
                    n.setStyle(style);
                }
            });
        }
    }

    private double[] scaled(double[] v) {
        String y = yScale.getValue();
        if (y.startsWith("As")) {
            return v;
        }
        double norm = 0;
        for (double x : v) {
            norm += y.endsWith("L1") ? Math.abs(x) : x * x;
        }
        norm = y.endsWith("L1") ? norm : Math.sqrt(norm);
        double[] out = v.clone();
        for (int i = 0; i < out.length; i++) {
            out[i] = norm > 0 ? out[i] / norm : 0;
        }
        return out;
    }

    private static String lineStyle(int i) {
        String dash = DASHES[i % DASHES.length];
        return "-fx-stroke: " + COLORS[i % COLORS.length] + "; -fx-stroke-width: 2.5;"
                + (dash.isEmpty() ? "" : " -fx-stroke-dash-array: " + dash + ";");
    }

    private static String dashName(int i) {
        return switch (i % DASHES.length) {
            case 0 -> "solid";
            case 1 -> "dashed";
            default -> "dotted";
        };
    }

    // ---------------------------------------------------------------- table actions

    private void renameSelected() {
        Row r = table.getSelectionModel().getSelectedItem();
        if (r == null) {
            return;
        }
        TextInputDialog d = new TextInputDialog(r.name.get());
        d.getEditor().setTooltip(new Tooltip("Names the output channel and measurements."));
        d.initOwner(stage);
        d.setTitle("Rename Reference Component");
        d.setHeaderText(null);
        d.setContentText("Name:");
        d.showAndWait().ifPresent(n -> {
            r.component.setName(n.strip());
            markDirty();
            refresh();
        });
    }

    private void move(int delta) {
        int i = table.getSelectionModel().getSelectedIndex();
        int j = i + delta;
        List<ReferenceDraft.Component> list = draft.components();
        if (i < 0 || j < 0 || j >= list.size()) {
            return;
        }
        ReferenceDraft.Component c = list.remove(i);
        list.add(j, c);
        markDirty();
        refresh();
        table.getSelectionModel().select(j);
    }

    // ---------------------------------------------------------------- builders

    private ScriptRunner runner() {
        return ScriptRunner.python(ApposeUnmixingService.getInstance());
    }

    private void measureAnnotations() {
        if (imageData == null) {
            status.setText("Open an image first.");
            return;
        }
        List<PathObject> list = chosenAnnotations();
        if (list.isEmpty()) {
            status.setText(
                    useSelected.isSelected()
                            ? "Select at least one area annotation in the viewer."
                            : "No annotations of class " + classCombo.getValue() + " on " + facts.name() + ".");
            return;
        }
        String grouping = perClass.isSelected()
                ? AnnotationReferences.GROUP_CLASS
                : perAnnotation.isSelected() ? AnnotationReferences.GROUP_ANNOTATION : AnnotationReferences.GROUP_AUTO;
        UnmixingPreferences.setReferenceSetting("refs.grouping", grouping);
        // Checked here, before any Python setup prompt, so nobody waits out a download to read it.
        long unclassified = list.stream().filter(a -> a.getPathClass() == null).count();
        if (perClass.isSelected() && unclassified > 0) {
            status.setText(String.format(
                    Locale.ROOT,
                    "[FAIL] One component per class needs a class on every annotation, and %d of %d have none. "
                            + "Choose Automatic (one per annotation, named after it), or classify them "
                            + "(right-click an annotation > Set classification).",
                    unclassified,
                    list.size()));
            return;
        }
        var options = new AnnotationReferences.Options(grouping, brighterHalf.isSelected(), skipSaturated.isSelected());
        ImageData<BufferedImage> data = imageData;
        String name = facts.name();
        String entryId = facts.entryId();
        Project<BufferedImage> proj = project();
        runTask("Reading annotation 1 of " + list.size() + "...", () -> {
            var r = ReferenceRuns.measureAnnotations(
                    proj,
                    RunRecord.TRIGGER_DIALOG,
                    runner(),
                    data,
                    name,
                    entryId,
                    list,
                    options,
                    (done, total) -> Platform.runLater(() -> {
                        status.setText(String.format(
                                Locale.ROOT, "Reading annotation %d of %d...", Math.min(done + 1, total), total));
                        progress.setProgress(done / (double) total);
                    }),
                    taskCanceled::get);
            Platform.runLater(() -> {
                addComponents(
                        r.components(),
                        ReferenceDraft.METHOD_ANNOTATIONS,
                        r.wavelengthsNm(),
                        null,
                        r.detectorProvenance(),
                        r.imageProvenance());
                status.setText("Added " + r.components().size() + " component(s) from " + list.size()
                        + " annotation(s) on " + name + ".");
            });
        });
    }

    private void addCurves() {
        List<SpectrumCache.Curve> chosen =
                curves.stream().filter(c -> c.checked.get()).map(c -> c.curve).toList();
        if (chosen.isEmpty()) {
            status.setText("Check at least one curve.");
            return;
        }
        DetectorSpec spec;
        if (detProfile.isSelected()) {
            spec = DetectorSpec.profile("980_32ch");
        } else {
            double[] c = imageCenters();
            if (c == null) {
                status.setText(
                        "No channel wavelengths for this image. Use Edit wavelengths... or the LSM 980 profile.");
                return;
            }
            spec = DetectorSpec.centers(c, typedCenters != null ? DetectorSpec.SOURCE_TYPED : facts.wavelengthSource());
        }
        runTask("Sampling " + chosen.size() + " curve(s) for the " + spec.describe() + "...", () -> {
            LibraryReferences.Result r =
                    ReferenceRuns.sampleCurves(project(), RunRecord.TRIGGER_DIALOG, runner(), chosen, spec);
            Platform.runLater(() -> {
                addComponents(
                        r.components(),
                        ReferenceDraft.METHOD_LIBRARY,
                        r.centersNm(),
                        r.bandsNm(),
                        r.detectorProvenance(),
                        null);
                StringBuilder sb = new StringBuilder("Added " + r.components().size() + " curve(s).");
                for (String w : cutOffWarnings(chosen, r.centersNm())) {
                    sb.append(' ').append(w);
                }
                for (ReferenceDraft.Component c : r.components()) {
                    Object cov = c.provenance().get("detector_coverage");
                    if (cov instanceof Double d && d < 0.9) {
                        sb.append(String.format(
                                Locale.ROOT,
                                " %s: only %.0f %% of the curve falls inside the detector.",
                                c.name(),
                                d * 100));
                    }
                }
                status.setText(sb.toString());
            });
        });
    }

    /** Warnings for downloaded or added curves cut off inside the detector (04b finding 6). */
    private static List<String> cutOffWarnings(List<SpectrumCache.Curve> chosen, double[] centers) {
        List<String> out = new ArrayList<>();
        if (centers == null || centers.length == 0) {
            return out;
        }
        double lo = Arrays.stream(centers).min().orElse(0);
        double hi = Arrays.stream(centers).max().orElse(0);
        for (SpectrumCache.Curve c : chosen) {
            if (c.directory() == null) {
                continue; // LUMIC's bundled curves are complete
            }
            Path csv = c.directory().resolve(c.key() + "_emission.csv");
            try {
                if (Files.isRegularFile(csv)) {
                    String w = CurveEnds.warning(c.displayName(), csv, lo, hi);
                    if (w != null) {
                        out.add(w);
                    }
                }
            } catch (IOException e) {
                logger.warn("Could not read {} to check its ends: {}", csv, e.getMessage());
            }
        }
        return out;
    }

    private CandidateSearch.Settings settings() {
        UnmixingPreferences.setReferenceSetting("mcr.samplePixels", String.valueOf(pixelsSpinner.getValue()));
        UnmixingPreferences.setReferenceSetting("mcr.components", String.valueOf(componentsSpinner.getValue()));
        UnmixingPreferences.setReferenceSetting("mcr.npc", String.valueOf(npcSpinner.getValue()));
        UnmixingPreferences.setReferenceSetting("mcr.maxIterations", String.valueOf(itersSpinner.getValue()));
        return new CandidateSearch.Settings(
                pixelsSpinner.getValue(),
                npcSpinner.getValue(),
                noiseSpinner.getValue(),
                itersSpinner.getValue(),
                tolSpinner.getValue(),
                "L1",
                0);
    }

    private CandidateSearch.Sample sample(CandidateSearch.Settings s) throws IOException {
        List<PathObject> regions = sampleSelected.isSelected() ? chosenSelection() : List.of();
        if (sampleSelected.isSelected() && regions.isEmpty()) {
            throw new IllegalArgumentException("Select at least one area annotation, or choose Whole image.");
        }
        var viewer = qupath.getViewer();
        int z = viewer == null ? 0 : viewer.getZPosition();
        int t = viewer == null ? 0 : viewer.getTPosition();
        return CandidateSearch.samplePixels(imageData.getServer(), regions, z, t, s.samplePixels(), s.seed());
    }

    /** The annotations the pixel sample comes from, or empty for the whole image. */
    private List<PathObject> sampleRegions() {
        return sampleSelected.isSelected() ? chosenSelection() : List.of();
    }

    private List<PathObject> chosenSelection() {
        List<PathObject> out = new ArrayList<>();
        for (PathObject p : imageData.getHierarchy().getSelectionModel().getSelectedObjects()) {
            if (p.isAnnotation() && p.getROI() != null && p.getROI().isArea()) {
                out.add(p);
            }
        }
        return out;
    }

    private void findCandidates() {
        if (imageData == null) {
            status.setText("Open an image first.");
            return;
        }
        CandidateSearch.Settings s;
        try {
            s = settings();
        } catch (IllegalArgumentException e) {
            status.setText(e.getMessage());
            return;
        }
        int k = componentsSpinner.getValue();
        ImageData<BufferedImage> data = imageData;
        String imageName = facts.name();
        String entryId = facts.entryId();
        runTask("Sampling pixels...", () -> {
            CandidateSearch.Sample sample = sample(s);
            Platform.runLater(() -> status.setText(
                    "Searching " + sample.n() + " pixels for candidate spectra (" + s.npc() + " dimensions)..."));
            ReferenceRuns.Found f = ReferenceRuns.findCandidates(
                    project(),
                    RunRecord.TRIGGER_DIALOG,
                    runner(),
                    data,
                    imageName,
                    entryId,
                    sampleRegions(),
                    sample,
                    k,
                    s);
            double[][] found = f.spectra();
            Platform.runLater(() -> {
                lastSample = sample;
                lastCandidates = found;
                draft.components().removeIf(c -> "candidate".equals(c.source()));
                addComponents(
                        f.components(), ReferenceDraft.METHOD_CANDIDATES, facts.wavelengthsNm(), null, null, null);
                status.setText("Found " + found.length + " candidate spectra in " + sample.n() + " pixels sampled from "
                        + sample.description() + ". Name and check the ones to keep, or refine them with MCR-ALS.");
            });
        });
    }

    private void refine() {
        if (imageData == null) {
            status.setText("Open an image first.");
            return;
        }
        CandidateSearch.Settings s;
        try {
            s = settings();
        } catch (IllegalArgumentException e) {
            status.setText(e.getMessage());
            return;
        }
        double[][] start;
        if (startChecked.isSelected()) {
            List<ReferenceDraft.Component> inc = draft.included();
            if (inc.isEmpty()) {
                status.setText("Check the components to start from.");
                return;
            }
            start = inc.stream().map(ReferenceDraft.Component::values).toArray(double[][]::new);
        } else {
            start = lastCandidates;
        }
        int k = componentsSpinner.getValue();
        double[][] startFinal = start;
        ImageData<BufferedImage> data = imageData;
        String imageName = facts.name();
        String entryId = facts.entryId();
        runTask("Preparing MCR-ALS...", () -> {
            CandidateSearch.Sample sample = lastSample != null && startFinal != null ? lastSample : sample(s);
            List<PathObject> regions = sampleRegions();
            double[][] st = startFinal != null
                    ? startFinal
                    : ReferenceRuns.findCandidates(
                                    project(),
                                    RunRecord.TRIGGER_DIALOG,
                                    runner(),
                                    data,
                                    imageName,
                                    entryId,
                                    regions,
                                    sample,
                                    k,
                                    s)
                            .spectra();
            ReferenceRuns.Refining refining = ReferenceRuns.refine(
                    project(),
                    RunRecord.TRIGGER_DIALOG,
                    runner(),
                    data,
                    imageName,
                    entryId,
                    regions,
                    sample,
                    st,
                    s,
                    (cur, max) -> Platform.runLater(() -> {
                        status.setText("Iteration " + cur + " of up to " + max);
                        progress.setProgress(cur / (double) max);
                    }));
            CandidateSearch.Refined r = refining.refined();
            Platform.runLater(() -> {
                lastSample = sample;
                draft.components().removeIf(c -> "candidate".equals(c.source()) || "mcr_als".equals(c.source()));
                addComponents(
                        refining.components(),
                        ReferenceDraft.METHOD_CANDIDATES,
                        facts.wavelengthsNm(),
                        null,
                        null,
                        null);
                mcrResult.setText("Result: " + r.statusLine());
                status.setText(r.statusLine());
            });
        });
    }

    private void addComponents(
            List<ReferenceDraft.Component> comps,
            String method,
            double[] wl,
            double[][] bands,
            java.util.Map<String, Object> detector,
            java.util.Map<String, Object> image) {
        try {
            draft.add(comps, method, wl, bands, detector, image);
        } catch (IllegalArgumentException e) {
            status.setText(e.getMessage());
            return;
        }
        markDirty();
        refresh();
    }

    /** Runs a builder step on a background thread with the status line, progress and Cancel. */
    private void runTask(String startText, ThrowingRunnable work) {
        if (taskThread != null) {
            status.setText("Wait for the running step to finish, or cancel it.");
            return;
        }
        if (project() == null) {
            // Every build step writes its record into the project.
            status.setText(UnmixingPaths.NEEDS_PROJECT);
            return;
        }
        if (!ApposeUnmixingService.isEnvironmentBuilt() && !confirmSetup()) {
            return;
        }
        taskCanceled.set(false);
        status.setText(startText);
        progress.setProgress(-1);
        progress.setVisible(true);
        cancelTask.setDisable(false);
        taskButtons.forEach(b -> b.setDisable(true));
        Thread t = new Thread(
                () -> {
                    try {
                        startPython(startText);
                        work.run();
                    } catch (CancellationException e) {
                        Platform.runLater(
                                () -> status.setText(e.getMessage() != null ? e.getMessage() : "Stopped by you."));
                    } catch (Exception e) {
                        boolean canceled = taskCanceled.get();
                        if (canceled) {
                            logger.info("Reference step stopped: {}", e.getMessage());
                        } else {
                            logger.error("Reference step failed: {}", e.getMessage(), e);
                        }
                        Platform.runLater(() -> status.setText(
                                canceled
                                        ? "Stopped by you. The Python process was restarted."
                                        : "[FAIL] " + e.getMessage()
                                                + (e instanceof IOException
                                                        ? " Details: Extensions > Spectral Unmixing > Python console."
                                                        : "")));
                    } finally {
                        Platform.runLater(() -> {
                            taskThread = null;
                            progress.setVisible(false);
                            cancelTask.setDisable(true);
                            taskButtons.forEach(b -> b.setDisable(false));
                        });
                    }
                },
                "unmixing-references");
        t.setDaemon(true);
        taskThread = t;
        t.start();
    }

    /**
     * Builds or starts the Python environment before a step, with its progress on the status line.
     * Setup cannot be interrupted, so a Cancel pressed meanwhile takes effect once it finishes.
     */
    private void startPython(String startText) throws IOException {
        ApposeUnmixingService svc = ApposeUnmixingService.getInstance();
        if (svc.isAvailable()) {
            return;
        }
        boolean building = !ApposeUnmixingService.isEnvironmentBuilt();
        settingUp = true;
        try {
            String what = building
                    ? "Setting up the Python environment (several minutes, once; details in Extensions > "
                            + "Spectral Unmixing > Python console): "
                    : "Preparing Python: ";
            svc.initialize(msg -> Platform.runLater(() -> {
                if (!taskCanceled.get()) {
                    status.setText(what + msg);
                }
            }));
        } finally {
            settingUp = false;
        }
        if (taskCanceled.get()) {
            throw new CancellationException(
                    building ? "Stopped by you. The Python environment finished setting up first." : "Stopped by you.");
        }
        Platform.runLater(() -> status.setText(startText));
    }

    private void cancelRunningTask() {
        Thread t = taskThread;
        if (t == null) {
            return;
        }
        taskCanceled.set(true);
        if (settingUp) {
            status.setText("Python setup cannot be interrupted. The step stops as soon as setup finishes; "
                    + "you can keep working meanwhile.");
            cancelTask.setDisable(true);
            return;
        }
        int restarted = ApposeUnmixingService.getInstance().restartBusyFor(t);
        status.setText(
                restarted > 0
                        ? "Stopping... (restarting the Python process, a few seconds)"
                        : "Stopping after the current step...");
        cancelTask.setDisable(true);
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private boolean confirmSetup() {
        return ApposeEnvLocation.confirmFirstBuild(
                stage,
                UnmixingPreferences::getEnvBaseDir,
                UnmixingPreferences::setEnvBaseDir,
                "about 700 MB",
                "Set up and continue");
    }

    // ---------------------------------------------------------------- curves

    private SpectrumCache cache() {
        return ReferenceBuilders.cache(project());
    }

    private void refreshCurves() {
        if (project() == null) {
            cacheLabel.setText("Open a project to download or add curves; they are kept in the project.");
            curves.setAll(SpectrumCache.bundled().stream().map(CurveRow::new).toList());
            applyCurveFilter();
            return;
        }
        cacheLabel.setText(
                "Downloaded and added curves are kept in " + cache().root().toAbsolutePath() + ".");
        try {
            curves.setAll(cache().list().stream().map(CurveRow::new).toList());
        } catch (IOException e) {
            curves.setAll(SpectrumCache.bundled().stream().map(CurveRow::new).toList());
            logger.error("Could not read the curve cache {}: {}", cache().root(), e.getMessage(), e);
            status.setText("Could not read the curve cache: " + e.getMessage());
        }
        applyCurveFilter();
    }

    private void applyCurveFilter() {
        String f = curveFilter.getText() == null
                ? ""
                : curveFilter.getText().strip().toLowerCase(Locale.ROOT);
        curveTable.setItems(
                f.isEmpty()
                        ? curves
                        : curves.filtered(c ->
                                c.curve.displayName().toLowerCase(Locale.ROOT).contains(f)));
    }

    private void checkCurve(String key) {
        refreshCurves();
        curves.stream().filter(c -> c.curve.key().equals(key)).forEach(c -> c.checked.set(true));
    }

    private void addCsvCurve() {
        if (project() == null) {
            status.setText(UnmixingPaths.NEEDS_PROJECT);
            return;
        }
        FileChooser fc = new FileChooser();
        fc.setTitle("Add CSV Emission Curve");
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("CSV files", "*.csv"));
        var file = fc.showOpenDialog(stage);
        if (file == null) {
            return;
        }
        try {
            SpectrumCache.Curve c = cache().addUserCsv(file.toPath());
            checkCurve(c.key());
            status.setText("Added curve " + c.displayName() + " (" + c.note() + ").");
        } catch (IOException | IllegalArgumentException e) {
            logger.error("Could not add the curve {}: {}", file, e.getMessage());
            status.setText("[FAIL] " + e.getMessage());
        }
    }

    private void downloadFromFpbase() {
        if (project() == null) {
            status.setText(UnmixingPaths.NEEDS_PROJECT);
            return;
        }
        Stage d = new Stage();
        d.initOwner(stage);
        d.initModality(Modality.WINDOW_MODAL);
        d.setTitle("Download from FPbase");
        Label consent = new Label(CONSENT);
        consent.setWrapText(true);
        TextField name = new TextField();
        name.setPromptText("Fluorophore name, e.g. DAPI or Alexa Fluor 568");
        name.setTooltip(new Tooltip("Name to search FPbase for."));
        ListView<FpbaseClient.Entry> matches = new ListView<>();
        matches.setTooltip(new Tooltip("Spectra on FPbase that match. Select one to download."));
        matches.setPrefHeight(160);
        matches.setCellFactory(lv -> new javafx.scene.control.ListCell<>() {
            @Override
            protected void updateItem(FpbaseClient.Entry e, boolean empty) {
                super.updateItem(e, empty);
                setText(empty || e == null ? null : e.name() + "  (" + e.category() + ", spectrum " + e.id() + ")");
            }
        });
        Label netStatus = new Label();
        netStatus.setWrapText(true);
        Button search = new Button("Find");
        search.setTooltip(new Tooltip("Search FPbase's list of emission spectra for this name."));
        Button download = new Button("Download");
        download.setTooltip(new Tooltip("Download the selected spectrum and add it to the curves."));
        download.setDefaultButton(true);
        download.setDisable(true);
        Button cancel = new Button("Cancel");
        cancel.setTooltip(new Tooltip("Close without changes."));
        cancel.setCancelButton(true);
        cancel.setOnAction(e -> d.close());
        matches.getSelectionModel().selectedItemProperty().addListener((v, o, n) -> download.setDisable(n == null));
        FpbaseClient client = FpbaseClient.create();
        SpectrumCache cache = cache();
        search.setOnAction(e -> {
            String text = name.getText() == null ? "" : name.getText().strip();
            if (text.isEmpty()) {
                return;
            }
            search.setDisable(true);
            netStatus.setText("Contacting " + FpbaseClient.ENDPOINT + " for the list of emission spectra...");
            Runnable work = () -> {
                try {
                    Optional<List<FpbaseClient.Entry>> cached = cache.loadCatalog();
                    List<FpbaseClient.Entry> catalog;
                    if (cached.isPresent()) {
                        catalog = cached.get();
                    } else {
                        catalog = client.catalog();
                        cache.saveCatalog(catalog);
                    }
                    List<FpbaseClient.Entry> found = FpbaseClient.search(catalog, text);
                    Platform.runLater(() -> {
                        matches.getItems().setAll(found);
                        if (!found.isEmpty()) {
                            matches.getSelectionModel().select(0);
                        }
                        netStatus.setText(
                                found.isEmpty()
                                        ? "No emission spectrum on FPbase matches " + text + "."
                                        : found.size() + " match(es). Choose one and press Download.");
                        search.setDisable(false);
                    });
                } catch (IOException ex) {
                    logger.error(downloadError(text, ex), ex);
                    Platform.runLater(() -> {
                        netStatus.setText(downloadError(text, ex));
                        search.setDisable(false);
                    });
                }
            };
            startFpbaseJob(work, text, netStatus, search);
        });
        name.setOnAction(e -> search.fire());
        download.setOnAction(e -> {
            FpbaseClient.Entry entry = matches.getSelectionModel().getSelectedItem();
            if (entry == null) {
                return;
            }
            download.setDisable(true);
            netStatus.setText("Contacting " + FpbaseClient.ENDPOINT + " for spectrum " + entry.id() + "...");
            Runnable work = () -> {
                try {
                    SpectrumCache.Curve c = cache.storeFpbase(client.fetchEmission(entry.id()));
                    ReferenceRuns.recordDownload(project(), c);
                    Platform.runLater(() -> {
                        checkCurve(c.key());
                        status.setText("Downloaded " + c.displayName() + " from fpbase.org and cached it.");
                        d.close();
                    });
                } catch (IOException ex) {
                    logger.error(downloadError(entry.name(), ex), ex);
                    Platform.runLater(() -> {
                        netStatus.setText(downloadError(entry.name(), ex));
                        download.setDisable(false);
                    });
                }
            };
            startFpbaseJob(work, entry.name(), netStatus, download);
        });
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        VBox box = new VBox(
                8, consent, new HBox(8, name, search), matches, netStatus, new HBox(8, spacer, cancel, download));
        HBox.setHgrow(name, Priority.ALWAYS);
        box.setPadding(new Insets(10));
        d.setScene(new Scene(box, 520, 380));
        d.show();
    }

    /**
     * Runs an FPbase request off the JavaFX thread. The request reports an I/O failure itself;
     * anything else it throws (an answer that cannot be parsed) is shown here and the button
     * is given back.
     *
     * @param work      the request, with its own handling of {@link IOException}
     * @param what      what was asked for, for the message
     * @param netStatus where the message goes
     * @param button    the button that was turned off for the request
     */
    private void startFpbaseJob(Runnable work, String what, Label netStatus, Button button) {
        BackgroundJob.start(
                "unmixing-fpbase",
                logger,
                () -> {
                    work.run();
                    return JobOutcome.ok();
                },
                ended -> {
                    if (ended.status() != JobOutcome.Status.FAILED) {
                        return;
                    }
                    netStatus.setText(unreadableAnswer(what, ended.reason()));
                    button.setDisable(false);
                });
    }

    static String unreadableAnswer(String what, String reason) {
        return String.format(
                Locale.ROOT,
                "The answer from fpbase.org for %s could not be read: %s. Try again, or add a CSV curve instead.",
                what,
                reason);
    }

    static String downloadError(String what, IOException e) {
        return String.format(
                Locale.ROOT,
                "Could not download %s from fpbase.org: %s. Check the connection, or add a CSV curve instead.",
                what,
                e.getMessage());
    }

    private void editWavelengths() {
        int n = facts != null ? facts.nChannels() : draft.nChannels();
        if (n <= 0) {
            status.setText("Open an image first.");
            return;
        }
        double[] current = imageCenters();
        Stage d = new Stage();
        d.initOwner(stage);
        d.initModality(Modality.WINDOW_MODAL);
        d.setTitle("Edit Channel Wavelengths");
        GridPane grid = new GridPane();
        grid.setHgap(8);
        grid.setVgap(3);
        grid.addRow(0, new Label("Channel"), new Label("Name"), new Label("Center (nm)"));
        List<TextField> fields = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            TextField f = new TextField(current == null ? "" : String.format(Locale.ROOT, "%.2f", current[i]));
            f.setPrefColumnCount(8);
            f.setTooltip(new Tooltip("Center wavelength of this channel, in nm."));
            fields.add(f);
            String chName = facts != null && i < facts.channelNames().size()
                    ? facts.channelNames().get(i)
                    : "";
            grid.addRow(i + 1, new Label(String.valueOf(i + 1)), new Label(chName), f);
        }
        TextField first = new TextField();
        first.setPrefColumnCount(6);
        first.setTooltip(new Tooltip("Center of channel 1, in nm."));
        TextField step = new TextField();
        step.setPrefColumnCount(6);
        step.setTooltip(new Tooltip("Spacing between channel centers, in nm."));
        Button fill = new Button("Fill");
        fill.setTooltip(new Tooltip("Fill every channel from the first center and the step."));
        fill.setOnAction(e -> {
            try {
                double a = Double.parseDouble(first.getText().strip());
                double s = Double.parseDouble(step.getText().strip());
                for (int i = 0; i < n; i++) {
                    fields.get(i).setText(String.format(Locale.ROOT, "%.2f", a + i * s));
                }
            } catch (NumberFormatException ex) {
                // leave the fields as they are
            }
        });
        Label error = new Label();
        error.setStyle(ERROR_TEXT);
        Button ok = new Button("OK");
        ok.setTooltip(new Tooltip("Use these centers for this image."));
        ok.setDefaultButton(true);
        Button cancel = new Button("Cancel");
        cancel.setTooltip(new Tooltip("Close without changes."));
        cancel.setCancelButton(true);
        cancel.setOnAction(e -> d.close());
        ok.setOnAction(e -> {
            try {
                double[] c = fields.stream()
                        .mapToDouble(f -> Double.parseDouble(f.getText().strip()))
                        .toArray();
                for (int i = 1; i < c.length; i++) {
                    if (!(c[i] > c[i - 1])) {
                        throw new IllegalArgumentException("Centers must increase from channel to channel.");
                    }
                }
                typedCenters = c;
                d.close();
                refresh();
            } catch (NumberFormatException ex) {
                error.setText("[ERROR] Every channel needs a number.");
            } catch (IllegalArgumentException ex) {
                error.setText("[ERROR] " + ex.getMessage());
            }
        });
        ScrollPane sp = new ScrollPane(grid);
        sp.setPrefViewportHeight(360);
        Label note = new Label("Values are saved in the reference set, not in the image. Bands are taken halfway "
                + "between neighboring centers.");
        note.setWrapText(true);
        note.setMinHeight(Region.USE_PREF_SIZE);
        VBox.setVgrow(sp, Priority.ALWAYS);
        VBox box = new VBox(
                8,
                note,
                sp,
                new HBox(6, new Label("Fill: first center"), first, new Label("nm, step"), step, new Label("nm"), fill),
                error,
                new HBox(8, cancel, ok));
        box.setPadding(new Insets(10));
        d.setScene(new Scene(box, 520, 520));
        d.show();
    }

    // ---------------------------------------------------------------- load / save

    private void refreshSetList() {
        List<String> names = new ArrayList<>();
        if (project() != null) {
            Path dir = UnmixingPaths.forProject(project()).references();
            if (Files.isDirectory(dir)) {
                try (Stream<Path> s = Files.list(dir)) {
                    s.map(p -> p.getFileName().toString())
                            .filter(n -> n.toLowerCase(Locale.ROOT).endsWith(".json") && !n.startsWith("."))
                            .map(n -> n.substring(0, n.length() - 5))
                            .sorted()
                            .forEach(names::add);
                } catch (IOException e) {
                    logger.error("Cannot list reference sets: {}", e.getMessage(), e);
                }
            }
        }
        String keep = setCombo.getEditor().getText();
        setCombo.getItems().setAll(names);
        setCombo.getEditor().setText(keep);
    }

    private void chooseAndLoad() {
        if (!confirmDiscard()) {
            return;
        }
        FileChooser fc = new FileChooser();
        fc.setTitle("Load Reference Set");
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("Reference sets", "*.json"));
        if (project() != null) {
            Path dir = UnmixingPaths.forProject(project()).references();
            if (Files.isDirectory(dir)) {
                fc.setInitialDirectory(dir.toFile());
            }
        }
        var file = fc.showOpenDialog(stage);
        if (file != null) {
            load(file.toPath());
        }
    }

    private void load(Path file) {
        try {
            ReferenceSet set = ReferenceSet.read(file);
            ReferenceDraft loaded = ReferenceDraft.from(set);
            draft.clear();
            draft.add(
                    new ArrayList<>(loaded.components()),
                    ReferenceDraft.METHOD_LOADED,
                    loaded.wavelengthsNm(),
                    loaded.bandsNm(),
                    null,
                    null);
            loadedFile = file;
            setCombo.getEditor().setText(setNameOf(file));
            dirty = false;
            status.setText("Loaded " + set.nComponents() + " components from " + file.getFileName() + ".");
            refresh();
        } catch (IOException e) {
            logger.error("Could not read the reference set {}: {}", file, e.getMessage(), e);
            Dialogs.builder()
                    .owner(stage)
                    .title(TITLE + " - Error")
                    .contentText(String.format(
                            Locale.ROOT,
                            "Could not read the reference set %s: %s. Is it a LUMIC reference file?",
                            file.getFileName(),
                            e.getMessage()))
                    .alertType(Alert.AlertType.ERROR)
                    .show();
        }
    }

    /** The set's name: the file name, or for a run's copy the name its run record gives. */
    static String setNameOf(Path file) {
        String name = file.getFileName().toString();
        String stem = name.toLowerCase(Locale.ROOT).endsWith(".json") ? name.substring(0, name.length() - 5) : name;
        Path runJson = file.resolveSibling("run.json");
        if (!"references".equals(stem) || !Files.isRegularFile(runJson)) {
            return stem;
        }
        try {
            String n = RunHistory.setName(RunRecord.read(runJson).references).replace('\\', '/');
            n = n.substring(n.lastIndexOf('/') + 1);
            n = n.toLowerCase(Locale.ROOT).endsWith(".json") ? n.substring(0, n.length() - 5) : n;
            return "references".equals(n) || n.isBlank() ? stem : n;
        } catch (IOException | RuntimeException e) {
            return stem;
        }
    }

    private void save(boolean askName) {
        String name = setName();
        if (askName || name.isEmpty()) {
            TextInputDialog d = new TextInputDialog(name);
            d.initOwner(stage);
            d.setTitle("Save Reference Set As");
            d.setHeaderText(null);
            d.setContentText("Name:");
            d.getEditor().setTooltip(new Tooltip("Name of the reference set in this project."));
            Optional<String> got = d.showAndWait();
            if (got.isEmpty()) {
                return;
            }
            name = got.get().strip();
            setCombo.getEditor().setText(name);
        }
        List<String> problems = draft.problems(name);
        if (!problems.isEmpty()) {
            validate();
            return;
        }
        if (project() == null) {
            status.setText(UnmixingPaths.NEEDS_PROJECT);
            return;
        }
        Path target = UnmixingPaths.forProject(project()).references().resolve(name + ".json");
        boolean overwrite = false;
        if (Files.exists(target)) {
            if (!target.equals(loadedFile)
                    && !confirm("A reference set named " + name + " already exists. Replace it?")) {
                return;
            }
            overwrite = true;
        }
        Path targetFinal = target;
        boolean overwriteFinal = overwrite;
        boolean leaveOutNames = withoutNames.isSelected();
        runTask("Saving " + name + "...", () -> {
            ReferenceSet saved = ReferenceRuns.save(
                    project(),
                    RunRecord.TRIGGER_DIALOG,
                    runner(),
                    draft,
                    targetFinal,
                    overwriteFinal,
                    leaveOutNames,
                    Clock.systemUTC());
            Platform.runLater(() -> {
                loadedFile = targetFinal;
                dirty = false;
                UnmixingPreferences.setLastReferenceSet(
                        saved.path().getFileName().toString());
                refreshSetList();
                setCombo.getEditor().setText(saved.name());
                status.setText("[OK] Saved " + saved.nComponents() + " components to " + targetFinal
                        + (leaveOutNames ? " without image names, file locations or annotation names." : "."));
                validate();
            });
        });
    }

    private boolean confirm(String text) {
        Alert a = new Alert(Alert.AlertType.CONFIRMATION, text, ButtonType.OK, ButtonType.CANCEL);
        a.initOwner(stage);
        a.initModality(Modality.WINDOW_MODAL);
        a.setTitle("Replace Reference Set");
        a.setHeaderText(null);
        return a.showAndWait().filter(b -> b == ButtonType.OK).isPresent();
    }

    /** Save / Discard / Cancel when there are unsaved edits; true to go ahead. */
    private boolean confirmDiscard() {
        if (!dirty || draft.components().isEmpty()) {
            return true;
        }
        ButtonType saveB = new ButtonType("Save", ButtonBar.ButtonData.YES);
        ButtonType discard = new ButtonType("Discard", ButtonBar.ButtonData.NO);
        Alert a = new Alert(
                Alert.AlertType.CONFIRMATION,
                "The reference set has unsaved changes.",
                saveB,
                discard,
                ButtonType.CANCEL);
        a.initOwner(stage);
        a.initModality(Modality.APPLICATION_MODAL);
        a.setTitle("Unsaved Reference Set");
        a.setHeaderText(null);
        Optional<ButtonType> b = a.showAndWait();
        if (b.isEmpty() || b.get() == ButtonType.CANCEL) {
            return false;
        }
        if (b.get() == saveB) {
            save(false);
            return false;
        }
        dirty = false;
        draft.clear();
        loadedFile = null;
        refresh();
        return true;
    }

    private static void restoreSpinner(Spinner<Integer> s, String key) {
        try {
            int v = Integer.parseInt(UnmixingPreferences.getReferenceSetting(key, String.valueOf(s.getValue())));
            s.getValueFactory().setValue(v);
        } catch (NumberFormatException e) {
            // keep the default
        }
    }
}
