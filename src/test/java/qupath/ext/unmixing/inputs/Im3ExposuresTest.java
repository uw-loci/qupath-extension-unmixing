/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.inputs;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class Im3ExposuresTest {

    @TempDir
    Path tmp;

    /** IM3 records as Bio-Formats' IM3Reader reads them. */
    static byte[] rec(String name, int type, byte[] payload) {
        byte[] n = name.getBytes(StandardCharsets.ISO_8859_1);
        ByteBuffer b = ByteBuffer.allocate(4 + n.length + 8 + payload.length).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(n.length).put(n).putInt(payload.length + 8).putInt(type).put(payload);
        return b.array();
    }

    static byte[] container(String name, byte[]... children) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[8]); // IM3Reader skips 8 bytes before the first child
        for (byte[] c : children) {
            out.writeBytes(c);
        }
        out.writeBytes(new byte[8]);
        return rec(name, 0, out.toByteArray());
    }

    static byte[] ints(String name, int... v) {
        ByteBuffer b = ByteBuffer.allocate(8 + 4 * v.length).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(1).putInt(v.length);
        for (int x : v) {
            b.putInt(x);
        }
        return rec(name, 6, b.array());
    }

    static byte[] floats(String name, float... v) {
        ByteBuffer b = ByteBuffer.allocate(8 + 4 * v.length + 4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(1).putInt(v.length);
        for (float x : v) {
            b.putFloat(x);
        }
        return rec(name, 7, b.array());
    }

    /**
     * A record typed as a container that holds a string, as the Vectra files' {@code TimeStamp}
     * does: its content does not parse as records.
     */
    static byte[] timeStamp() {
        byte[] text = "20190628T135955.746".getBytes(StandardCharsets.ISO_8859_1);
        ByteBuffer b = ByteBuffer.allocate(8 + 4 + text.length + 4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(1).putInt(0).putInt(text.length).put(text).putInt(0);
        return rec("TimeStamp", 0, b.array());
    }

    /** A file laid out like the Vectra files: data set, shape, a pixel record, the basis exposures per cube. */
    static byte[] file(int bands, float[]... cubes) {
        byte[][] perCube = new byte[cubes.length][];
        for (int i = 0; i < cubes.length; i++) {
            perCube[i] = container("", floats("Exposure", cubes[i]), floats("Wavelength", 500f));
        }
        byte[] dataSet = container(
                "DataSet",
                container(
                        "",
                        ints("Shape", 4, 3, bands),
                        timeStamp(),
                        // Another Exposure record elsewhere must be ignored.
                        container("Protocol", container("", floats("Exposure", 999f))),
                        rec("Data", 1, new byte[4 * 3 * bands * 2]),
                        container("SpectralBasisInfo", perCube)));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(ByteBuffer.allocate(4)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(Im3Exposures.COOKIE)
                .array());
        out.writeBytes(ints("FileVersion", 3));
        out.writeBytes(container("", dataSet));
        return out.toByteArray();
    }

    @Test
    void readsOneExposurePerBandInBandOrder() throws IOException {
        Path f = tmp.resolve("core.im3");
        Files.write(f, file(5, new float[] {3.24f, 3.24f}, new float[] {6.86f, 6.86f}, new float[] {15.7f}));
        assertTrue(Im3Exposures.isIm3(f));
        assertArrayEquals(
                new double[] {3.24f, 3.24f, 6.86f, 6.86f, 15.7f}, Im3Exposures.read(f), "ms per band, file order");
    }

    @Test
    void aCountThatDoesNotMatchTheBandsIsRefused() throws IOException {
        Path f = tmp.resolve("short.im3");
        Files.write(f, file(6, new float[] {3.24f, 3.24f}, new float[] {6.86f}));
        IOException e = assertThrows(IOException.class, () -> Im3Exposures.read(f));
        assertTrue(e.getMessage().contains("3 exposures in SpectralBasisInfo for 6 bands"), e.getMessage());
    }

    @Test
    void anotherFileIsNotAnIm3File() throws IOException {
        Path f = tmp.resolve("other.im3");
        Files.write(f, new byte[] {1, 2, 3, 4, 5, 6, 7, 8});
        assertFalse(Im3Exposures.isIm3(f));
        assertThrows(IOException.class, () -> Im3Exposures.read(f));
    }

    @Test
    void aTruncatedFileIsAnErrorNotAHang() throws IOException {
        byte[] whole = file(2, new float[] {1f, 2f});
        Path f = tmp.resolve("cut.im3");
        Files.write(f, java.util.Arrays.copyOf(whole, whole.length / 2));
        assertThrows(IOException.class, () -> Im3Exposures.read(f));
    }
}
