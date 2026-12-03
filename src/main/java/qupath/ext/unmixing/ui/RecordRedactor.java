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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import qupath.ext.unmixing.run.RunRecord;

/**
 * Makes a copy of a run's details that can go into a public bug report: image names, image and
 * output file names, the project folder and the home folder are replaced by neutral labels.
 * Anything else the user typed (set, component and class names) is kept, so the copy still needs
 * a look before it is posted.
 */
final class RecordRedactor {

    private RecordRedactor() {}

    /**
     * @param text run.txt, or the record as text
     * @param rec the run's record, which lists the names to replace
     * @param home the user's home folder, or null
     * @return the text with every listed name and path replaced
     */
    static String redact(String text, RunRecord rec, String home) {
        Map<String, String> swaps = new LinkedHashMap<>();
        if (rec.project != null) {
            // QuPath names a project after its folder, e.g. "t4b/project.qpproj".
            put(swaps, rec.project.path, "<project folder>");
            put(swaps, rec.project.name, "<project>");
        }
        for (int i = 0; i < rec.images.size(); i++) {
            RunRecord.ImageResult im = rec.images.get(i);
            String n = Integer.toString(i + 1);
            put(swaps, im.sourceUri, "<image file " + n + ">");
            put(swaps, im.outputFile, "<output file " + n + ">");
            put(swaps, im.supersededFile, "<earlier output file " + n + ">");
            put(swaps, im.sourceName, "image " + n);
        }
        if (rec.build != null) {
            // Reference builds and previews name the one image they read here.
            put(swaps, rec.build.imageUri, "<image file>");
            put(swaps, rec.build.imageName, "the image");
        }
        put(swaps, home, "<home>");
        // Longest first, so a file name is replaced whole before the image name inside it.
        List<Map.Entry<String, String>> order = new ArrayList<>(swaps.entrySet());
        order.sort(Comparator.comparingInt(
                        (Map.Entry<String, String> e) -> e.getKey().length())
                .reversed());
        String out = text;
        for (Map.Entry<String, String> e : order) {
            out = out.replace(e.getKey(), e.getValue());
        }
        return out;
    }

    private static void put(Map<String, String> swaps, String from, String to) {
        if (from != null && from.length() >= 3 && !swaps.containsKey(from)) {
            swaps.put(from, to);
        }
    }
}
