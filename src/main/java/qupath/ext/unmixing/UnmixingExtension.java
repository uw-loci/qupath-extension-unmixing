/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing;

import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.TextArea;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.unmixing.preferences.UnmixingPreferences;
import qupath.ext.unmixing.ui.PythonConsoleWindow;
import qupath.ext.unmixing.ui.ReferenceSpectraWindow;
import qupath.ext.unmixing.ui.RunHistoryWindow;
import qupath.ext.unmixing.ui.SetupEnvironmentDialog;
import qupath.ext.unmixing.ui.UnmixImagesDialog;
import qupath.ext.unmixing.ui.UnmixProgressWindow;
import qupath.fx.dialogs.Dialogs;
import qupath.lib.common.Version;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.gui.extensions.GitHubProject;
import qupath.lib.gui.extensions.QuPathExtension;

/**
 * Spectral unmixing in QuPath, done by LUMIC (Linear Unmixing for Microscopy, Centre for
 * Cellular Imaging, University of Gothenburg) running in an Appose Python environment.
 */
public class UnmixingExtension implements QuPathExtension, GitHubProject {

    private static final Logger logger = LoggerFactory.getLogger(UnmixingExtension.class);

    static final String NAME = "Spectral Unmixing (LUMIC)";
    private static final String MENU = "Spectral Unmixing";
    private static final String DESCRIPTION = "Linear spectral unmixing of lambda stacks, and crosstalk "
            + "correction of filter-channel images, with reference spectra, using LUMIC (Linear Unmixing for "
            + "Microscopy) by the Centre for Cellular Imaging, University of Gothenburg.";

    private boolean installed;

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return DESCRIPTION;
    }

    @Override
    public Version getQuPathVersion() {
        return Version.parse("v0.7.0");
    }

    @Override
    public GitHubRepo getRepository() {
        return GitHubRepo.create(NAME, "uw-loci", "qupath-extension-unmixing");
    }

    @Override
    public void installExtension(QuPathGUI qupath) {
        if (installed) {
            return;
        }
        installed = true;
        UnmixingPreferences.installPreferences();
        UnmixingPreferences.installPreferencePane(qupath);

        Menu menu = qupath.getMenu("Extensions>" + MENU, true);

        MenuItem references = new MenuItem("Reference spectra...");
        references.setOnAction(e -> ReferenceSpectraWindow.show(qupath));
        RunHistoryWindow.setLoadReferencesHandler(path -> ReferenceSpectraWindow.showWith(qupath, path));

        MenuItem unmix = new MenuItem("Unmix images...");
        unmix.setOnAction(e -> UnmixImagesDialog.show(qupath));
        unmix.disableProperty().bind(qupath.imageDataProperty().isNull());

        MenuItem history = new MenuItem("Run history...");
        history.setOnAction(e -> RunHistoryWindow.show(qupath));
        history.disableProperty().bind(qupath.projectProperty().isNull());

        MenuItem progress = new MenuItem("Show run progress");
        progress.setOnAction(e -> UnmixProgressWindow.showCurrent());

        MenuItem setup = new MenuItem("Set up Python environment...");
        setup.setOnAction(e -> new SetupEnvironmentDialog(qupath.getStage()).show());

        MenuItem console = new MenuItem("Python console");
        console.setOnAction(e -> PythonConsoleWindow.getInstance().show());

        MenuItem guide = new MenuItem("User guide (web)");
        guide.setOnAction(e -> QuPathGUI.openInBrowser(LumicCredits.USER_GUIDE));

        MenuItem about = new MenuItem("About LUMIC and how to cite it...");
        about.setOnAction(e -> showAbout());

        menu.getItems()
                .addAll(
                        references,
                        unmix,
                        history,
                        progress,
                        new SeparatorMenuItem(),
                        setup,
                        console,
                        new SeparatorMenuItem(),
                        guide,
                        about);
        // Only offered once a run has been started in this session.
        menu.setOnShowing(e -> progress.setDisable(!UnmixProgressWindow.hasRun()));
        progress.setDisable(true);

        logger.info("Installed {} (LUMIC {})", NAME, LumicCredits.LUMIC_VERSION);
    }

    /** Shows the About LUMIC text. Call on the FX thread. */
    public static void showAbout() {
        TextArea text = new TextArea(LumicCredits.ABOUT_TEXT);
        text.setEditable(false);
        text.setWrapText(true);
        text.setPrefColumnCount(72);
        text.setPrefRowCount(26);
        // Tall enough at the default font for every line, including the links at the end.
        text.setPrefHeight(470);
        Dialogs.showMessageDialog("About LUMIC", text);
    }
}
