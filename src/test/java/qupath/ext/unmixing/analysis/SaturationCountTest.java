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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import qupath.ext.unmixing.check.Preflight;
import qupath.lib.images.servers.PixelType;
import qupath.lib.regions.ImageRegion;
import qupath.lib.regions.RegionRequest;

class SaturationCountTest {

    @Test
    void floatingPointPixelsCannotBeMeasuredAndSayWhy() {
        SaturationCount c = SaturationCount.forType(PixelType.FLOAT32, 3);
        c.put("t", 100, new long[3], null);

        SaturationCount.Report r = c.report(List.of("a", "b", "c"), null, 1);

        assertFalse(c.measurable());
        assertNull(r.warning("img"));
        assertEquals(
                "img: saturation could not be measured: FLOAT32 pixels have no fixed maximum value, so saturation"
                        + " cannot be read from the values; check the acquisition software or the raw images.",
                r.text("img"));
        assertTrue(r.toRecord("img").notMeasured.startsWith("FLOAT32 pixels have no fixed maximum"));
    }

    @Test
    void thirtyTwoBitIntegersAreNotGuessed() {
        assertFalse(SaturationCount.forType(PixelType.UINT32, 2).measurable());
        assertFalse(SaturationCount.forType(PixelType.INT32, 2).measurable());
    }

    @Test
    void eightBitPixelsCountAt255AndOnlyInsideTheMask() {
        SaturationCount c = SaturationCount.forType(PixelType.UINT8, 2);
        float[] band0 = {255, 254, 255, 255};
        float[] band1 = {0, 255, 0, 255};
        byte[] mask = {1, 1, 1, 0};
        boolean[] any = new boolean[4];

        long n0 = c.countBand(band0, mask, any);
        long n1 = c.countBand(band1, mask, any);
        c.put("t", 3, new long[] {n0, n1}, any);
        SaturationCount.Report r = c.report(List.of("A", "B"), null, 1);

        assertEquals(2, n0); // the fourth pixel is outside the mask
        assertEquals(1, n1);
        assertEquals(3, r.processedPixels());
        assertEquals(3, r.anyPixels());
        assertTrue(r.warning("img").contains("(value 255, the largest UINT8 value)"), r.warning("img"));
    }

    @Test
    void aTileCountedTwiceReplacesItsFirstCount() {
        SaturationCount c = SaturationCount.forType(PixelType.UINT16, 1);
        c.put("00000,00000,0000000000,0000000000", 10, new long[] {4}, null);
        c.put("00000,00000,0000000000,0000000000", 10, new long[] {4}, null);
        c.put("00000,00000,0000000000,0000000512", 10, new long[] {1}, null);

        SaturationCount.Report r = c.report(List.of("A"), null, 1);

        assertEquals(20, r.processedPixels());
        assertEquals(5, r.saturated()[0]);
    }

    @Test
    void theUnmixingServerCountsATileReadTwiceOnce() throws Exception {
        var refs = new double[][] {new double[32], new double[32]};
        for (int i = 0; i < 32; i++) {
            refs[0][i] = 1 + i;
            refs[1][i] = 32 - i;
        }
        try (var source = new SaturationRunTest.SaturatedServer(refs, 0.5)) {
            UnmixedImageServer s = new UnmixedImageServer(
                    source,
                    List.of("a", "b"),
                    true,
                    (chw, ch, h, w) -> new TileUnmixer.Result(
                            new float[][] {new float[h * w], new float[h * w], new float[h * w]},
                            TileUnmixer.TileStats.EMPTY),
                    ImageRegion.createInstance(0, 0, 100, 100, 0, 0),
                    null,
                    true,
                    null,
                    "test");
            RegionRequest rr = RegionRequest.createInstance(s.getPath(), 1, 0, 0, 100, 100);
            s.readRegion(rr);
            s.readRegion(rr);

            SaturationCount.Report r = s.saturationReport();

            assertEquals(2, s.tilesComputed(), "the tile was computed twice");
            assertEquals(10000, r.processedPixels());
            assertEquals(5000, r.saturated()[1]);
            assertEquals(0.25, r.pixelAreaUm2(), 1e-12);
        }
    }

    @Test
    void smallPercentagesKeepTwoSignificantDigitsWithoutENotation() {
        assertEquals("0", Preflight.percentText(0));
        assertEquals("0.000041", Preflight.percentText(0.0000412));
        assertEquals("0.031", Preflight.percentText(100.0 / 318000 * 100));
        assertEquals("8.3", Preflight.percentText(8.333));
        assertEquals("50.0", Preflight.percentText(50));
    }
}
