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
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ChoiceBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.image.ImageView;
import javafx.scene.image.PixelWriter;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Modality;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.unmixing.LumicCredits;
import qupath.ext.unmixing.analysis.UnmixPreview;
import qupath.ext.unmixing.scripting.UnmixingScripts;
import qupath.ext.unmixing.service.ApposeUnmixingService;
import qupath.lib.common.GeneralTools;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.gui.viewer.QuPathViewer;
import qupath.lib.images.ImageData;
import qupath.lib.objects.PathObject;
import qupath.lib.projects.Project;
import qupath.lib.regions.ImageRegion;

/**
 * The Unmixing Preview window (02a section 5): one grayscale panel per component plus the
 * residual for a small region, unmixed in memory. Not modal; a snapshot that does not follow
 * the image. Closing it stops a preview still being computed.
 */
public final class UnmixPreviewWindow {

    private static final Logger logger = LoggerFactory.getLogger(UnmixPreviewWindow.class);

    static final String TITLE = "Unmixing Preview";
    private static final double PANEL = 200;

    private static UnmixPreviewWindow instance;

    private final QuPathGUI qupath;
    private final Stage stage = new Stage();
    private final Label header = new Label();
    private final Label credit = new Label();
    private final Label status = new Label();
    private final ProgressBar progress = new ProgressBar(0);
    private final FlowPane panels = new FlowPane(10, 10);
    /** Contrast choices and the fraction each cuts off at each end; the first is the default. */
    static final Map<String, Double> SCALINGS = scalings();

    private final ChoiceBox<String> scaling = new ChoiceBox<>();
    private final RadioButton ownRange = new RadioButton("Each panel its own range");
    private final RadioButton sameRange = new RadioButton("Same range for all components");
    private final Label pointer = new Label(" ");
    private final Label summary = new Label();
    private final Button again = new Button("Preview again");

    private Project<BufferedImage> project;
    private ImageData<BufferedImage> imageData;
    private String references;
    private Map<String, Object> options;
    private UnmixPreview.Result result;
    private Map<String, Ranges> ranges = Map.of();
    private volatile Thread worker;
    private volatile AtomicBoolean canceled = new AtomicBoolean();

    /**
     * Display ranges of one preview for one contrast choice.
     *
     * @param own {low, high} of each band alone (components, then the residual)
     * @param shared {low, high} of all components pooled
     */
    record Ranges(float[][] own, float[] shared) {

        static Ranges of(UnmixPreview.Result r, double clip) {
            int nb = r.names().size();
            float[][] own = new float[nb][];
            int[] components = new int[nb - 1];
            for (int b = 0; b < nb; b++) {
                own[b] = r.displayRange(clip, b);
                if (b < nb - 1) {
                    components[b] = b;
                }
            }
            return new Ranges(own, r.displayRange(clip, components));
        }
    }

    /** A preview area: a box in image pixels and the annotation it came from (or null). */
    public record Area(ImageRegion box, PathObject annotation) {}

    /**
     * The area 02a names: the one selected area annotation, or (none selected) the visible part of
     * the viewer, at most 1024 x 1024 about its center.
     *
     * @throws IllegalArgumentException when several area annotations are selected
     */
    public static Area areaFromViewer(QuPathGUI qupath, ImageData<BufferedImage> data) {
        List<PathObject> selected = UnmixingScripts.selectedAreaAnnotations(data);
        var server = data.getServer();
        if (selected.size() > 1) {
            throw new IllegalArgumentException(
                    "Select one area annotation, or none to preview the visible part of the viewer.");
        }
        if (selected.size() == 1) {
            return new Area(
                    UnmixPreview.boxFor(selected.get(0).getROI(), server.getWidth(), server.getHeight()),
                    selected.get(0));
        }
        QuPathViewer viewer = qupath.getViewer();
        if (viewer == null || viewer.getImageData() != data) {
            return new Area(
                    UnmixPreview.centered(
                            0, 0, server.getWidth(), server.getHeight(), server.getWidth(), server.getHeight(), 0, 0),
                    null);
        }
        var r = viewer.getDisplayedRegionShape().getBounds2D();
        return new Area(
                UnmixPreview.centered(
                        r.getX(),
                        r.getY(),
                        r.getWidth(),
                        r.getHeight(),
                        server.getWidth(),
                        server.getHeight(),
                        Math.max(0, viewer.getZPosition()),
                        Math.max(0, viewer.getTPosition())),
                null);
    }

    /** Opens the window and computes a preview. Call on the FX thread. */
    public static void start(
            QuPathGUI qupath,
            Project<BufferedImage> project,
            ImageData<BufferedImage> data,
            String references,
            Map<String, Object> options,
            Area area) {
        if (instance == null) {
            instance = new UnmixPreviewWindow(qupath);
        }
        instance.project = project;
        instance.imageData = data;
        instance.references = references;
        instance.options = options;
        instance.stage.show();
        instance.stage.toFront();
        instance.compute(area);
    }

    private UnmixPreviewWindow(QuPathGUI qupath) {
        this.qupath = qupath;
        header.setWrapText(true);
        header.setStyle("-fx-font-weight: bold;");
        status.setWrapText(true);
        progress.setPrefWidth(160);
        ToggleGroup g = new ToggleGroup();
        ownRange.setToggleGroup(g);
        ownRange.setTooltip(new Tooltip("Scale each panel to its own values."));
        sameRange.setTooltip(new Tooltip("Scale every component panel the same, to compare them."));
        sameRange.setToggleGroup(g);
        ownRange.setSelected(true);
        g.selectedToggleProperty().addListener((v, o, n) -> showPanels());
        scaling.getItems().setAll(SCALINGS.keySet());
        scaling.setValue(scaling.getItems().get(0));
        scaling.setTooltip(
                new Tooltip("How values map to gray. Percentiles ignore a few extreme pixels. Display only."));
        scaling.setAccessibleText("Contrast");
        scaling.valueProperty().addListener((v, o, n) -> showPanels());
        panels.setRowValignment(javafx.geometry.VPos.TOP);
        ScrollPane scroll = new ScrollPane(panels);
        scroll.setFitToWidth(true);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        pointer.setTooltip(new Tooltip("Values under the pointer, in image pixel coordinates."));
        summary.setWrapText(true);
        summary.setMinHeight(Region.USE_PREF_SIZE);
        VBox center = new VBox(8, header, new HBox(8, status, progress), scroll, contrastRow(), pointer, summary);
        center.setPadding(new Insets(10));

        credit.setText("Computed by LUMIC " + LumicCredits.LUMIC_VERSION + ".");
        credit.setStyle("-fx-font-size: 90%;");
        again.setTooltip(new Tooltip("Preview the selected annotation, or the visible part of the viewer, again."));
        again.setOnAction(e -> {
            try {
                compute(areaFromViewer(qupath, imageData));
            } catch (IllegalArgumentException ex) {
                status.setText(ex.getMessage());
            }
        });
        Button close = new Button("Close");
        close.setTooltip(new Tooltip("Close the preview. No image was saved."));
        close.setCancelButton(true);
        close.setOnAction(e -> stage.hide());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox bottom = new HBox(8, credit, spacer, again, close);
        bottom.setAlignment(Pos.CENTER_LEFT);
        bottom.setPadding(new Insets(6, 10, 10, 10));

        stage.setScene(new Scene(new BorderPane(center, null, null, bottom, null), 900, 640));
        stage.setTitle(TITLE);
        stage.initOwner(qupath.getStage());
        stage.initModality(Modality.NONE);
        stage.setOnHidden(e -> stop());
    }

    private static Map<String, Double> scalings() {
        Map<String, Double> m = new LinkedHashMap<>();
        m.put("Percentile 0.5 to 99.5", UnmixPreview.DEFAULT_CLIP);
        m.put("Percentile 2 to 98", 0.02);
        m.put("Minimum to maximum", 0.0);
        return Collections.unmodifiableMap(m);
    }

    private HBox contrastRow() {
        HBox row = new HBox(12, new Label("Contrast:"), scaling, ownRange, sameRange);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private void compute(Area area) {
        stop();
        AtomicBoolean flag = new AtomicBoolean();
        canceled = flag;
        result = null;
        ranges = Map.of();
        panels.getChildren().clear();
        pointer.setText(" ");
        summary.setText("");
        header.setText(
                "Preview of " + area.box().getWidth() + " x " + area.box().getHeight() + " pixels at ("
                        + area.box().getX() + ", " + area.box().getY() + ")...");
        status.setText("Unmixing...");
        progress.setProgress(-1);
        progress.setVisible(true);
        again.setDisable(true);
        Thread t = new Thread(
                () -> {
                    try {
                        UnmixPreview.Result r = UnmixingScripts.preview(
                                project,
                                imageData,
                                references,
                                options,
                                area.box(),
                                area.annotation(),
                                flag::get,
                                (done, total) -> Platform.runLater(() -> {
                                    if (!flag.get()) {
                                        status.setText("Unmixing tile " + done + " of " + total + "...");
                                        progress.setProgress(done / (double) total);
                                    }
                                }));
                        Map<String, Ranges> rs = new LinkedHashMap<>();
                        SCALINGS.forEach((name, clip) -> rs.put(name, Ranges.of(r, clip)));
                        Platform.runLater(() -> {
                            if (!flag.get()) {
                                show(r, rs);
                            }
                        });
                    } catch (CancellationException e) {
                        logger.info("Preview stopped");
                    } catch (Exception e) {
                        if (flag.get()) {
                            logger.info("Preview stopped: {}", e.getMessage());
                            return;
                        }
                        logger.error("Preview failed: {}", e.getMessage(), e);
                        Platform.runLater(() -> status.setText("[FAIL] " + e.getMessage()
                                + " Details: Extensions > Spectral Unmixing > Python console."));
                    } finally {
                        Platform.runLater(() -> {
                            if (canceled == flag) {
                                progress.setVisible(false);
                                again.setDisable(false);
                                worker = null;
                            }
                        });
                    }
                },
                "unmixing-preview");
        t.setDaemon(true);
        worker = t;
        t.start();
    }

    /** Stops a preview being computed: no more tiles, and the running tile's process restarts. */
    private void stop() {
        Thread t = worker;
        canceled.set(true);
        if (t != null && t.isAlive()) {
            int n = ApposeUnmixingService.getInstance().restartBusyFor(t);
            logger.info("Preview canceled; restarting {} Python process(es)", n);
        }
        worker = null;
        progress.setVisible(false);
        again.setDisable(false);
    }

    private void show(UnmixPreview.Result r, Map<String, Ranges> rs) {
        result = r;
        ranges = rs;
        header.setText(r.header());
        credit.setText(r.credit());
        status.setText("");
        var s = r.stats();
        summary.setText(String.format(
                        Locale.ROOT,
                        "Unresolved pixels: %d.   Residual / signal over the region: %s %%.",
                        s.nanPixels(),
                        Double.isNaN(s.relativeResidual())
                                ? "-"
                                : GeneralTools.formatNumber(s.relativeResidual() * 100, 2))
                + (r.remixText().isEmpty() ? "" : "\n" + r.remixText())
                + (r.saturationText().isEmpty() ? "" : "\n" + r.saturationText()));
        summary.setTooltip(
                r.remix() == null
                        ? null
                        : new Tooltip(
                                r.remix().method() + " Sample: " + r.remix().sample() + "."));
        showPanels();
    }

    private void showPanels() {
        UnmixPreview.Result r = result;
        panels.getChildren().clear();
        if (r == null) {
            return;
        }
        int nb = r.names().size();
        Ranges chosen = ranges.get(scaling.getValue());
        if (chosen == null) {
            return;
        }
        List<VBox> boxes = new ArrayList<>();
        boolean relativeMode = options != null && "relative".equals(options.get("residual"));
        for (int b = 0; b < nb; b++) {
            boolean component = b < nb - 1;
            float[] mm = sameRange.isSelected() && component ? chosen.shared() : chosen.own()[b];
            String note = null;
            if (!component) {
                // The residual never gets a stretch of its own: from 0, up to at least the typical signal.
                float signal = typicalSignal(r.bands()[b], r.stats().relativeResidual(), relativeMode);
                boolean known = signal > 0;
                float top = known ? Math.max(mm[1], signal) : mm[1];
                if (!known) {
                    note = "Black = explained by the references.";
                } else if (mm[1] > signal) {
                    note = "Black = explained by the references. Some pixels keep more than the region's typical "
                            + "signal unexplained.";
                } else {
                    note = "Black = explained by the references; white = as large as the region's typical signal.";
                }
                mm = new float[] {0, top > 0 ? top : 1};
            }
            ImageView view = new ImageView(render(r, b, mm[0], mm[1]));
            view.setPreserveRatio(true);
            view.setSmooth(false);
            double scale = PANEL / Math.max(r.width(), r.height());
            view.setFitWidth(r.width() * scale);
            view.setFitHeight(r.height() * scale);
            view.setAccessibleText(r.names().get(b) + " abundance panel");
            view.setOnMouseMoved(e -> {
                int px = (int) Math.min(r.width() - 1, Math.max(0, e.getX() / scale));
                int py = (int) Math.min(r.height() - 1, Math.max(0, e.getY() / scale));
                pointer.setText(pointerText(r, px, py));
            });
            Label name = new Label(r.names().get(b));
            name.setStyle("-fx-font-weight: bold;");
            Label range = new Label(formatValue(mm[0]) + " - " + formatValue(mm[1]));
            VBox box = new VBox(2, name, view, range);
            if (note != null) {
                Label help = new Label(note);
                help.setWrapText(true);
                help.setMaxWidth(PANEL);
                help.setPrefWidth(PANEL);
                help.setMinHeight(Region.USE_PREF_SIZE);
                help.setStyle("-fx-font-size: 90%; -fx-opacity: 0.85;");
                box.getChildren().add(help);
            }
            boxes.add(box);
        }
        panels.getChildren().setAll(boxes);
    }

    /**
     * The region's typical pixel signal in the residual's units: the root mean square of the
     * input, which is rms(residual) / (||R|| / ||X||) for the per-pixel rms residual, and 1 for
     * the relative residual. A residual scaled up to this reads dark when the fit is good, instead
     * of being stretched from its own minimum to its own maximum.
     *
     * @return the signal, or NaN when it cannot be known (no signal, or every value NaN)
     */
    static float typicalSignal(float[] residual, double relativeResidual, boolean relativeMode) {
        if (relativeMode) {
            return 1f;
        }
        if (!(relativeResidual > 0) || Double.isInfinite(relativeResidual)) {
            return Float.NaN;
        }
        double sum = 0;
        long n = 0;
        for (float v : residual) {
            if (!Float.isNaN(v)) {
                sum += (double) v * v;
                n++;
            }
        }
        return n == 0 ? Float.NaN : (float) (Math.sqrt(sum / n) / relativeResidual);
    }

    /** About four significant figures, so ranges stay readable at any scale. */
    static String formatValue(double v) {
        double a = Math.abs(v);
        int decimals = a >= 1000 || a == 0 ? 0 : a >= 100 ? 1 : a >= 10 ? 2 : a >= 1 ? 3 : 4;
        return GeneralTools.formatNumber(v, decimals);
    }

    static String pointerText(UnmixPreview.Result r, int px, int py) {
        StringBuilder sb = new StringBuilder(String.format(
                Locale.ROOT,
                "Pointer at (%d, %d):",
                r.box().getX() + px,
                r.box().getY() + py));
        for (int b = 0; b < r.names().size(); b++) {
            sb.append("  ").append(r.names().get(b)).append(' ').append(formatValue(r.value(b, px, py)));
        }
        return sb.toString();
    }

    private static WritableImage render(UnmixPreview.Result r, int b, float min, float max) {
        WritableImage img = new WritableImage(r.width(), r.height());
        PixelWriter pw = img.getPixelWriter();
        float span = max > min ? max - min : 1;
        for (int y = 0; y < r.height(); y++) {
            for (int x = 0; x < r.width(); x++) {
                float v = r.value(b, x, y);
                double g = Float.isNaN(v) ? 0 : Math.max(0, Math.min(1, (v - min) / span));
                pw.setColor(x, y, Color.gray(g));
            }
        }
        return img;
    }
}
