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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import qupath.ext.unmixing.spectra.ReferenceSet;
import qupath.lib.images.ImageData;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.servers.ImageServers;
import qupath.lib.images.servers.TransformingImageServer;
import qupath.lib.images.writers.ome.OMEPyramidWriter;
import qupath.lib.objects.PathObject;
import qupath.lib.objects.PathObjects;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectIO;
import qupath.lib.projects.ProjectImageEntry;
import qupath.lib.projects.Projects;
import qupath.lib.regions.ImagePlane;
import qupath.lib.regions.RegionRequest;
import qupath.lib.roi.ROIs;

/** The linear-channels entry in a real project, with a Java stand-in for the solver. */
class LinearEntryTest {

    @TempDir
    Path tmp;

    Project<BufferedImage> project;
    ProjectImageEntry<BufferedImage> entry;
    ImageData<BufferedImage> imageData;
    ReferenceSet refs;

    @BeforeEach
    void setUp() throws Exception {
        // QuPath loads its scripting class at startup, which registers the ColorTransform JSON adapter.
        Class.forName("qupath.lib.scripting.QP");
        Path refsDir = tmp.resolve("project/unmixing/references");
        Files.createDirectories(refsDir);
        Path refsFile = refsDir.resolve("egfp_mcherry.json");
        try (InputStream in =
                getClass().getResourceAsStream("/qupath/ext/unmixing/spectra/egfp_mcherry_980_32ch.json")) {
            Files.copy(in, refsFile);
        }
        refs = ReferenceSet.read(refsFile);
        Path source = tmp.resolve("images/bands_32ch.ome.tif");
        Files.createDirectories(source.getParent());
        try (var server = new UnmixImageJobTest.BandsServer(refs.values())) {
            new OMEPyramidWriter.Builder(server)
                    .downsamples(1.0)
                    .tileSize(256)
                    .channelsInterleaved()
                    .uncompressed()
                    .build()
                    .writeSeries(source.toString());
        }
        project = Projects.createProject(tmp.resolve("project").toFile(), BufferedImage.class);
        ImageServer<BufferedImage> server = ImageServers.buildServer(source.toUri());
        entry = project.addImage(server.getBuilder());
        entry.setImageName("bands_32ch.ome.tif");
        imageData = new ImageData<>(server);
        PathObject a = PathObjects.createAnnotationObject(
                ROIs.createRectangleROI(20, 20, 100, 100, ImagePlane.getDefaultPlane()));
        imageData.getHierarchy().addObjects(List.of(a));
        entry.saveImageData(imageData);
        project.syncChanges();
    }

    @AfterEach
    void closeSource() throws Exception {
        imageData.getServer().close();
    }

    @Test
    void anEntryWhoseDataCannotBeSavedIsRemovedFromTheProject() {
        java.io.IOException e = assertThrows(
                java.io.IOException.class,
                () -> LinearEntry.create(
                        UnmixImageJobTest.addedEntriesFailToSave(project),
                        imageData,
                        "egfp_mcherry",
                        Map.of("compare", false),
                        null,
                        null));

        assertTrue(e.getMessage().contains("No space left on device"), e.toString());
        assertEquals(1, project.getImageList().size(), "no entry is left for an image that was not saved");
    }

    @Test
    void theEntrySurvivesAReopenAndItsPixelsAreTheWeightedSums() throws Exception {
        var engine = new UnmixImageJobTest.FakeEngine(refs.values());
        LinearEntry.Created made =
                LinearEntry.create(project, imageData, "egfp_mcherry", Map.of("normalization", "L1"), engine, null);

        Map<String, String> meta = made.entry().getMetadata();
        assertEquals(LinearChannels.VALUE_KIND, meta.get(UnmixedEntry.KEY_KIND));
        assertEquals(
                "bands_32ch.ome.tif [linear, unconstrained: egfp_mcherry]",
                made.entry().getImageName());
        assertTrue(meta.get(LinearChannels.KEY_ABOUT).contains("negative"), meta.get(LinearChannels.KEY_ABOUT));
        assertEquals(made.runId(), meta.get(UnmixedEntry.KEY_RUN));
        assertEquals(refs.sha256(), meta.get(UnmixedEntry.KEY_REFERENCES_SHA));
        assertNotNull(meta.get(LinearChannels.KEY_MADE));
        JsonObject weights =
                JsonParser.parseString(meta.get(LinearChannels.KEY_WEIGHTS)).getAsJsonObject();
        assertEquals(2, weights.getAsJsonArray("weights").size());
        assertEquals(
                32, weights.getAsJsonArray("weights").get(0).getAsJsonArray().size());
        assertTrue(UnmixedEntry.isOutput(made.entry()), "a linear entry must not be offered for unmixing again");
        assertTrue(
                UnmixedEntry.findExisting(project, entry.getID(), "egfp_mcherry")
                        .isEmpty(),
                "a linear entry is not an earlier file output to refresh");

        // The stand-in is unconstrained least squares, so the comparison must agree exactly.
        assertNotNull(made.check(), made.checkError());
        for (Double r : made.check().pearson()) {
            assertEquals(1.0, r, 1e-6);
        }
        assertTrue(meta.get(LinearChannels.KEY_CHECK).contains("Pearson r"), meta.get(LinearChannels.KEY_CHECK));

        // The run record.
        Path runDir = tmp.resolve("project/unmixing/runs/" + made.runId());
        JsonObject run = JsonParser.parseString(Files.readString(runDir.resolve("run.json")))
                .getAsJsonObject();
        assertEquals("linear_channels", run.get("kind").getAsString());
        assertEquals("complete", run.get("status").getAsString());
        assertTrue(run.getAsJsonObject("build").has("linear"));
        assertTrue(Files.exists(runDir.resolve("references.json")));

        // Reopen the project from disk and read pixels back.
        project.syncChanges();
        Project<BufferedImage> again =
                ProjectIO.loadProject(tmp.resolve("project/project.qpproj").toFile(), BufferedImage.class);
        ProjectImageEntry<BufferedImage> reopened = again.getImageList().stream()
                .filter(e -> e.getID().equals(made.entry().getID()))
                .findFirst()
                .orElseThrow();
        ImageData<BufferedImage> data = reopened.readImageData();
        ImageServer<BufferedImage> lin = data.getServer();
        try {
            assertEquals("EGFP (linear)", lin.getChannel(0).getName());
            assertEquals(1, data.getHierarchy().getAnnotationObjects().size(), "annotations copied");
            ImageServer<BufferedImage> src = imageData.getServer();
            BufferedImage s = src.readRegion(RegionRequest.createInstance(src.getPath(), 1, 0, 0, 200, 200));
            BufferedImage o = lin.readRegion(RegionRequest.createInstance(lin.getPath(), 1, 0, 0, 200, 200));
            for (int[] xy : new int[][] {{5, 5}, {150, 40}, {199, 199}}) {
                double[] px = new double[src.nChannels()];
                for (int c = 0; c < px.length; c++) {
                    px[c] = s.getRaster().getSampleDouble(xy[0], xy[1], c);
                }
                double[] want = made.weights().apply(px);
                for (int k = 0; k < 2; k++) {
                    assertEquals(
                            want[k],
                            o.getRaster().getSampleDouble(xy[0], xy[1], k),
                            1e-4 * Math.max(1, Math.abs(want[k])));
                }
            }
        } finally {
            closeWithWrapped(lin);
        }
    }

    /**
     * Closes a server and every server it wraps. A transformed server's close does not close the
     * server it wraps, and an open file cannot be deleted on Windows.
     *
     * @param server the outermost server
     */
    static void closeWithWrapped(ImageServer<?> server) throws Exception {
        ImageServer<?> s = server;
        while (s != null) {
            s.close();
            if (!(s instanceof TransformingImageServer<?>)) {
                break;
            }
            Method m = TransformingImageServer.class.getDeclaredMethod("getWrappedServer");
            m.setAccessible(true);
            s = (ImageServer<?>) m.invoke(s);
        }
    }

    @Test
    void theWeightsUseTheImagesExposuresAndOffset() throws Exception {
        qupath.ext.unmixing.inputs.RefFixtures.measured(
                tmp.resolve("project/unmixing/references/exposed.json"), 10.0, 10.0);
        ReferenceSet exposed = ReferenceSet.read(tmp.resolve("project/unmixing/references/exposed.json"));
        int c = exposed.nChannels();
        double[] ms = new double[c];
        double[] offset = new double[c];
        for (int j = 0; j < c; j++) {
            ms[j] = j < c / 2 ? 10.0 : 20.0;
            offset[j] = 3.0;
        }
        LinearEntry.Created made = LinearEntry.create(
                project,
                imageData,
                "exposed",
                Map.of("normalization", "L1", "exposures", ms, "offset", offset, "compare", false),
                null,
                null);

        double[][] scaled = exposed.values();
        for (double[] row : scaled) {
            for (int j = c / 2; j < c; j++) {
                row[j] *= 2.0;
            }
        }
        LinearChannels.Weights want =
                LinearChannels.compute(made.weights().names(), made.weights().channelNames(), scaled, "L1", offset);
        for (int k = 0; k < want.weights().length; k++) {
            for (int j = 0; j < c; j++) {
                assertEquals(want.weights()[k][j], made.weights().weights()[k][j], 1e-12, "weight " + k + "," + j);
            }
        }
        for (int j = 0; j < c; j++) {
            assertEquals(3.0, made.weights().offsets()[j], 0.0, "offset " + j);
        }
        Path runDir = tmp.resolve("project/unmixing/runs/" + made.runId());
        JsonObject run = JsonParser.parseString(Files.readString(runDir.resolve("run.json")))
                .getAsJsonObject();
        assertTrue(run.getAsJsonObject("build").has("inputs"), "the run record says what was applied");
    }

    @Test
    void moreComponentsThanChannelsIsRefusedBeforeAnythingIsWritten() throws Exception {
        // 33 components (shifted copies of the two curves) over the image's 32 channels.
        JsonObject set = JsonParser.parseString(
                        Files.readString(tmp.resolve("project/unmixing/references/egfp_mcherry.json")))
                .getAsJsonObject();
        com.google.gson.JsonArray rows = new com.google.gson.JsonArray();
        com.google.gson.JsonArray comps = new com.google.gson.JsonArray();
        for (int k = 0; k < 33; k++) {
            com.google.gson.JsonArray row = new com.google.gson.JsonArray();
            for (int c = 0; c < 32; c++) {
                row.add(c == k % 32 ? 1.0 + k : 0.1);
            }
            rows.add(row);
            JsonObject comp = new JsonObject();
            comp.addProperty("name", "S" + k);
            comp.add("provenance", new JsonObject());
            comps.add(comp);
        }
        set.getAsJsonObject("values").add("data", rows);
        set.add("components", comps);
        Files.writeString(tmp.resolve("project/unmixing/references/many.json"), set.toString());

        long before = runCount();
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> LinearEntry.create(project, imageData, "many", Map.of("compare", false), null, null));
        assertTrue(e.getMessage().contains("33 components") && e.getMessage().contains("32 channels"), e.getMessage());
        assertTrue(e.getMessage().contains("Run"), e.getMessage());
        assertEquals(before, runCount(), "a refusal writes no run record");
        assertEquals(1, project.getImageList().size(), "a refusal adds no entry");
        assertTrue(LinearEntry.refusal(2, 31, 32).contains("must match"));
    }

    @Test
    void anUnknownOptionIsAnError() {
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> LinearEntry.create(
                        project, imageData, "egfp_mcherry", Map.of("normalisation", "L1"), null, null));
        assertTrue(e.getMessage().contains("normalisation"), e.getMessage());
        assertFalse(e.getMessage().isBlank());
    }

    private long runCount() throws Exception {
        Path runs = tmp.resolve("project/unmixing/runs");
        if (!Files.isDirectory(runs)) {
            return 0;
        }
        try (Stream<Path> s = Files.list(runs)) {
            return s.filter(Files::isDirectory).count();
        }
    }
}
