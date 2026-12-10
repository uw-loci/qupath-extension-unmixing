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
                null,
                null,
                null);
        assertEquals(12, f.planes("all"));
        assertEquals(1, f.planes("current"));
    }

    @Test
    void tiffDescriptionsAreReadFromClassicAndBigTiff(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        String xml = "<PerkinElmer-QPI-ImageDescription><IsUnmixedComponent>True</IsUnmixedComponent>"
                + "</PerkinElmer-QPI-ImageDescription>";
        java.nio.file.Path classic = dir.resolve("classic.tif");
        java.nio.file.Files.write(classic, tiff(xml, false));
        java.nio.file.Path big = dir.resolve("big.tif");
        java.nio.file.Files.write(big, tiff(xml, true));
        java.nio.file.Path notTiff = dir.resolve("x.tif");
        java.nio.file.Files.writeString(notTiff, "hello world, not a tiff");

        assertEquals(xml, TiffDescription.firstImageDescription(classic, 1 << 20));
        assertEquals(xml, TiffDescription.firstImageDescription(big, 1 << 20));
        assertEquals(null, TiffDescription.firstImageDescription(notTiff, 1 << 20));
    }

    /** A little-endian TIFF holding only an IFD with an ImageDescription (enough for the reader). */
    private static byte[] tiff(String description, boolean big) {
        byte[] text = (description + "\0").getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(64 + text.length).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.put((byte) 'I').put((byte) 'I');
        if (big) {
            b.putShort((short) 43).putShort((short) 8).putShort((short) 0).putLong(16);
            b.putLong(1); // one entry
            b.putShort((short) 270).putShort((short) 2).putLong(text.length).putLong(16 + 8 + 20 + 8);
            b.putLong(0); // next IFD
        } else {
            b.putShort((short) 42).putInt(8);
            b.putShort((short) 1);
            b.putShort((short) 270).putShort((short) 2).putInt(text.length).putInt(8 + 2 + 12 + 4);
            b.putInt(0);
        }
        b.put(text);
        return java.util.Arrays.copyOf(b.array(), b.position());
    }
}
