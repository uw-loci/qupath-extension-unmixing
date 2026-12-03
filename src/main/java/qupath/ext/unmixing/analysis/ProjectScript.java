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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import qupath.ext.unmixing.LumicCredits;
import qupath.ext.unmixing.run.ScriptTemplates;

/** The generated project script (D4): one script, run once, that checks and unmixes a list of images. */
public final class ProjectScript {

    private ProjectScript() {}

    /**
     * @param purpose the line under the title, e.g. "This script repeats these settings on 3 images."
     * @param imageNames images to unmix, in order
     * @param references reference file as the script names it (relative to the project, or absolute)
     * @param sha256 the reference file's SHA-256, for the header
     * @param options option map ({@link UnmixingSettings#toOptions()})
     * @param lumicVersion LUMIC version for the header
     * @return the script text (ASCII)
     */
    public static String render(
            String purpose,
            List<String> imageNames,
            String references,
            String sha256,
            Map<String, ?> options,
            String lumicVersion) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("LUMIC_VERSION", lumicVersion);
        v.put("GENERATED_UTC", Instant.now().toString());
        v.put("PURPOSE", purpose);
        v.put("REFERENCES_DISPLAY", asciiOnly(references));
        v.put("REFERENCES_SHA", sha256);
        v.put("LUMIC_CITATION", LumicCredits.DOI_URL);
        v.put("IMAGE_NAMES_LITERAL", ScriptTemplates.groovyList(imageNames));
        v.put("REFERENCES_LITERAL", ScriptTemplates.groovyString(references));
        v.put("OPTIONS_LITERAL", ScriptTemplates.groovyMap(options));
        try {
            return ScriptTemplates.render("unmix_project.groovy.template", v);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String asciiOnly(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            sb.append(c < 0x20 || c > 0x7E ? '?' : c);
        }
        return sb.toString();
    }
}
