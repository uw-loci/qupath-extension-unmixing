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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.image.BandedSampleModel;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferUShort;
import java.awt.image.Raster;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import qupath.ext.unmixing.run.RunLog;
import qupath.ext.unmixing.run.UnmixingPaths;
import qupath.ext.unmixing.scripting.UnmixingScripts;
import qupath.ext.unmixing.spectra.ReferenceSet;
import qupath.lib.color.ColorModelFactory;
import qupath.lib.images.ImageData;
import qupath.lib.images.servers.AbstractTileableImageServer;
import qupath.lib.images.servers.ImageChannel;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.servers.ImageServerBuilder.ServerBuilder;
import qupath.lib.images.servers.ImageServerMetadata;
import qupath.lib.images.servers.ImageServers;
import qupath.lib.images.servers.PixelType;
import qupath.lib.images.servers.TileRequest;
import qupath.lib.images.writers.ome.OMEPyramidWriter;
import qupath.lib.objects.PathObject;
import qupath.lib.objects.PathObjects;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;
import qupath.lib.projects.Projects;
import qupath.lib.regions.ImagePlane;
import qupath.lib.roi.ROIs;

/**
 * The saturation report of a run: exact per-channel counts over every processed pixel, with the
 * area in um^2 and the percent of the processed area, in the run summary, run.json and run.txt.
 *
 * <p>The source is 600 x 530 uint16, 32 channels, 0.5 um pixels. Channel Ch1 is at 65535 for
 * x &lt; 50 (26,500 pixels), channel Ch3 in the 10 x 10 square at (300, 300) (100 pixels).
 */
class SaturationRunTest {

    static final int W = 600;
    static final int H = 530;

    @TempDir
    Path tmp;

    Project<BufferedImage> project;
    ProjectImageEntry<BufferedImage> entry;
    ImageData<BufferedImage> imageData;
    String refsName;
    ReferenceSet refs;

    private void setUp(Double pixelSize) throws Exception {
        Path refsDir = tmp.resolve("project/unmixing/references");
        Files.createDirectories(refsDir);
        Path refsFile = refsDir.resolve("egfp_mcherry.json");
        try (InputStream in =
                getClass().getResourceAsStream("/qupath/ext/unmixing/spectra/egfp_mcherry_980_32ch.json")) {
            Files.copy(in, refsFile);
        }
        refs = ReferenceSet.read(refsFile);
        refsName = refsFile.getFileName().toString();
        Path source = tmp.resolve("images/saturated_32ch.ome.tif");
        Files.createDirectories(source.getParent());
        try (var server = new SaturatedServer(refs.values(), pixelSize)) {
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
        entry.setImageName("saturated_32ch.ome.tif");
        imageData = new ImageData<>(server);
        entry.saveImageData(imageData);
        project.syncChanges();
    }

    @AfterEach
    void closeSource() throws Exception {
        if (imageData != null) {
            imageData.getServer().close();
        }
    }

    private static Map<String, Object> opts(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("workers", 2);
        m.put("failOnWarnings", false);
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private BatchOutcome run(Map<String, Object> options, List<PathObject> region) throws Exception {
        return UnmixingScripts.createJob(
                        project,
                        entry,
                        imageData,
                        refsName,
                        options,
                        region,
                        new UnmixImageJobTest.FakeEngine(refs.values()))
                .run();
    }

    private JsonObject saturationOf(String runId) throws Exception {
        UnmixingPaths paths = UnmixingPaths.forProject(project);
        JsonObject rec =
                JsonParser.parseString(Files.readString(paths.runJson(runId))).getAsJsonObject();
        JsonObject image = rec.getAsJsonArray("images").get(0).getAsJsonObject();
        assertTrue(image.has("saturation") && image.get("saturation").isJsonObject(), "no saturation in " + image);
        return image.getAsJsonObject("saturation");
    }

    private static JsonObject channel(JsonObject sat, int c) {
        return sat.getAsJsonArray("channels").get(c).getAsJsonObject();
    }

    private PathObject square(int x, int y, int side) {
        PathObject a = PathObjects.createAnnotationObject(
                ROIs.createRectangleROI(x, y, side, side, ImagePlane.getDefaultPlane()));
        imageData.getHierarchy().addObject(a);
        return a;
    }

    @Test
    void aWholeImageRunCountsEverySaturatedPixelPerChannel() throws Exception {
        setUp(0.5);

        BatchOutcome outcome = run(opts(), List.of());

        assertEquals("complete", outcome.status(), outcome.message());
        String expected = "WARNING: saturated_32ch.ome.tif has saturated pixels (value 65535, the largest UINT16"
                + " value) in 2 of 32 channels, as percent of the 318,000 pixels (79,500.0 um^2) processed:\n"
                + "  Ch1 26,500 pixels = 6,625.0 um^2 = 8.3 %\n"
                + "  Ch3 100 pixels = 25.0 um^2 = 0.031 %\n"
                + "  In at least one channel: 26,600 pixels = 8.4 %\n"
                + "  Saturated pixels hold less than the real light, so the unmixed values in them are wrong for"
                + " every component with light in those channels.";
        assertTrue(outcome.message().contains(expected), outcome.message());
        assertTrue(outcome.message().contains("wrong for every component with light in those channels"));
        JsonObject sat = saturationOf(outcome.runId());
        assertEquals(318000, sat.get("processed_pixels").getAsLong());
        assertEquals(26600, sat.get("any_channel_pixels").getAsLong());
        assertEquals(0.25, sat.get("pixel_area_um2").getAsDouble(), 1e-12);
        assertEquals(32, sat.getAsJsonArray("channels").size());
        assertEquals(0, channel(sat, 0).get("pixels").getAsLong());
        assertEquals(26500, channel(sat, 1).get("pixels").getAsLong());
        assertEquals(6625.0, channel(sat, 1).get("area_um2").getAsDouble(), 1e-9);
        assertEquals(100.0 * 26500 / 318000, channel(sat, 1).get("percent").getAsDouble(), 1e-9);
        assertEquals(100, channel(sat, 3).get("pixels").getAsLong());
        UnmixingPaths paths = UnmixingPaths.forProject(project);
        // run.txt indents the warning under its image.
        assertTrue(
                Files.readString(paths.runText(outcome.runId())).contains(expected.replace("\n", "\n    ")), "run.txt");
        // run.log keeps one line per event: line breaks become " | ".
        assertTrue(Files.readString(paths.runLog(outcome.runId())).contains(expected.replace("\n", " | ")), "run.log");
        assertTrue(outcome.images().get(0).warnings().stream().anyMatch(w -> w.contains(expected)));
    }

    @Test
    void aRegionRunCountsOnlyThePixelsInsideTheRegion() throws Exception {
        setUp(0.5);
        // x 0..99, y 0..99: Ch1 saturated in x < 50 -> 5,000 of 10,000.
        PathObject a = square(0, 0, 100);

        BatchOutcome outcome = run(opts("region", "annotations"), List.of(a));

        assertEquals("complete", outcome.status(), outcome.message());
        JsonObject sat = saturationOf(outcome.runId());
        assertEquals(10000, sat.get("processed_pixels").getAsLong());
        assertEquals(5000, channel(sat, 1).get("pixels").getAsLong());
        assertEquals(0, channel(sat, 3).get("pixels").getAsLong());
        assertTrue(outcome.message().contains("Ch1 5,000 pixels = 1,250.0 um^2 = 50.0 %"), outcome.message());
    }

    @Test
    void theMeasurementsOutputCountsItsAnnotations() throws Exception {
        setUp(0.5);
        PathObject a = square(0, 0, 100);
        PathObject b = square(295, 295, 20); // holds the whole Ch3 square

        BatchOutcome outcome = run(opts("output", "measurements", "region", "annotations"), List.of(a, b));

        assertEquals("complete", outcome.status(), outcome.message());
        JsonObject sat = saturationOf(outcome.runId());
        assertEquals(10400, sat.get("processed_pixels").getAsLong());
        assertEquals(5000, channel(sat, 1).get("pixels").getAsLong());
        assertEquals(100, channel(sat, 3).get("pixels").getAsLong());
        assertTrue(outcome.message().contains("WARNING: saturated_32ch.ome.tif has saturated pixels"));
    }

    @Test
    void theMeasurementsCountUsesTheSolversPixelsOfAnEllipse() throws Exception {
        setUp(0.5);
        PathObject e = PathObjects.createAnnotationObject(
                ROIs.createEllipseROI(10.3, 20.7, 81.4, 63.9, ImagePlane.getDefaultPlane()));
        imageData.getHierarchy().addObject(e);
        // The solver's mask: pixel centers inside the ROI (ApposeArrays.roiMaskUint8HW).
        long inside = 0;
        long saturated = 0;
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                if (e.getROI().contains(x + 0.5, y + 0.5)) {
                    inside++;
                    if (x < 50) {
                        saturated++;
                    }
                }
            }
        }

        BatchOutcome outcome = run(opts("output", "measurements", "region", "annotations"), List.of(e));

        JsonObject sat = saturationOf(outcome.runId());
        assertEquals(inside, sat.get("processed_pixels").getAsLong());
        assertEquals(saturated, channel(sat, 1).get("pixels").getAsLong());
    }

    @Test
    void anOffsetDoesNotChangeWhatCountsAsSaturated() throws Exception {
        setUp(0.5);
        List<Double> offset = new ArrayList<>();
        for (int c = 0; c < 32; c++) {
            offset.add(100.0);
        }

        BatchOutcome outcome = run(opts("offset", offset), List.of());

        assertEquals("complete", outcome.status(), outcome.message());
        JsonObject sat = saturationOf(outcome.runId());
        assertEquals(26500, channel(sat, 1).get("pixels").getAsLong());
        assertEquals(100, channel(sat, 3).get("pixels").getAsLong());
    }

    @Test
    void withoutAPixelSizeTheAreaIsNotGuessed() throws Exception {
        setUp(null);

        BatchOutcome outcome = run(opts(), List.of());

        assertTrue(outcome.message().contains("Ch1 26,500 pixels = 8.3 %"), outcome.message());
        assertFalse(outcome.message().contains("um^2 ="), outcome.message());
        assertTrue(
                outcome.message().contains("processed (no areas in um^2: the image has no pixel size):"),
                outcome.message());
        JsonObject sat = saturationOf(outcome.runId());
        assertTrue(sat.get("pixel_area_um2").isJsonNull());
        assertTrue(channel(sat, 1).get("area_um2").isJsonNull());
    }

    @Test
    void aPreviewRecordsTheSaturationOfItsBox() throws Exception {
        setUp(0.5);

        UnmixPreview.Result r = UnmixingScripts.preview(
                project,
                imageData,
                refsName,
                opts(),
                qupath.lib.regions.ImageRegion.createInstance(0, 0, 200, 100, 0, 0),
                null,
                null,
                null,
                new UnmixImageJobTest.FakeEngine(refs.values()));

        UnmixingPaths paths = UnmixingPaths.forProject(project);
        String runId = RunLog.readIndex(paths).get(0)[0];
        JsonObject rec =
                JsonParser.parseString(Files.readString(paths.runJson(runId))).getAsJsonObject();
        JsonObject sat = rec.getAsJsonObject("build").getAsJsonObject("saturation");
        assertEquals(20000, sat.get("processed_pixels").getAsLong());
        assertEquals(5000, channel(sat, 1).get("pixels").getAsLong());
        assertTrue(r.saturationText().contains("Ch1 5,000 pixels = 1,250.0 um^2 = 25.0 %"), r.saturationText());
    }

    private JsonObject buildSaturationOf(String runId) throws Exception {
        UnmixingPaths paths = UnmixingPaths.forProject(project);
        JsonObject rec =
                JsonParser.parseString(Files.readString(paths.runJson(runId))).getAsJsonObject();
        JsonObject build = rec.getAsJsonObject("build");
        assertTrue(build.has("saturation") && build.get("saturation").isJsonObject(), "no saturation in " + build);
        return build.getAsJsonObject("saturation");
    }

    @Test
    void linearChannelsEstimateSaturationFromTheComparisonSample() throws Exception {
        setUp(0.5);

        LinearEntry.Created made = LinearEntry.create(
                project, imageData, refsName, Map.of(), new UnmixImageJobTest.FakeEngine(refs.values()), null);

        String summary = made.summary();
        assertTrue(summary.contains("an estimate from a sample"), summary);
        assertTrue(summary.contains("saturated pixels (value 65535, the largest UINT16 value)"), summary);
        assertTrue(summary.contains("\n  Ch1 "), summary);
        String meta = made.entry().getMetadata().values().stream()
                .filter(v -> v.contains("an estimate from a sample"))
                .findFirst()
                .orElse(null);
        assertTrue(
                meta != null && meta.contains("Ch1"),
                String.valueOf(made.entry().getMetadata()));
        JsonObject sat = buildSaturationOf(made.runId());
        long sampled = sat.get("processed_pixels").getAsLong();
        // Ch1 is saturated in x < 50 of 600, about 8.3 % of the image.
        double percent = channel(sat, 1).get("percent").getAsDouble();
        assertTrue(sampled > 1000, "sampled " + sampled);
        assertEquals(100.0 * 50 / 600, percent, 3.0);
        assertTrue(sat.get("sample").getAsString().contains("pixels with signal"), sat.toString());
    }

    @Test
    void linearChannelsWithoutTheComparisonStillCountTheSample() throws Exception {
        setUp(0.5);

        LinearEntry.Created made =
                LinearEntry.create(project, imageData, refsName, Map.of("compare", false), null, null);

        assertTrue(made.summary().contains("an estimate from a sample"), made.summary());
        assertTrue(buildSaturationOf(made.runId()).get("processed_pixels").getAsLong() > 1000);
    }

    @Test
    void aSampleWithoutSaturatedPixelsSaysNoneInTheSampleNotNone() throws Exception {
        setUp(0.5);
        // The same image without its saturated areas, as a second project entry.
        Path clean = tmp.resolve("images/clean_32ch.ome.tif");
        try (var server = new SaturatedServer(refs.values(), 0.5, false)) {
            new OMEPyramidWriter.Builder(server)
                    .downsamples(1.0)
                    .tileSize(256)
                    .channelsInterleaved()
                    .uncompressed()
                    .build()
                    .writeSeries(clean.toString());
        }
        ImageServer<BufferedImage> cs = ImageServers.buildServer(clean.toUri());
        ProjectImageEntry<BufferedImage> ce = project.addImage(cs.getBuilder());
        ce.setImageName("clean_32ch.ome.tif");
        ImageData<BufferedImage> cd = new ImageData<>(cs);
        ce.saveImageData(cd);
        project.syncChanges();
        try {
            LinearEntry.Created made = LinearEntry.create(project, cd, refsName, Map.of("compare", false), null, null);

            String summary = made.summary();
            assertTrue(summary.contains("none in the sample"), summary);
            assertFalse(
                    summary.contains(
                            "no saturated pixels (value 65535, the largest UINT16 value) in any" + " channel of the"),
                    summary);
        } finally {
            cs.close();
        }
    }

    /** 32-channel uint16: the two harness abundances, plus the saturated areas in the class comment. */
    static final class SaturatedServer extends AbstractTileableImageServer {
        private final double[][] refs;
        private final ImageServerMetadata metadata;

        private final boolean saturate;

        SaturatedServer(double[][] refs, Double pixelSize) {
            this(refs, pixelSize, true);
        }

        /** @param saturate false for the same image without the saturated areas */
        SaturatedServer(double[][] refs, Double pixelSize, boolean saturate) {
            this.refs = refs;
            this.saturate = saturate;
            List<ImageChannel> channels = new ArrayList<>();
            for (int c = 0; c < refs[0].length; c++) {
                channels.add(ImageChannel.getInstance("Ch" + c, ImageChannel.getDefaultChannelColor(c)));
            }
            var b = new ImageServerMetadata.Builder(SaturatedServer.class, "saturated", W, H)
                    .pixelType(PixelType.UINT16)
                    .channels(channels)
                    .rgb(false)
                    .preferredTileSize(256, 256)
                    .levelsFromDownsamples(1.0);
            if (pixelSize != null) {
                b.pixelSizeMicrons(pixelSize, pixelSize);
            }
            metadata = b.build();
        }

        @Override
        protected BufferedImage readTile(TileRequest t) {
            int w = t.getTileWidth();
            int h = t.getTileHeight();
            int c = refs[0].length;
            short[][] banks = new short[c][w * h];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int ix = t.getImageX() + x;
                    int iy = t.getImageY() + y;
                    for (int ch = 0; ch < c; ch++) {
                        int v = (int) Math.round(500 * refs[0][ch] + 700 * refs[1][ch]);
                        if (!saturate) {
                            // keep v
                        } else if (ch == 1 && ix < 50) {
                            v = 65535;
                        } else if (ch == 3 && ix >= 300 && ix < 310 && iy >= 300 && iy < 310) {
                            v = 65535;
                        }
                        banks[ch][y * w + x] = (short) v;
                    }
                }
            }
            return new BufferedImage(
                    ColorModelFactory.createColorModel(PixelType.UINT16, metadata.getChannels()),
                    Raster.createWritableRaster(
                            new BandedSampleModel(DataBuffer.TYPE_USHORT, w, h, c),
                            new DataBufferUShort(banks, w * h),
                            null),
                    false,
                    null);
        }

        @Override
        protected ServerBuilder<BufferedImage> createServerBuilder() {
            return null;
        }

        @Override
        protected String createID() {
            return "saturated-test-" + saturate + "-" + System.identityHashCode(this);
        }

        @Override
        public Collection<URI> getURIs() {
            return List.of();
        }

        @Override
        public String getServerType() {
            return "test";
        }

        @Override
        public ImageServerMetadata getOriginalMetadata() {
            return metadata;
        }
    }
}
