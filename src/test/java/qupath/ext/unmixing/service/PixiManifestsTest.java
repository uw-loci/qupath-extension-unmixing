/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import qupath.ext.unmixing.analysis.UnmixingSettings;

/** The optional GPU environment stays the CPU environment plus CuPy, and Java and Python agree on its limits. */
class PixiManifestsTest {

    private static final String BASE = "qupath/ext/unmixing/";

    /** {@code name = "spec"} lines of one TOML table. */
    static Map<String, String> table(String toml, String name) {
        Map<String, String> out = new LinkedHashMap<>();
        boolean in = false;
        for (String raw : toml.split("\n")) {
            String line = raw.strip();
            if (line.startsWith("[")) {
                in = line.equals("[" + name + "]");
                continue;
            }
            int eq = line.indexOf('=');
            if (in && !line.startsWith("#") && eq > 0) {
                out.put(line.substring(0, eq).strip(), line.substring(eq + 1).strip());
            }
        }
        return out;
    }

    @Test
    void gpuManifestHasEveryCpuDependencyWithTheSamePin() throws IOException {
        String cpu = ApposeSupport.loadResource(BASE + "pixi.toml");
        String gpu = ApposeSupport.loadResource(BASE + "pixi-gpu.toml");
        for (String t : new String[] {"dependencies", "pypi-dependencies"}) {
            Map<String, String> c = table(cpu, t);
            Map<String, String> g = table(gpu, t);
            assertFalse(c.isEmpty(), t);
            c.forEach((k, v) -> assertEquals(v, g.get(k), "[" + t + "] " + k + " in pixi-gpu.toml"));
        }
        assertTrue(table(gpu, "dependencies").containsKey("cupy-core"));
        assertFalse(gpu.contains("osx-"), "the GPU environment is NVIDIA only");
    }

    @Test
    void gpuLockIsBundledBesideItsManifest() throws IOException {
        String lock = ApposeSupport.loadResource(BASE + "pixi-gpu.lock");
        assertTrue(lock.contains("cupy-core"));
        assertTrue(lock.contains("lumic"));
    }

    @Test
    void javaAndPythonAgreeOnTheGpuLimits() throws IOException {
        String init = ApposeSupport.loadResource(BASE + "scripts/init_unmixing.py");
        assertTrue(
                init.contains("\nGPU_MAX_COMPONENTS = " + UnmixingSettings.GPU_MAX_COMPONENTS + "\n"),
                "GPU_MAX_COMPONENTS differs between UnmixingSettings and init_unmixing.py");
        assertTrue(
                init.contains("\nGPU_TOLERANCE = " + pythonNumber(UnmixingSettings.GPU_TOLERANCE) + "\n"),
                "GPU_TOLERANCE differs between UnmixingSettings and init_unmixing.py");
    }

    private static String pythonNumber(double v) {
        return String.format(java.util.Locale.ROOT, "%.0e", v).replace("e-0", "e-");
    }
}
