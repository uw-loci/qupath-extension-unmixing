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

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Reads the ImageDescription (tag 270) of a TIFF file's first image, classic or BigTIFF, without
 * an image library. Vendor software writes its own XML there (PerkinElmer inForm marks unmixed
 * component files with {@code <IsUnmixedComponent>True</IsUnmixedComponent>}), which QuPath's
 * readers do not expose.
 */
public final class TiffDescription {

    private static final int TAG_IMAGE_DESCRIPTION = 270;

    private TiffDescription() {}

    /**
     * @param file a local file
     * @param maxBytes longest description read; a longer one is cut
     * @return the first image's description (ASCII or UTF-16 as found), or null when the file is
     *     not a TIFF or has none
     */
    public static String firstImageDescription(Path file, int maxBytes) throws IOException {
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
            ByteBuffer head = read(ch, 0, 16);
            if (head.remaining() < 8) {
                return null;
            }
            ByteOrder order;
            if (head.get(0) == 'I' && head.get(1) == 'I') {
                order = ByteOrder.LITTLE_ENDIAN;
            } else if (head.get(0) == 'M' && head.get(1) == 'M') {
                order = ByteOrder.BIG_ENDIAN;
            } else {
                return null;
            }
            head.order(order);
            int magic = head.getShort(2) & 0xffff;
            boolean big;
            long ifd;
            if (magic == 42) {
                big = false;
                ifd = head.getInt(4) & 0xffffffffL;
            } else if (magic == 43 && head.remaining() >= 16) {
                big = true;
                ifd = head.getLong(8);
            } else {
                return null;
            }
            if (ifd <= 0 || ifd >= ch.size()) {
                return null;
            }
            ByteBuffer countBuf = read(ch, ifd, big ? 8 : 2).order(order);
            long count = big ? countBuf.getLong(0) : countBuf.getShort(0) & 0xffff;
            int entrySize = big ? 20 : 12;
            if (count <= 0 || count > 10_000) {
                return null;
            }
            ByteBuffer entries =
                    read(ch, ifd + (big ? 8 : 2), (int) (count * entrySize)).order(order);
            for (int i = 0; i < count && (i + 1) * entrySize <= entries.limit(); i++) {
                int base = i * entrySize;
                int tag = entries.getShort(base) & 0xffff;
                if (tag != TAG_IMAGE_DESCRIPTION) {
                    continue;
                }
                long n = big ? entries.getLong(base + 4) : entries.getInt(base + 4) & 0xffffffffL;
                int len = (int) Math.min(n, maxBytes);
                byte[] bytes;
                if (n <= (big ? 8 : 4)) {
                    bytes = new byte[len];
                    entries.position(base + (big ? 12 : 8));
                    entries.get(bytes);
                } else {
                    long offset = big ? entries.getLong(base + 12) : entries.getInt(base + 8) & 0xffffffffL;
                    ByteBuffer b = read(ch, offset, len);
                    bytes = new byte[b.remaining()];
                    b.get(bytes);
                }
                return decode(bytes);
            }
            return null;
        }
    }

    private static ByteBuffer read(FileChannel ch, long offset, int n) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(n);
        while (b.hasRemaining()) {
            int r = ch.read(b, offset + b.position());
            if (r < 0) {
                break;
            }
        }
        b.flip();
        return b;
    }

    /** ASCII text, or UTF-16 when every other byte is 0. */
    private static String decode(byte[] bytes) {
        int zeros = 0;
        for (byte b : bytes) {
            if (b == 0) {
                zeros++;
            }
        }
        if (bytes.length >= 4 && zeros > bytes.length / 3) {
            boolean le = bytes[1] == 0 || (bytes[0] == (byte) 0xFF && bytes[1] == (byte) 0xFE);
            return new String(bytes, le ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_16BE).replace("\0", "");
        }
        return new String(bytes, StandardCharsets.ISO_8859_1).replace("\0", "");
    }
}
