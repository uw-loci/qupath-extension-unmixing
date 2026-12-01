/*
 * Copyright 2026 Mike Nelson and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.preferences;

import javafx.beans.property.IntegerProperty;
import javafx.beans.property.StringProperty;
import qupath.fx.prefs.controlsfx.PropertyItemBuilder;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.gui.prefs.PathPrefs;

/** Persistent preferences of the Spectral Unmixing extension. */
public final class UnmixingPreferences {

    private static final String PREFIX = "unmixing.";
    private static final String CATEGORY = "Spectral Unmixing";

    private static StringProperty envBaseDir;
    private static StringProperty envLastBuiltDir;
    private static StringProperty lastSpectraFile;
    private static StringProperty normalization;
    private static IntegerProperty workers;
    private static boolean installed;
    private static boolean paneInstalled;

    /** Choices for how reference spectra are scaled before the fit. */
    public static final java.util.List<String> NORMALIZATIONS = java.util.List.of("none", "L1", "L2");

    private UnmixingPreferences() {}

    /** Creates the persistent properties. Idempotent. */
    public static synchronized void installPreferences() {
        if (installed) {
            return;
        }
        envBaseDir = PathPrefs.createPersistentPreference(PREFIX + "env.baseDir", "");
        envLastBuiltDir = PathPrefs.createPersistentPreference(PREFIX + "env.lastBuiltDir", "");
        lastSpectraFile = PathPrefs.createPersistentPreference(PREFIX + "lastSpectraFile", "");
        normalization = PathPrefs.createPersistentPreference(PREFIX + "normalization", "none");
        workers = PathPrefs.createPersistentPreference(PREFIX + "workers", 0);
        installed = true;
    }

    /** Adds the environment-location preference to QuPath's Preferences pane. */
    public static synchronized void installPreferencePane(QuPathGUI qupath) {
        if (qupath == null || paneInstalled) {
            return;
        }
        installPreferences();
        paneInstalled = true;
        qupath.getPreferencePane()
                .getPropertySheet()
                .getItems()
                .add(new PropertyItemBuilder<>(envBaseDir, String.class)
                        .propertyType(PropertyItemBuilder.PropertyType.DIRECTORY)
                        .name("Python environment location")
                        .category(CATEGORY)
                        .description("Directory the Python environment (LUMIC and its dependencies) is built "
                                + "under. Leave blank for the default (~/.local/share/appose). Set it when the "
                                + "home directory is quota-limited. A change takes effect after restarting "
                                + "QuPath, or at once with Set up Python environment... > Rebuild environment. "
                                + "The old environment is left alone; you are asked about removing it only "
                                + "after the new one works.")
                        .build());
        qupath.getPreferencePane()
                .getPropertySheet()
                .getItems()
                .add(new PropertyItemBuilder<>(workers, Integer.class)
                        .name("Python processes")
                        .category(CATEGORY)
                        .description("How many Python processes unmix at once. 0 = automatic: half the CPU "
                                + "cores, at most 4. Each Python process uses about 0.3-0.7 GB of memory; "
                                + "fewer are started when free memory is short. More processes help most "
                                + "above six components.")
                        .build());
    }

    /** @return base directory for the environment, or "" for the Appose default */
    public static String getEnvBaseDir() {
        installPreferences();
        return envBaseDir.get();
    }

    /** @return directory an environment was last built at, or "" */
    public static String getEnvLastBuiltDir() {
        installPreferences();
        return envLastBuiltDir.get();
    }

    public static void setEnvLastBuiltDir(String v) {
        installPreferences();
        envLastBuiltDir.set(v == null ? "" : v);
    }

    /** @return the reference-spectra file chosen last, or "" */
    public static String getLastSpectraFile() {
        installPreferences();
        return lastSpectraFile.get();
    }

    public static void setLastSpectraFile(String v) {
        installPreferences();
        lastSpectraFile.set(v == null ? "" : v);
    }

    /** @return "none", "L1" or "L2" */
    public static String getNormalization() {
        installPreferences();
        return normalization.get();
    }

    public static void setNormalization(String v) {
        installPreferences();
        normalization.set(v == null ? "none" : v);
    }

    /** @return requested number of Python processes; 0 = automatic */
    public static int getWorkers() {
        installPreferences();
        return Math.max(0, workers.get());
    }

    public static void setWorkers(int n) {
        installPreferences();
        workers.set(Math.max(0, n));
    }
}
