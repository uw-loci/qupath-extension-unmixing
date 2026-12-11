/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.analysis;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The script Create script writes. */
class ProjectScriptTest {

    @Test
    void theDataCheckInTheScriptUsesTheRunsSolver() {
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("solver", "rl");
        String script = ProjectScript.render("p", List.of("a.tif"), "refs.json", "0".repeat(64), options, "0.1.0");
        assertTrue(
                script.contains("UnmixingScripts.check(project, imageNames, references, options.solver ?: 'nnls')"),
                script);
    }
}
