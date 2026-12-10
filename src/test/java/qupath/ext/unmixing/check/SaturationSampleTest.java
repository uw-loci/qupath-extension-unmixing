/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BandedSampleModel;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferUShort;
import java.awt.image.Raster;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import qupath.lib.color.ColorModelFactory;
import qupath.lib.images.servers.AbstractTileableImageServer;
import qupath.lib.images.servers.ImageChannel;
import qupath.lib.images.servers.ImageServerBuilder.ServerBuilder;
import qupath.lib.images.servers.ImageServerMetadata;
import qupath.lib.images.servers.PixelType;
import qupath.lib.images.servers.TileRequest;

/**
 * The saturation check reads a sample, not the whole image: at most about 4 million
 * full-resolution pixels as spread level-0 tiles. Never a reduced pyramid level, where averaging
 * hides small saturated spots.
 */
class SaturationSampleTest {

    static final int SIDE = 4096;
    static final int CHANNELS = 32;

    @Test
    void anImageWithoutAPyramidIsSampledNotReadWhole() {
        CountingServer server = new CountingServer(false);
        long t0 = System.nanoTime();

        ImageFacts f = ImageFacts.read("big", "1", server, true);

        double seconds = (System.nanoTime() - t0) / 1e9;
        long full = (long) SIDE * SIDE;
        assertTrue(server.pixelsRead.get() <= 4_200_000, "pixels read: " + server.pixelsRead.get() + " of " + full);
        assertTrue(server.pixelsRead.get() >= 1_000_000, "pixels read: " + server.pixelsRead.get());
        assertTrue(seconds < 15, "took " + seconds + " s");
        assertNotNull(f.saturatedFraction());
        // Column x < 409 (10 %) is saturated in channel 3, so the estimate should be near 0.1.
        assertEquals(0.1, f.saturatedFraction(), 0.03);
        assertEquals(List.of("ch3"), f.saturatedChannels());
        assertTrue(f.saturationSample().contains("tiles"), f.saturationSample());
    }

    @Test
    void aPyramidIsSampledFromFullResolutionTiles() {
        CountingServer server = new CountingServer(true);

        ImageFacts f = ImageFacts.read("big", "1", server, true);

        assertTrue(server.pixelsRead.get() <= 4_200_000, "pixels read: " + server.pixelsRead.get());
        assertEquals(0.1, f.saturatedFraction(), 0.03);
        assertTrue(f.saturationSample().startsWith("level 0"), f.saturationSample());
    }

    @Test
    void smallSaturatedSpotsAveragedAwayInReducedLevelsAreFound() {
        // One saturated pixel in every 8 x 8 block of channel 3 (1.6 %); the pyramid levels average
        // them below the maximum, as a real pyramid does.
        CountingServer server = new CountingServer(true, true);

        ImageFacts f = ImageFacts.read("spots", "1", server, true);

        assertEquals(1.0 / 64, f.saturatedFraction(), 0.002, f.saturationSample());
        assertEquals(List.of("ch3"), f.saturatedChannels());
    }

    @Test
    void theDataCheckGivesAPerChannelEstimateAndSaysItIsOne() {
        CountingServer server = new CountingServer(true, true);
        ImageFacts f = ImageFacts.read("spots", "1", server, true);

        PreflightReport r = Preflight.checkUnreadableReferences(
                List.of(f), "refs", "not needed here", Preflight.Options.defaults());

        String w6 = r.rows("W6").get(0).message();
        // Exactly 1 in 64 sampled pixels of ch3 (1.5625 %), none in the others.
        assertTrue(w6.contains("an estimate from a sample (level 0 (full resolution), "), w6);
        assertTrue(w6.contains("per channel ch3 1.6 %."), w6);
        assertTrue(w6.contains("the run counts every pixel it processes and reports the exact numbers"), w6);
    }

    /** uint16, 32 channels, 4096^2, tiles 512; channel 3 at the maximum for x < 10 % of the width. */
    static final class CountingServer extends AbstractTileableImageServer {
        final AtomicLong pixelsRead = new AtomicLong();
        private final ImageServerMetadata metadata;
        private final boolean spots;

        CountingServer(boolean pyramid) {
            this(pyramid, false);
        }

        CountingServer(boolean pyramid, boolean spots) {
            this.spots = spots;
            List<ImageChannel> channels = new ArrayList<>();
            for (int c = 0; c < CHANNELS; c++) {
                channels.add(ImageChannel.getInstance("ch" + c, ImageChannel.getDefaultChannelColor(c)));
            }
            metadata = new ImageServerMetadata.Builder(CountingServer.class, "counting-" + pyramid, SIDE, SIDE)
                    .pixelType(PixelType.UINT16)
                    .channels(channels)
                    .rgb(false)
                    .preferredTileSize(512, 512)
                    .levelsFromDownsamples(pyramid ? new double[] {1, 2, 4, 8} : new double[] {1})
                    .build();
        }

        @Override
        protected BufferedImage readTile(TileRequest t) {
            int w = t.getTileWidth();
            int h = t.getTileHeight();
            pixelsRead.addAndGet((long) w * h);
            short[][] banks = new short[CHANNELS][w * h];
            double d = t.getDownsample();
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int sx = (int) ((t.getTileX() + x) * d);
                    int sy = (int) ((t.getTileY() + y) * d);
                    for (int c = 0; c < CHANNELS; c++) {
                        if (spots && c == 3) {
                            // Mean over the d x d block: one saturated pixel per 8 x 8 at level 0.
                            int n = (int) Math.max(1, d * d);
                            int hits = d <= 1 ? (sx % 8 == 0 && sy % 8 == 0 ? 1 : 0) : (int) Math.max(1, n / 64);
                            banks[c][y * w + x] = (short) Math.round((hits * 65535.0 + (n - hits) * 1000.0) / n);
                        } else {
                            banks[c][y * w + x] = (short) (!spots && c == 3 && sx < SIDE / 10 ? 65535 : 1000 + c);
                        }
                    }
                }
            }
            return new BufferedImage(
                    ColorModelFactory.createColorModel(PixelType.UINT16, metadata.getChannels()),
                    Raster.createWritableRaster(
                            new BandedSampleModel(DataBuffer.TYPE_USHORT, w, h, CHANNELS),
                            new DataBufferUShort(banks, w * h),
                            null),
                    false,
                    null);
        }

        @Override
        protected java.util.Map<qupath.lib.regions.RegionRequest, BufferedImage> getCache() {
            return null;
        }

        @Override
        protected ServerBuilder<BufferedImage> createServerBuilder() {
            return null;
        }

        @Override
        protected String createID() {
            return metadata.getName() + spots + System.identityHashCode(this);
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
