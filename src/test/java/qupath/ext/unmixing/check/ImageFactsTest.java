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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.awt.image.WritableRaster;
import java.util.List;
import org.junit.jupiter.api.Test;
import qupath.lib.images.servers.ImageChannel;
import qupath.lib.images.servers.WrappedBufferedImageServer;

class ImageFactsTest {

    @Test
    void saturationCountsPixelsWithAnyChannelAtTheMaximum() {
        BufferedImage img = new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB);
        WritableRaster r = img.getRaster();
        r.setSample(0, 0, 0, 255);
        r.setSample(0, 0, 2, 255); // same pixel, two bands
        r.setSample(5, 5, 2, 255);
        ImageFacts.Saturation s = ImageFacts.saturation(img, 255);
        assertEquals(0.02, s.fraction(), 1e-12);
        assertEquals(List.of(0, 2), s.channels());
        assertEquals(0.0, ImageFacts.saturation(img, 256).fraction());
    }

    @Test
    void readsAnRgbServerAsRgbWithoutWavelengths() {
        BufferedImage img = new BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB);
        var server = new WrappedBufferedImageServer("photo", img);
        ImageFacts f = ImageFacts.read("photo", "1", server, true);
        assertTrue(f.readable());
        assertTrue(f.rgb());
        assertEquals(40, f.width());
        assertEquals(30, f.height());
        assertNull(f.wavelengthsNm());
        assertNull(f.saturatedFraction(), "not measured on RGB");
        assertNull(f.pixelSizeUm());
    }

    @Test
    void wavelengthsComeFromChannelNamesWhenNotOme() {
        BufferedImage img = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        var channels = List.of(
                ImageChannel.getInstance("500 nm", 0xff0000),
                ImageChannel.getInstance("Ch2 520.5nm", 0x00ff00),
                ImageChannel.getInstance("540 nm", 0x0000ff));
        ImageFacts f = ImageFacts.read("x", null, new WrappedBufferedImageServer("x", img, channels), false);
        assertArrayEquals(new double[] {500, 520.5, 540}, f.wavelengthsNm());
        assertEquals("channel_names", f.wavelengthSource());
        assertNull(ImageFacts.omeEmissionWavelengths(new WrappedBufferedImageServer("x", img)));
    }

    @Test
    void unreadableImagesKeepTheirReason() {
        ImageFacts f = ImageFacts.unreadable("gone", "3", "File not found");
        assertFalse(f.readable());
        assertEquals("File not found", f.readError());
        assertEquals(1, f.planes("all"));
    }

    @Test
    void planesFollowTheSetting() {
        ImageFacts f = new ImageFacts(
                "s",
                null,
                1,
                1,
                2,
                List.of("a", "b"),
                null,
                null,
                "UINT16",
                16,
                0.2,
                4,
                3,
                false,
                null,
                null,
                null,
                null);
        assertEquals(12, f.planes("all"));
        assertEquals(1, f.planes("current"));
    }
}
