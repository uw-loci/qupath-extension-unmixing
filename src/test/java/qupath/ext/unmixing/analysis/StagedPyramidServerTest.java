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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BandedSampleModel;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferFloat;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import qupath.ext.unmixing.run.OutputPyramid;
import qupath.lib.color.ColorModelFactory;
import qupath.lib.images.servers.AbstractTileableImageServer;
import qupath.lib.images.servers.ImageChannel;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.servers.ImageServerBuilder.ServerBuilder;
import qupath.lib.images.servers.ImageServerMetadata;
import qupath.lib.images.servers.ImageServers;
import qupath.lib.images.servers.PixelType;
import qupath.lib.images.servers.TileRequest;
import qupath.lib.images.writers.ome.OMEPyramidWriter;
import qupath.lib.regions.RegionRequest;

/** The staged pyramid must give every level bit-identical to QuPath's own pyramid generator. */
class StagedPyramidServerTest {

    @TempDir
    Path tmp;

    @ParameterizedTest
    @CsvSource({"1300,900,3", "2049,1537,2", "600,3000,4", "5000,700,1"})
    void everyLevelMatchesQuPathsPyramid(int w, int h, int bands) throws Exception {
        FloatServer base = new FloatServer(w, h, bands);
        double[] ds = OutputPyramid.downsamples(w, h, 512);
        assertTrue(ds.length > 1, "test image needs more than one level");
        ImageServer<BufferedImage> ref = ImageServers.pyramidalizeTiled(base, 512, 512, ds);
        Path staging = tmp.resolve("staging");
        try (StagedPyramidServer staged = new StagedPyramidServer(base, 512, ds, staging, null)) {
            for (int level = 0; level < ds.length; level++) {
                for (TileRequest tr : staged.getTileRequestManager().getTileRequestsForLevel(level)) {
                    BufferedImage a = staged.readRegion(tr.getRegionRequest());
                    BufferedImage b = ref.readRegion(tr.getRegionRequest().updatePath(ref.getPath()));
                    assertSameSamples(b, a, "level " + level + " tile " + tr);
                }
            }
            assertEquals(0, staged.fallbacks(), staged.describe());
            assertEquals(0, staged.failures());
            try (var files = Files.list(staging)) {
                assertEquals(0, files.count(), "a fully read level was not deleted");
            }
        }
        assertFalse(Files.exists(staging), "staging folder left behind");
    }

    /** The real writer, several threads, against the two-pass write main used before. */
    @Test
    void theWrittenFileMatchesTheFileQuPathsPyramidWrites() throws Exception {
        int w = 2100;
        int h = 1800;
        FloatServer base = new FloatServer(w, h, 3);
        Path expected = tmp.resolve("expected.ome.tif");
        new OMEPyramidWriter.Builder(base)
                .dyadicDownsampling()
                .tileSize(512)
                .channelsInterleaved()
                .parallelize(4)
                .losslessCompression()
                .build()
                .writeSeries(expected.toString());

        double[] ds = OutputPyramid.downsamples(w, h, 512);
        assertEquals(3, ds.length);
        Path actual = tmp.resolve("actual.ome.tif");
        Path staging = tmp.resolve("staging");
        try (StagedPyramidServer staged = new StagedPyramidServer(base, 512, ds, staging, null)) {
            new OMEPyramidWriter.Builder(staged)
                    .downsamples(ds)
                    .tileSize(512)
                    .channelsInterleaved()
                    .parallelize(6)
                    .losslessCompression()
                    .build()
                    .writeSeries(actual.toString());
            assertEquals(0, staged.fallbacks(), "the writer did not take the staged order: " + staged.describe());
            assertEquals(0, staged.failures());
            assertEquals(ds.length - 1, staged.levelReached());
        }
        assertFalse(Files.exists(staging), "staging folder left behind");

        try (ImageServer<BufferedImage> a = UnmixedEntry.openWritten(expected);
                ImageServer<BufferedImage> b = UnmixedEntry.openWritten(actual)) {
            assertEquals(a.nResolutions(), b.nResolutions(), "pyramid levels");
            for (int level = 0; level < a.nResolutions(); level++) {
                double d = a.getDownsampleForResolution(level);
                assertEquals(d, b.getDownsampleForResolution(level), 1e-9);
                for (int y = 0; y < h; y += 1024) {
                    for (int x = 0; x < w; x += 1024) {
                        int rw = Math.min(1024, w - x);
                        int rh = Math.min(1024, h - y);
                        RegionRequest ra = RegionRequest.createInstance(a.getPath(), d, x, y, rw, rh);
                        RegionRequest rb = RegionRequest.createInstance(b.getPath(), d, x, y, rw, rh);
                        assertSameSamples(a.readRegion(ra), b.readRegion(rb), "level " + level + " at " + x + "," + y);
                    }
                }
            }
        }
    }

    @Test
    void theJobReportsThePyramidStepOnceTheWriterIsPastLevelZero() throws Exception {
        FloatServer base = new FloatServer(1300, 900, 2);
        double[] ds = OutputPyramid.downsamples(1300, 900, 512);
        try (StagedPyramidServer staged = new StagedPyramidServer(base, 512, ds, tmp.resolve("s"), null)) {
            var trm = staged.getTileRequestManager();
            staged.readRegion(trm.getTileRequestsForLevel(0).iterator().next().getRegionRequest());
            assertEquals(UnmixImageJob.Step.UNMIXING, UnmixImageJob.reportedStep(UnmixImageJob.Step.UNMIXING, staged));
            for (TileRequest tr : trm.getTileRequestsForLevel(0)) {
                staged.readRegion(tr.getRegionRequest());
            }
            staged.readRegion(trm.getTileRequestsForLevel(1).iterator().next().getRegionRequest());
            assertEquals(UnmixImageJob.Step.PYRAMID, UnmixImageJob.reportedStep(UnmixImageJob.Step.UNMIXING, staged));
            assertEquals(UnmixImageJob.Step.ADDING, UnmixImageJob.reportedStep(UnmixImageJob.Step.ADDING, staged));
            assertEquals(UnmixImageJob.Step.UNMIXING, UnmixImageJob.reportedStep(UnmixImageJob.Step.UNMIXING, null));
        }
    }

    @Test
    void aTileThatWasNotStagedComesFromQuPathsPyramid() throws Exception {
        FloatServer base = new FloatServer(1300, 900, 2);
        double[] ds = OutputPyramid.downsamples(1300, 900, 512);
        ImageServer<BufferedImage> ref = ImageServers.pyramidalizeTiled(base, 512, 512, ds);
        try (StagedPyramidServer staged = new StagedPyramidServer(base, 512, ds, tmp.resolve("s"), null)) {
            TileRequest tr = staged.getTileRequestManager()
                    .getTileRequestsForLevel(1)
                    .iterator()
                    .next();
            BufferedImage a = staged.readRegion(tr.getRegionRequest());
            assertSameSamples(ref.readRegion(tr.getRegionRequest().updatePath(ref.getPath())), a, "fallback tile");
            assertEquals(1, staged.fallbacks());
        }
    }

    @Test
    void aFailedReadIsCountedForTheCallerAndRethrown() throws Exception {
        FloatServer base = new FloatServer(1300, 900, 2);
        base.failAt = 2;
        double[] ds = OutputPyramid.downsamples(1300, 900, 512);
        try (StagedPyramidServer staged = new StagedPyramidServer(base, 512, ds, tmp.resolve("s"), null)) {
            List<TileRequest> tiles =
                    new ArrayList<>(staged.getTileRequestManager().getTileRequestsForLevel(0));
            staged.readRegion(tiles.get(0).getRegionRequest());
            IOException e = assertThrows(
                    IOException.class, () -> staged.readRegion(tiles.get(1).getRegionRequest()));
            assertEquals("disk gone", e.getMessage());
            assertEquals(1, staged.failures());
            assertEquals("disk gone", staged.firstFailure());
        }
    }

    @Test
    void onceCanceledEveryTileIsLeftToTheWriterAsZerosWithoutReadingTheSource() throws Exception {
        FloatServer base = new FloatServer(1300, 900, 2);
        AtomicBoolean canceled = new AtomicBoolean();
        // The second tile is in flight when the cancel comes; its Python process is restarted.
        base.failAt = 2;
        base.onFail = () -> canceled.set(true);
        double[] ds = OutputPyramid.downsamples(1300, 900, 512);
        try (StagedPyramidServer staged = new StagedPyramidServer(base, 512, ds, tmp.resolve("s"), canceled::get)) {
            List<TileRequest> tiles =
                    new ArrayList<>(staged.getTileRequestManager().getTileRequestsForLevel(0));
            staged.readRegion(tiles.get(0).getRegionRequest());
            for (int level = 0; level < ds.length; level++) {
                for (TileRequest tr : staged.getTileRequestManager().getTileRequestsForLevel(level)) {
                    if (tr.equals(tiles.get(0))) {
                        continue; // written before the cancel
                    }
                    // null: OMEPyramidWriter writes zeros without converting a tile (half the time)
                    assertNull(staged.readRegion(tr.getRegionRequest()), "level " + level + " " + tr);
                }
            }
            assertEquals(2, base.reads.get(), "the source was read after the cancel");
            assertEquals(0, staged.failures(), "a canceled read counted as a failure");
        }
    }

    private static void assertSameSamples(BufferedImage expected, BufferedImage actual, String where) {
        assertEquals(expected.getWidth(), actual.getWidth(), "width, " + where);
        assertEquals(expected.getHeight(), actual.getHeight(), "height, " + where);
        int bands = expected.getRaster().getNumBands();
        assertEquals(bands, actual.getRaster().getNumBands(), "bands, " + where);
        for (int c = 0; c < bands; c++) {
            float[] fa =
                    expected.getRaster().getSamples(0, 0, expected.getWidth(), expected.getHeight(), c, (float[]) null);
            float[] fb = actual.getRaster().getSamples(0, 0, actual.getWidth(), actual.getHeight(), c, (float[]) null);
            assertArrayEquals(fa, fb, where + " band " + c);
        }
    }

    /** Float32 image with irregular values, single level, 512 px tiles. */
    static final class FloatServer extends AbstractTileableImageServer {
        private final ImageServerMetadata metadata;
        final AtomicInteger reads = new AtomicInteger();
        /** Tile read number (from 1) that throws, or 0. */
        volatile int failAt;
        /** Runs just before that read throws. */
        volatile Runnable onFail = () -> {};

        FloatServer(int w, int h, int bands) {
            List<ImageChannel> channels = new ArrayList<>();
            for (int c = 0; c < bands; c++) {
                channels.add(ImageChannel.getInstance("c" + c, ImageChannel.getDefaultChannelColor(c)));
            }
            metadata = new ImageServerMetadata.Builder(FloatServer.class, "float", w, h)
                    .pixelType(PixelType.FLOAT32)
                    .channels(channels)
                    .rgb(false)
                    .preferredTileSize(512, 512)
                    .levelsFromDownsamples(1.0)
                    .build();
        }

        @Override
        protected BufferedImage readTile(TileRequest t) throws IOException {
            if (reads.incrementAndGet() == failAt) {
                onFail.run();
                throw new IOException("disk gone");
            }
            int w = t.getTileWidth();
            int h = t.getTileHeight();
            int bands = nChannels();
            float[][] data = new float[bands][w * h];
            for (int c = 0; c < bands; c++) {
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        int gx = t.getImageX() + x;
                        int gy = t.getImageY() + y;
                        long s = (gx * 73856093L) ^ (gy * 19349663L) ^ (c * 83492791L);
                        data[c][y * w + x] = (float) ((s & 0xFFFF) / 7.3 + Math.sin(gx * 0.01) * 100 + gy * 0.05);
                    }
                }
            }
            WritableRaster raster = Raster.createWritableRaster(
                    new BandedSampleModel(DataBuffer.TYPE_FLOAT, w, h, bands), new DataBufferFloat(data, w * h), null);
            return new BufferedImage(
                    ColorModelFactory.createColorModel(PixelType.FLOAT32, metadata.getChannels()), raster, false, null);
        }

        @Override
        protected ServerBuilder<BufferedImage> createServerBuilder() {
            return null;
        }

        @Override
        protected String createID() {
            return "float-" + System.identityHashCode(this);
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
