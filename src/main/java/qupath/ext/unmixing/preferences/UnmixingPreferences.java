/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.preferences;

import javafx.beans.property.BooleanProperty;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.StringProperty;
import qupath.ext.unmixing.service.ApposeGpu;
import qupath.fx.prefs.controlsfx.PropertyItemBuilder;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.gui.prefs.PathPrefs;

/** Persistent preferences of the Spectral Unmixing extension. */
public final class UnmixingPreferences {

    private static final String PREFIX = "unmixing.";
    private static final String CATEGORY = "Spectral Unmixing";

    private static StringProperty envBaseDir;
    private static StringProperty envLastBuiltDir;
    private static StringProperty lastReferenceSet;
    private static StringProperty scope;
    private static StringProperty region;
    private static StringProperty planes;
    private static StringProperty output;
    private static StringProperty nameTemplate;
    private static BooleanProperty addResidual;
    private static BooleanProperty copyAnnotations;
    private static StringProperty existingPolicy;
    private static StringProperty unresolvedPolicy;
    private static StringProperty normalization;
    private static IntegerProperty workers;
    private static BooleanProperty gpuSolver;
    private static StringProperty solver;
    private static IntegerProperty rlIterations;
    private static javafx.beans.property.DoubleProperty rlTolerance;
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
        lastReferenceSet = PathPrefs.createPersistentPreference(PREFIX + "lastReferenceSet", "");
        normalization = PathPrefs.createPersistentPreference(PREFIX + "normalization", "L1");
        scope = PathPrefs.createPersistentPreference(PREFIX + "scope", "current");
        region = PathPrefs.createPersistentPreference(PREFIX + "region", "image");
        planes = PathPrefs.createPersistentPreference(PREFIX + "planes", "current");
        output = PathPrefs.createPersistentPreference(PREFIX + "outputKind", "image");
        nameTemplate = PathPrefs.createPersistentPreference(PREFIX + "nameTemplate", "{image} [unmixed: {refs}]");
        addResidual = PathPrefs.createPersistentPreference(PREFIX + "addResidual", true);
        copyAnnotations = PathPrefs.createPersistentPreference(PREFIX + "copyAnnotations", true);
        existingPolicy = PathPrefs.createPersistentPreference(PREFIX + "existingOutputPolicy", "update");
        unresolvedPolicy = PathPrefs.createPersistentPreference(PREFIX + "unresolvedPolicy", "zero");
        workers = PathPrefs.createPersistentPreference(PREFIX + "workers", 0);
        gpuSolver = PathPrefs.createPersistentPreference(PREFIX + "gpuSolver", false);
        // Same defaults as UnmixingSettings (SOLVER_NNLS, RL_DEFAULT_ITERATIONS, RL_DEFAULT_TOLERANCE).
        solver = PathPrefs.createPersistentPreference(PREFIX + "solver", "nnls");
        rlIterations = PathPrefs.createPersistentPreference(PREFIX + "rlIterations", 1000);
        rlTolerance = PathPrefs.createPersistentPreference(PREFIX + "rlTolerance", 1e-4);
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
                                + "cores, at most 4. Each Python process uses about 0.3 GB (5 channels) to 0.65 GB "
                                + "(32 channels) of memory; "
                                + "fewer are started when free memory is short. More processes help most "
                                + "above six components.")
                        .build());
        qupath.getPreferencePane()
                .getPropertySheet()
                .getItems()
                .add(new PropertyItemBuilder<>(gpuSolver, Boolean.class)
                        .name("Use the GPU solver (NVIDIA)")
                        .category(CATEGORY)
                        .description("Solve the abundances on an NVIDIA graphics card with the extension's own "
                                + "solver, checked against LUMIC on a sample of every tile; a tile that differs "
                                + "is solved by LUMIC instead. Needs the optional GPU environment (Set up Python "
                                + "environment... > Install GPU solver). Off by default. Takes effect at the next "
                                + "run. The card is the one chosen in \"GPU device (all Appose extensions)\".")
                        .build());
        qupath.getPreferencePane()
                .getPropertySheet()
                .getItems()
                .add(new PropertyItemBuilder<>(ApposeGpu.preferenceProperty(), String.class)
                        .propertyType(PropertyItemBuilder.PropertyType.CHOICE)
                        .choices(ApposeGpu.preferenceChoices())
                        .name(ApposeGpu.PREFERENCE_NAME)
                        .category(CATEGORY)
                        .description(ApposeGpu.preferenceDescription())
                        .build());
    }

    /** @return base directory for the environment, or "" for the Appose default */
    public static String getEnvBaseDir() {
        installPreferences();
        return envBaseDir.get();
    }

    /** @param dir base directory for the environment, or "" for the Appose default */
    public static void setEnvBaseDir(String dir) {
        installPreferences();
        envBaseDir.set(dir == null ? "" : dir.strip());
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

    /** @return the reference set chosen last (as typed or browsed), or "" */
    public static String getLastReferenceSet() {
        installPreferences();
        return lastReferenceSet.get();
    }

    public static void setLastReferenceSet(String v) {
        installPreferences();
        lastReferenceSet.set(v == null ? "" : v);
    }

    /** @return the Unmix Images dialog's remembered settings, as option values */
    public static java.util.Map<String, Object> getDialogSettings() {
        installPreferences();
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("region", region.get());
        m.put("planes", planes.get());
        m.put("output", output.get());
        m.put("name", nameTemplate.get());
        m.put("residual", addResidual.get());
        m.put("copyAnnotations", copyAnnotations.get());
        m.put("existing", existingPolicy.get());
        m.put("nanPolicy", unresolvedPolicy.get());
        return m;
    }

    /** Remembers the Unmix Images dialog's settings. */
    public static void setDialogSettings(
            String regionValue,
            String planesValue,
            String outputValue,
            String name,
            boolean residual,
            boolean copy,
            String existing,
            String nanPolicy) {
        installPreferences();
        region.set(regionValue);
        planes.set(planesValue);
        output.set(outputValue);
        nameTemplate.set(name);
        addResidual.set(residual);
        copyAnnotations.set(copy);
        existingPolicy.set(existing);
        unresolvedPolicy.set(nanPolicy);
    }

    /** @return the Unmix Images scope chosen last: "current" or "project" */
    public static String getScope() {
        installPreferences();
        return "project".equals(scope.get()) ? "project" : "current";
    }

    /** Remembers the Unmix Images scope: "current" or "project". */
    public static void setScope(String v) {
        installPreferences();
        scope.set("project".equals(v) ? "project" : "current");
    }

    private static final java.util.Map<String, StringProperty> REFERENCE_SETTINGS = new java.util.HashMap<>();

    /**
     * A remembered Reference Spectra setting (02a section 10 keys such as {@code mcr.npc} or
     * {@code curves.detector}), stored as {@code unmixing.<key>}.
     */
    public static synchronized String getReferenceSetting(String key, String def) {
        return REFERENCE_SETTINGS
                .computeIfAbsent(key, k -> PathPrefs.createPersistentPreference(PREFIX + k, def))
                .get();
    }

    /** Remembers a Reference Spectra setting. */
    public static synchronized void setReferenceSetting(String key, String value) {
        REFERENCE_SETTINGS
                .computeIfAbsent(key, k -> PathPrefs.createPersistentPreference(PREFIX + k, value))
                .set(value);
    }

    /** @return "none", "L1" or "L2" */
    public static String getNormalization() {
        installPreferences();
        return normalization.get();
    }

    public static void setNormalization(String v) {
        installPreferences();
        normalization.set(v == null ? "L1" : v);
    }

    /** @return the dialog's last solver, "nnls" or "rl" */
    public static String getSolver() {
        installPreferences();
        return "rl".equals(solver.get()) ? "rl" : "nnls";
    }

    public static void setSolver(String v) {
        installPreferences();
        solver.set("rl".equals(v) ? "rl" : "nnls");
    }

    /** @return the dialog's last Richardson-Lucy iteration limit */
    public static int getRlIterations() {
        installPreferences();
        return rlIterations.get();
    }

    /** @return the dialog's last Richardson-Lucy tolerance */
    public static double getRlTolerance() {
        installPreferences();
        return rlTolerance.get();
    }

    /** Stores the dialog's Richardson-Lucy stopping rule. */
    public static void setRlStop(int iterations, double tolerance) {
        installPreferences();
        rlIterations.set(iterations);
        rlTolerance.set(tolerance);
    }

    /** @return true when the user turned the optional GPU solver on */
    public static boolean getGpuSolver() {
        installPreferences();
        return gpuSolver.get();
    }

    public static void setGpuSolver(boolean on) {
        installPreferences();
        gpuSolver.set(on);
    }

    /** @return the GPU solver preference, for binding a check box */
    public static BooleanProperty gpuSolverProperty() {
        installPreferences();
        return gpuSolver;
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
