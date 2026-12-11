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
import java.nio.file.Path;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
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
import qupath.ext.unmixing.scripting.UnmixingScripts;
import qupath.fx.dialogs.Dialogs;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.projects.Project;

/** Shows a generated project script to copy, save in the project, or open in the Script Editor. */
public final class ProjectScriptWindow {

    private static final Logger logger = LoggerFactory.getLogger(ProjectScriptWindow.class);

    static final String TITLE = "Unmixing Project Script";

    private ProjectScriptWindow() {}

    /**
     * Opens the window. Call on the FX thread.
     *
     * @param images number of images the script unmixes, for the explanation line
     */
    public static void show(QuPathGUI qupath, Project<BufferedImage> project, String script, int images) {
        show(
                qupath,
                project,
                script,
                "This script repeats these settings on " + images + " image" + (images == 1 ? "" : "s")
                        + ". It runs the same data check first and skips refused images. "
                        + "Run it once from the Script Editor with Run (not Run for project).",
                "Unmix project",
                true);
    }

    /**
     * Opens the window with another explanation line, e.g. for a run's rerun script. Call on the FX
     * thread.
     *
     * @param editorName tab name in the Script Editor
     * @param canSave whether to offer Save to project
     */
    public static void show(
            QuPathGUI qupath,
            Project<BufferedImage> project,
            String script,
            String introText,
            String editorName,
            boolean canSave) {
        Stage stage = new Stage();
        Label intro = new Label(introText);
        intro.setWrapText(true);
        TextArea text = new TextArea(script);
        text.setEditable(false);
        text.setWrapText(false);
        text.setStyle("-fx-font-family: monospace;");
        VBox.setVgrow(text, Priority.ALWAYS);
        Label saved = new Label();
        saved.setWrapText(true);

        Button copy = new Button("Copy");
        copy.setTooltip(new Tooltip("Copy the script to the clipboard."));
        copy.setOnAction(e -> {
            ClipboardContent c = new ClipboardContent();
            c.putString(script);
            Clipboard.getSystemClipboard().setContent(c);
        });
        Button save = new Button("Save to project");
        save.setTooltip(new Tooltip("Save the script in <project>/unmixing/scripts/."));
        save.setOnAction(e -> {
            try {
                Path file = UnmixingScripts.saveProjectScript(project, script);
                saved.setText("Saved to: " + file);
            } catch (IOException ex) {
                logger.error("Could not save the script: {}", ex.getMessage(), ex);
                Dialogs.showErrorMessage(TITLE + " - Error", "Could not save the script: " + ex.getMessage());
            }
        });
        Button open = new Button("Open in Script Editor");
        open.setTooltip(new Tooltip("Open the script in QuPath's Script Editor, ready to Run."));
        open.setOnAction(e -> {
            var editor = qupath.getScriptEditor();
            if (editor != null) {
                editor.showScript(editorName, script);
            }
        });
        Button close = new Button("Close");
        close.setTooltip(new Tooltip("Close this window."));
        close.setCancelButton(true);
        close.setOnAction(e -> stage.close());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        save.setVisible(canSave);
        save.setManaged(canSave);
        VBox root = new VBox(8, intro, text, new HBox(8, copy, save, open, spacer, close), saved);
        root.setPadding(new Insets(10));
        stage.setScene(new Scene(root, 820, 620));
        stage.setTitle(TITLE);
        stage.initOwner(qupath.getStage());
        stage.initModality(Modality.NONE);
        stage.show();
    }
}
