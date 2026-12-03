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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import qupath.ext.unmixing.run.RunRecord;

class RecordRedactorTest {

    @Test
    void imageNamesFilesAndFoldersAreReplaced() {
        String name = "S26-001234_A1_Panel7_[17572,60173]_component_data.tif";
        RunRecord rec = RunRecord.start("20261203-131500-ab39d1", RunRecord.KIND_UNMIX, RunRecord.TRIGGER_SCRIPT);
        rec.project = new RunRecord.ProjectInfo();
        rec.project.name = "t4b/project.qpproj";
        rec.project.path = "/home/someone/work/t4b";
        RunRecord.ImageResult im = new RunRecord.ImageResult();
        im.sourceName = name;
        im.sourceUri = "file:/home/someone/slides/" + name;
        im.outputFile =
                "unmixing/images/S26-001234_A1_Panel7_[17572,60173]_compo__refs__20261203-131500-ab39d1.ome.tif";
        im.outputEntryName = name + " [unmixed: refs]";
        rec.images.add(im);
        String text = "Project: t4b/project.qpproj (/home/someone/work/t4b)\n"
                + "  [WARNING] " + name + ": 1.04 % of sampled pixels are at the maximum value. (W6)\n"
                + "  " + name + ": complete -> " + im.outputFile + "\n"
                + "Source: " + im.sourceUri + "\n"
                + "Log: /home/someone/QuPath/log.txt\n";
        String out = RecordRedactor.redact(text, rec, "/home/someone");
        assertFalse(out.contains("S26-001234"), out);
        assertFalse(out.contains("someone"), out);
        assertFalse(out.contains("t4b"), out);
        assertTrue(out.contains("[WARNING] image 1: 1.04 %"), out);
        assertTrue(out.contains("image 1: complete -> <output file 1>"), out);
        assertTrue(out.contains("Source: <image file 1>"), out);
        assertTrue(out.contains("Project: <project> (<project folder>)"), out);
        assertTrue(out.contains("Log: <home>/QuPath/log.txt"), out);
    }

    @Test
    void aReferenceBuildRecordLosesItsImageName() {
        RunRecord rec = RunRecord.start(
                "20261203-170000-aaaaaa", RunRecord.KIND_REFERENCES_FROM_ANNOTATIONS, RunRecord.TRIGGER_DIALOG);
        rec.build = new RunRecord.Build();
        rec.build.imageName = "S26-009999_B2.tif";
        rec.build.imageUri = "file:/home/someone/slides/S26-009999_B2.tif";
        String text = "Image: S26-009999_B2.tif (file:/home/someone/slides/S26-009999_B2.tif)\n";
        String out = RecordRedactor.redact(text, rec, "/home/someone");
        assertFalse(out.contains("S26-009999"), out);
        assertTrue(out.contains("Image: the image (<image file>)"), out);
    }
}
