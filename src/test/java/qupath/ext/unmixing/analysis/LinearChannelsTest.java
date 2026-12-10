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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BandedSampleModel;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferUShort;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import qupath.lib.color.ColorModelFactory;
import qupath.lib.images.servers.AbstractTileableImageServer;
import qupath.lib.images.servers.ImageChannel;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.servers.ImageServerBuilder;
import qupath.lib.images.servers.ImageServerMetadata;
import qupath.lib.images.servers.PixelType;
import qupath.lib.images.servers.TileRequest;
import qupath.lib.images.writers.ome.OMEPyramidWriter;
import qupath.lib.io.GsonTools;
import qupath.lib.regions.RegionRequest;

class LinearChannelsTest {

    /** Three references over five channels; expected values from numpy.linalg.pinv (L1 rows). */
    static final double[][] BASIS = {
        {10, 40, 30, 15, 5},
        {2, 8, 30, 40, 20},
        {30, 10, 5, 2, 1}
    };

    static final double[][] NUMPY_W = {
        {-0.888435631515606, 2.466166747806614, 0.8254356009637523, -0.7692997877875213, -0.5971769618416695},
        {0.17371392203517902, -1.253966327174305, 0.5268658491489906, 1.829191313487426, 1.035533737967866},
        {1.732901174818295, -0.3231894543895345, -0.2031789614078573, 0.07803294754106141, 0.10468821130364764}
    };

    static final List<String> NAMES = List.of("A", "B", "C");
    static final List<String> CHANNELS = List.of("c0", "c1", "c2", "c3", "c4");

    @TempDir
    Path tmp;

    @Test
    void theWeightsAreThePseudoInverseOfTheNormalizedReferences() {
        LinearChannels.Weights w = LinearChannels.compute(NAMES, CHANNELS, BASIS, "L1", null);
        for (int k = 0; k < 3; k++) {
            for (int c = 0; c < 5; c++) {
                assertEquals(NUMPY_W[k][c], w.weights()[k][c], 1e-12, "weight " + k + "," + c);
            }
        }
        assertEquals(2.930321548678431, w.conditionNumber(), 1e-9);
        assertFalse(w.hasConstant());
        double[] a = w.apply(new double[] {100, 200, 300, 250, 90});
        assertEquals(405.9495931862573, a[0], 1e-9);
        assertEquals(475.1337463023185, a[1], 1e-9);
        assertEquals(76.62871408415906, a[2], 1e-9);
    }

    @Test
    void anOffsetBecomesAConstantThroughTheWeights() {
        double[] offsets = {5, 5, 6, 6, 7};
        LinearChannels.Weights w = LinearChannels.compute(NAMES, CHANNELS, BASIS, "L1", offsets);
        assertTrue(w.hasConstant());
        assertEquals(4.04523172762074, w.constant()[0], 1e-10);
        assertEquals(15.983817115897933, w.constant()[1], 1e-10);
        assertEquals(7.030499998068561, w.constant()[2], 1e-10);
        double[] a = w.apply(new double[] {100, 200, 300, 250, 90});
        assertEquals(401.9043614586366, a[0], 1e-9);
        assertEquals(459.1499291864206, a[1], 1e-9);
        assertEquals(69.5982140860905, a[2], 1e-9);
    }

    @Test
    void exposureScalingOfTheReferencesFoldsIntoTheWeights() {
        double[] scale = {1, 2, 1, 0.5, 1};
        double[][] scaled = new double[3][5];
        for (int k = 0; k < 3; k++) {
            for (int c = 0; c < 5; c++) {
                scaled[k][c] = BASIS[k][c] * scale[c];
            }
        }
        double[] a = LinearChannels.compute(NAMES, CHANNELS, scaled, "L1", null)
                .apply(new double[] {100, 200, 300, 250, 90});
        assertEquals(25.080697264581534, a[0], 1e-9);
        assertEquals(775.0863413882983, a[1], 1e-9);
        assertEquals(147.29570163992398, a[2], 1e-9);
    }

    @Test
    void theWeightsInvertTheReferencesForEveryNormalization() {
        for (String norm : List.of("none", "L1", "L2")) {
            LinearChannels.Weights w = LinearChannels.compute(NAMES, CHANNELS, BASIS, norm, null);
            double[][] s = LinearChannels.normalize(BASIS, norm);
            for (int i = 0; i < 3; i++) {
                for (int j = 0; j < 3; j++) {
                    double sum = 0;
                    for (int c = 0; c < 5; c++) {
                        sum += w.weights()[i][c] * s[j][c];
                    }
                    assertEquals(i == j ? 1 : 0, sum, 1e-12, norm + " W S^T at " + i + "," + j);
                }
            }
        }
    }

    @Test
    void moreComponentsThanChannelsIsRefusedWithTheReasonAndTheFileRoute() {
        assertNull(LinearChannels.refusal(5, 5));
        String why = LinearChannels.refusal(8, 5);
        assertNotNull(why);
        assertTrue(why.contains("8 components") && why.contains("5 channels"), why);
        assertTrue(why.contains("Run"), why);
        assertTrue(why.contains("file"), why);
        double[][] eight = new double[8][5];
        for (int k = 0; k < 8; k++) {
            eight[k][k % 5] = 1;
            eight[k][(k + 1) % 5] = 0.5;
        }
        List<String> names = List.of("1", "2", "3", "4", "5", "6", "7", "8");
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class, () -> LinearChannels.compute(names, CHANNELS, eight, "L1", null));
        assertEquals(why, e.getMessage());
    }

    @Test
    void linearlyDependentReferencesAreRefused() {
        double[][] dependent = {BASIS[0], BASIS[1], {12, 48, 60, 55, 25}}; // row 0 + row 1
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class, () -> LinearChannels.compute(NAMES, CHANNELS, dependent, "none", null));
        assertTrue(e.getMessage().contains("linearly dependent"), e.getMessage());
    }

    @Test
    void theCheckCountsNegativeValuesAndCorrelatesWithTheSolver() {
        LinearChannels.Weights w = LinearChannels.compute(
                List.of("A", "B"), List.of("x", "y"), new double[][] {{1, 0}, {0, 1}}, "none", null);
        double[][] px = {{1, -1}, {2, 2}, {3, -3}, {4, 4}};
        double[][] exact = {{1, 0}, {2, 2}, {3, 0}, {4, 4}};
        LinearChannels.Check check = LinearChannels.compare(w, px, exact, "test", "nnls");
        assertEquals(0, check.negativeFraction()[0]);
        assertEquals(0.5, check.negativeFraction()[1]);
        assertEquals(0.5, check.anyNegativeFraction());
        assertEquals(1.0, check.pearson().get(0), 1e-12);
        assertTrue(check.pearson().get(1) < 1);
        assertTrue(check.text().contains("B 50.0 %"), check.text());
        assertTrue(check.text().matches("(?s).*Pearson r .*A 1\\.0000, B 0\\.\\d{4}\\..*"), check.text());
    }

    @Test
    @SuppressWarnings("unchecked")
    void theVirtualImageHoldsOnlyQuPathClassesAndComputesTheWeightedSum() throws Exception {
        Path file = tmp.resolve("five.ome.tif");
        try (Uint16Server base = new Uint16Server(300, 200, 5)) {
            new OMEPyramidWriter.Builder(base)
                    .tileSize(256)
                    .channelsInterleaved()
                    .losslessCompression()
                    .build()
                    .writeSeries(file.toString());
        }
        double[] offsets = {5, 5, 6, 6, 7};
        LinearChannels.Weights w = LinearChannels.compute(NAMES, CHANNELS, BASIS, "L1", offsets);
        try (ImageServer<BufferedImage> source = UnmixedEntry.openWritten(file)) {
            ImageServer<BufferedImage> server = LinearChannels.buildServer(source, w, "five [linear]");
            assertEquals(PixelType.FLOAT32, server.getPixelType());
            assertEquals(
                    List.of("A (linear)", "B (linear)", "C (linear)"),
                    server.getMetadata().getChannels().stream()
                            .map(ImageChannel::getName)
                            .toList());
            // QuPath registers the ColorTransform JSON adapter when its scripting class QP loads, which
            // the application does at startup; a bare test has to load it.
            Class.forName("qupath.lib.scripting.QP");
            String json = GsonTools.getInstance().toJson(server.getBuilder(), ImageServerBuilder.ServerBuilder.class);
            assertFalse(json.contains("qupath.ext.unmixing"), json);
            assertTrue(json.contains("channelIndicesToCoefficients"), json);
            assertTrue(json.contains("\"offsetAndScale\""), json);
            // The constant is subtracted from the float linear channels, never from the source: QuPath's
            // offset normalizer writes into the tile it reads, and on a cached source tile that changes the
            // source image for the rest of the session (and clips and rounds it to the source's type).
            com.google.gson.JsonObject top =
                    com.google.gson.JsonParser.parseString(json).getAsJsonObject();
            assertEquals("normalized", top.get("builderType").getAsString(), json);
            assertEquals(
                    "color", top.getAsJsonObject("builder").get("builderType").getAsString(), json);

            // Rebuilt from the JSON, as a project does when it reopens the entry.
            ImageServerBuilder.ServerBuilder<BufferedImage> rebuilt =
                    GsonTools.getInstance().fromJson(json, ImageServerBuilder.ServerBuilder.class);
            try (ImageServer<BufferedImage> again = rebuilt.build()) {
                assertEquals("A (linear)", again.getChannel(0).getName());
                BufferedImage src =
                        source.readRegion(RegionRequest.createInstance(source.getPath(), 1, 0, 0, 300, 200));
                BufferedImage out = again.readRegion(RegionRequest.createInstance(again.getPath(), 1, 0, 0, 300, 200));
                boolean sawNegative = false;
                for (int[] xy : new int[][] {{0, 0}, {17, 3}, {299, 199}, {150, 100}, {42, 177}}) {
                    double[] px = new double[5];
                    for (int c = 0; c < 5; c++) {
                        px[c] = src.getRaster().getSampleDouble(xy[0], xy[1], c);
                    }
                    double[] want = w.apply(px);
                    for (int k = 0; k < 3; k++) {
                        double got = out.getRaster().getSampleDouble(xy[0], xy[1], k);
                        assertEquals(
                                want[k], got, 1e-3 * Math.max(1, Math.abs(want[k])), "pixel " + xy[0] + "," + xy[1]);
                        sawNegative |= got < 0;
                    }
                }
                assertTrue(sawNegative, "the test pixels should include a negative value, which must survive");
            }
        }
    }

    /** A uint16 test image whose channels vary independently, so some linear values are negative. */
    static final class Uint16Server extends AbstractTileableImageServer {
        private final ImageServerMetadata metadata;

        Uint16Server(int w, int h, int c) {
            List<ImageChannel> channels = new ArrayList<>();
            for (int i = 0; i < c; i++) {
                channels.add(ImageChannel.getInstance("c" + i, ImageChannel.getDefaultChannelColor(i)));
            }
            metadata = new ImageServerMetadata.Builder(Uint16Server.class, "u16", w, h)
                    .pixelType(PixelType.UINT16)
                    .channels(channels)
                    .rgb(false)
                    .preferredTileSize(256, 256)
                    .levelsFromDownsamples(1.0)
                    .build();
        }

        static int value(int x, int y, int c) {
            return (x * (c + 3) + y * (7 - c) + 31 * c * c) % 1000;
        }

        @Override
        protected BufferedImage readTile(TileRequest t) {
            int w = t.getTileWidth();
            int h = t.getTileHeight();
            int c = nChannels();
            short[][] banks = new short[c][w * h];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    for (int ch = 0; ch < c; ch++) {
                        banks[ch][y * w + x] = (short) value(t.getImageX() + x, t.getImageY() + y, ch);
                    }
                }
            }
            WritableRaster raster = Raster.createWritableRaster(
                    new BandedSampleModel(DataBuffer.TYPE_USHORT, w, h, c), new DataBufferUShort(banks, w * h), null);
            return new BufferedImage(
                    ColorModelFactory.createColorModel(PixelType.UINT16, metadata.getChannels()), raster, false, null);
        }

        @Override
        protected ImageServerBuilder.ServerBuilder<BufferedImage> createServerBuilder() {
            return null;
        }

        @Override
        protected String createID() {
            return "u16-" + System.identityHashCode(this);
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
