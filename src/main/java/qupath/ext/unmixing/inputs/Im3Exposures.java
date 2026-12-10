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

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Per-band exposure times of a Vectra / Nuance {@code .im3} file, which Bio-Formats' IM3Reader
 * does not pass on.
 *
 * <p>The file is a tree of records, each {@code [int32 name length][name][int32 length + 8][int32
 * type][payload]}, little endian, after an int32 cookie of 1985 (the layout Bio-Formats' {@code
 * IM3Reader} parses). The exposures are the float arrays {@code
 * DataSet/(container)/SpectralBasisInfo/(container)/Exposure}, one per filter cube, in band order
 * and in milliseconds; their lengths must add up to the band count in {@code Shape}. Only record
 * headers are read: the pixel record is skipped, so a 400 MB file costs a few hundred small reads.
 */
public final class Im3Exposures {

    static final int COOKIE = 1985;
    private static final int REC_CONTAINER = 0;
    private static final int REC_INT = 6;
    private static final int REC_FLOAT = 7;
    /** Nesting deeper than this is not an IM3 file this reader understands. */
    private static final int MAX_DEPTH = 32;

    private Im3Exposures() {}

    /**
     * @return true when {@code path} starts with the IM3 cookie
     */
    public static boolean isIm3(Path path) {
        try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ)) {
            ByteBuffer b = read(ch, 0, 4);
            return b.remaining() == 4 && b.getInt() == COOKIE;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * Reads the exposure of every band.
     *
     * @return milliseconds per band, in band order
     * @throws IOException if the file cannot be read, or its records do not hold one exposure per
     *     band (the message says what was found)
     */
    public static double[] read(Path path) throws IOException {
        try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ)) {
            ByteBuffer cookie = read(ch, 0, 4);
            if (cookie.remaining() != 4 || cookie.getInt() != COOKIE) {
                throw new IOException("not an IM3 file (no IM3 cookie)");
            }
            long size = ch.size();
            Found found = new Found();
            long off = 4;
            while (off < size - 8) {
                Record r = record(ch, off, size);
                if (r == null) {
                    break;
                }
                if (r.type == REC_CONTAINER) {
                    walk(ch, r, "", found, 0);
                }
                off = r.next;
            }
            if (found.bands < 0) {
                throw new IOException("no DataSet Shape record (band count unknown)");
            }
            if (found.exposures.isEmpty()) {
                throw new IOException("no SpectralBasisInfo Exposure records");
            }
            double[] out = new double[found.exposures.size()];
            for (int i = 0; i < out.length; i++) {
                out[i] = found.exposures.get(i);
            }
            if (out.length != found.bands) {
                throw new IOException(String.format(
                        java.util.Locale.ROOT,
                        "%d exposures in SpectralBasisInfo for %d bands",
                        out.length,
                        found.bands));
            }
            for (double v : out) {
                if (!(v > 0) || !Double.isFinite(v)) {
                    throw new IOException("an exposure in SpectralBasisInfo is not a positive number: " + v);
                }
            }
            return out;
        }
    }

    private static final class Found {
        int bands = -1;
        final List<Double> exposures = new ArrayList<>();
        int dataSets;
    }

    private record Record(String name, int type, long data, long length, long next) {}

    private static void walk(FileChannel ch, Record container, String path, Found found, int depth) throws IOException {
        if (depth > MAX_DEPTH) {
            throw new IOException("IM3 records nested too deeply");
        }
        long end = container.data + container.length;
        long off = container.data + 8;
        while (off < end - 8) {
            Record r = record(ch, off, end);
            if (r == null) {
                return;
            }
            String p = path + "/" + r.name;
            if (r.type == REC_CONTAINER && "DataSet".equals(r.name)) {
                if (found.dataSets == 0) {
                    walkFirstDataSet(ch, r, p, found, depth + 1);
                }
                found.dataSets++;
            } else if (r.type == REC_CONTAINER) {
                walk(ch, r, p, found, depth + 1);
            } else if (found.bands < 0 && r.type == REC_INT && "Shape".equals(r.name) && p.startsWith("/DataSet/")) {
                int[] shape = ints(ch, r);
                if (shape.length >= 3) {
                    found.bands = shape[2];
                }
            } else if (r.type == REC_FLOAT
                    && "Exposure".equals(r.name)
                    && p.startsWith("/DataSet/")
                    && p.endsWith("/SpectralBasisInfo//Exposure")) {
                for (float v : floats(ch, r)) {
                    found.exposures.add((double) v);
                }
            }
            off = r.next;
        }
    }

    /** Walks the first data set only: Bio-Formats opens it as series 0. */
    private static void walkFirstDataSet(FileChannel ch, Record dataSet, String path, Found found, int depth)
            throws IOException {
        long end = dataSet.data + dataSet.length;
        long off = dataSet.data + 8;
        while (off < end - 8) {
            Record r = record(ch, off, end);
            if (r == null) {
                return;
            }
            if (r.type == REC_CONTAINER) {
                walk(ch, r, "/DataSet/" + r.name, found, depth + 1);
                return;
            }
            off = r.next;
        }
    }

    /**
     * @return the record at {@code off}, or null when no well-formed record header fits before
     *     {@code end}. Some records typed as containers hold a value instead (a {@code TimeStamp}
     *     string, for one); their content does not parse as records, and the walk of that container
     *     stops, as it does in IM3Reader.
     */
    private static Record record(FileChannel ch, long off, long end) throws IOException {
        if (off + 4 > end) {
            return null;
        }
        int nameLength = read(ch, off, 4).getInt();
        if (nameLength < 0 || nameLength > 1024 || off + 4 + nameLength + 8 > end) {
            return null;
        }
        ByteBuffer nb = read(ch, off + 4, nameLength + 8);
        byte[] name = new byte[nameLength];
        nb.get(name);
        long length = (nb.getInt() & 0xffffffffL) - 8;
        int type = nb.getInt();
        long data = off + 4 + nameLength + 8;
        if (length < 0 || data + length > end) {
            return null;
        }
        return new Record(new String(name, StandardCharsets.ISO_8859_1), type, data, length, data + length);
    }

    /** IM3Reader's layout: code 0 = one value; else the count, then the values, at data + 8. */
    private static int[] ints(FileChannel ch, Record r) throws IOException {
        ByteBuffer b = read(ch, r.data, (int) Math.min(r.length, 1 << 20));
        int code = b.getInt();
        if (code == 0) {
            return new int[] {b.getInt()};
        }
        int n = b.getInt();
        if (n < 0 || 8L + 4L * n > r.length) {
            throw new IOException("IM3 record " + r.name + " holds fewer values than it says");
        }
        int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            out[i] = b.getInt();
        }
        return out;
    }

    private static float[] floats(FileChannel ch, Record r) throws IOException {
        ByteBuffer b = read(ch, r.data, (int) Math.min(r.length, 1 << 20));
        int code = b.getInt();
        if (code == 0) {
            return new float[] {b.getFloat()};
        }
        int n = b.getInt();
        if (n < 0 || 8L + 4L * n > r.length) {
            throw new IOException("IM3 record " + r.name + " holds fewer values than it says");
        }
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            out[i] = b.getFloat();
        }
        return out;
    }

    private static ByteBuffer read(FileChannel ch, long off, int n) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN);
        while (b.hasRemaining()) {
            int got = ch.read(b, off + b.position());
            if (got < 0) {
                break;
            }
        }
        b.flip();
        if (b.remaining() < n) {
            throw new IOException("IM3 file ends inside a record at byte " + off);
        }
        return b;
    }
}
