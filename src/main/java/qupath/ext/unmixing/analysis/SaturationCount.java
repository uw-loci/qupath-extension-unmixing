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

import java.awt.image.BufferedImage;
import java.awt.image.Raster;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.AtomicLong;
import qupath.ext.unmixing.check.Preflight;
import qupath.ext.unmixing.run.RunRecord;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.servers.PixelCalibration;
import qupath.lib.images.servers.PixelType;
import qupath.lib.regions.RegionRequest;
import qupath.lib.roi.interfaces.ROI;

/**
 * Exact counts of saturated pixels, per input channel, over every pixel a run processes. A pixel
 * is saturated in a channel when its raw value (as read from the file, before any offset or
 * exposure scaling) equals the largest value of the image's pixel type, for example 65535 in a
 * 16-bit image.
 *
 * <p>Counts are kept per tile under a key, so a tile computed twice replaces its first count
 * instead of adding to it. Thread-safe.
 */
public final class SaturationCount {

    /** Why the extension cannot say whether a camera saturated below its file's maximum. */
    public static final String CEILING_NOTE = "Counted at the pixel type's maximum. A camera whose own maximum is"
            + " lower (for example 12-bit data stored in 16-bit files) saturates at a value the file does not"
            + " record, and such pixels are not counted.";

    /** The sentence that says why saturation matters, used in every warning. */
    public static final String WHY = "Saturated pixels hold less than the real light, so the unmixed values in them"
            + " are wrong for every component with light in those channels.";

    private final int channels;
    private final float max;
    private final String value;
    private final String notMeasured;
    /** key -> {processed pixels, pixels saturated in any channel, then one count per channel} */
    private final ConcurrentSkipListMap<String, long[]> tiles = new ConcurrentSkipListMap<>();

    private final AtomicLong nanos = new AtomicLong();

    private SaturationCount(int channels, float max, String value, String notMeasured) {
        this.channels = channels;
        this.max = max;
        this.value = value;
        this.notMeasured = notMeasured;
    }

    /**
     * @param type the source's pixel type
     * @param channels the source's channel count
     * @return a counter at the type's maximum, or one that says why it cannot count
     */
    public static SaturationCount forType(PixelType type, int channels) {
        if (type.isFloatingPoint()) {
            return new SaturationCount(
                    channels,
                    Float.NaN,
                    null,
                    type + " pixels have no fixed maximum value, so saturation cannot be read from the values;"
                            + " check the acquisition software or the raw images");
        }
        if (type.getBitsPerPixel() > 16) {
            return new SaturationCount(
                    channels,
                    Float.NaN,
                    null,
                    type + " pixels are read as 32-bit floats here, which cannot tell the maximum from values just"
                            + " below it");
        }
        double m = type.getUpperBound().doubleValue();
        return new SaturationCount(
                channels, (float) m, String.format(Locale.ROOT, "%d, the largest %s value", (long) m, type), null);
    }

    /**
     * @param channels channel count
     * @param why why nothing could be counted
     * @return a counter that counts nothing and reports {@code why}
     */
    public static SaturationCount notMeasured(int channels, String why) {
        return new SaturationCount(channels, Float.NaN, null, why);
    }

    /** @return a counter for {@code server}'s pixel type and channels */
    public static SaturationCount forServer(ImageServer<BufferedImage> server) {
        return forType(server.getPixelType(), server.nChannels());
    }

    /** @return true when the pixel type has a maximum to count */
    public boolean measurable() {
        return notMeasured == null;
    }

    /**
     * Counts one channel of a tile. Call once per channel, then {@link #put}.
     *
     * @param band raw values of one channel, row by row
     * @param mask 1 = processed, 0 = not, per pixel; null when every pixel is processed
     * @param any set true for each processed pixel saturated here; may be null
     * @return processed pixels at the maximum in this channel
     */
    public long countBand(float[] band, byte[] mask, boolean[] any) {
        if (!measurable()) {
            return 0;
        }
        long t0 = System.nanoTime();
        long n = 0;
        float m = max;
        for (int i = 0; i < band.length; i++) {
            if (band[i] >= m && (mask == null || mask[i] != 0)) {
                n++;
                if (any != null) {
                    any[i] = true;
                }
            }
        }
        nanos.addAndGet(System.nanoTime() - t0);
        return n;
    }

    /**
     * Stores one tile's counts, replacing an earlier count under the same key.
     *
     * @param key the tile's position (plane, y, x) or the region's ID
     * @param processed pixels the run processed in this tile
     * @param perChannel saturated pixels per channel
     * @param any the per-pixel flags {@link #countBand} set, or null
     */
    public void put(String key, long processed, long[] perChannel, boolean[] any) {
        long t0 = System.nanoTime();
        long[] row = new long[channels + 2];
        row[0] = processed;
        if (any != null) {
            long a = 0;
            for (boolean b : any) {
                if (b) {
                    a++;
                }
            }
            row[1] = a;
        }
        System.arraycopy(perChannel, 0, row, 2, Math.min(channels, perChannel.length));
        tiles.put(key, row);
        nanos.addAndGet(System.nanoTime() - t0);
    }

    /**
     * Counts a raster's channels and stores them under {@code key}.
     *
     * @param raster raw values, one band per channel
     * @param mask 1 = processed, per pixel; null for all
     */
    public void countRaster(String key, Raster raster, byte[] mask) {
        int w = raster.getWidth();
        int h = raster.getHeight();
        long processed = mask == null ? (long) w * h : ones(mask);
        long[] per = new long[channels];
        boolean[] any = measurable() ? new boolean[w * h] : null;
        if (measurable()) {
            float[] band = new float[w * h];
            for (int b = 0; b < Math.min(channels, raster.getNumBands()); b++) {
                raster.getSamples(0, 0, w, h, b, band);
                per[b] = countBand(band, mask, any);
            }
        }
        put(key, processed, per, any);
    }

    /**
     * Reads a region at full resolution, tile by tile, and counts its pixels whose centers are
     * inside {@code roi}: the pixels the measurements output solves (see {@code
     * ApposeArrays.roiMaskUint8HW}).
     *
     * @param key the region's ID; tiles are stored as {@code key/y,x}
     * @param roi pixels to count, in image coordinates, or null for the whole box
     */
    public void countRegion(
            String key, ImageServer<BufferedImage> server, int x, int y, int w, int h, int z, int t, ROI roi)
            throws IOException {
        int tile = UnmixingSettings.TILE_SIZE;
        for (int ty = y; ty < y + h; ty += tile) {
            for (int tx = x; tx < x + w; tx += tile) {
                int tw = Math.min(tile, x + w - tx);
                int th = Math.min(tile, y + h - ty);
                byte[] mask = mask(roi, tx, ty, tw, th);
                String k = String.format(Locale.ROOT, "%s/%010d,%010d", key, ty, tx);
                if (mask != null && ones(mask) == 0) {
                    put(k, 0, new long[channels], null);
                    continue;
                }
                BufferedImage img =
                        server.readRegion(RegionRequest.createInstance(server.getPath(), 1.0, tx, ty, tw, th, z, t));
                countRaster(k, img.getRaster(), mask);
            }
        }
    }

    /** @return 1 where the pixel center is inside {@code roi}, else 0; null when {@code roi} is null */
    static byte[] mask(ROI roi, int x, int y, int w, int h) {
        if (roi == null) {
            return null;
        }
        byte[] m = new byte[w * h];
        if (!roi.getShape().intersects(x, y, w, h)) {
            return m;
        }
        for (int row = 0; row < h; row++) {
            for (int col = 0; col < w; col++) {
                if (roi.contains(x + col + 0.5, y + row + 0.5)) {
                    m[row * w + col] = 1;
                }
            }
        }
        return m;
    }

    static long ones(byte[] mask) {
        long n = 0;
        for (byte b : mask) {
            if (b != 0) {
                n++;
            }
        }
        return n;
    }

    /**
     * Counts a pixel sample, stored under the key {@code sample}.
     *
     * @param pixels {@code [n][channels]} raw values
     */
    public void countSample(double[][] pixels) {
        long[] per = new long[channels];
        boolean[] any = new boolean[pixels.length];
        if (measurable()) {
            for (int p = 0; p < pixels.length; p++) {
                for (int c = 0; c < Math.min(channels, pixels[p].length); c++) {
                    if (pixels[p][c] >= max) {
                        per[c]++;
                        any[p] = true;
                    }
                }
            }
        }
        put("sample", pixels.length, per, any);
    }

    /** @return seconds spent counting so far, summed over threads */
    public double seconds() {
        return nanos.get() / 1e9;
    }

    /**
     * The totals so far.
     *
     * @param names channel names, in order
     * @param cal the source's calibration; areas are given only when it has a pixel size in um
     * @param planes z-slices x time points covered (areas are summed over them)
     */
    public Report report(List<String> names, PixelCalibration cal, int planes) {
        long[] sum = new long[channels + 2];
        for (long[] row : tiles.values()) {
            for (int i = 0; i < sum.length; i++) {
                sum[i] += row[i];
            }
        }
        long[] per = new long[channels];
        System.arraycopy(sum, 2, per, 0, channels);
        Double area = cal != null && cal.hasPixelSizeMicrons()
                ? cal.getPixelWidthMicrons() * cal.getPixelHeightMicrons()
                : null;
        return new Report(value, notMeasured, sum[0], sum[1], List.copyOf(names), per, area, planes, seconds(), null);
    }

    /**
     * The totals as an estimate from a pixel sample ({@link #countSample}): percentages only, no
     * areas.
     *
     * @param names channel names, in order
     * @param sample what the sample is, for the text
     */
    public Report reportSample(List<String> names, String sample) {
        Report r = report(names, null, 1);
        return new Report(
                r.value(),
                r.notMeasured(),
                r.processedPixels(),
                r.anyPixels(),
                r.names(),
                r.saturated(),
                null,
                1,
                r.seconds(),
                sample == null ? "no sample" : sample);
    }

    /**
     * Saturated pixels over what a run processed.
     *
     * @param value the saturation value in words, or null when not measured
     * @param notMeasured why saturation could not be measured, or null
     * @param processedPixels pixels processed (over every plane covered)
     * @param anyPixels pixels saturated in at least one channel
     * @param names channel names
     * @param saturated per channel, pixels at the maximum
     * @param pixelAreaUm2 one pixel's area in um^2, or null when the image has no pixel size
     * @param planes planes covered
     * @param seconds time spent counting, summed over threads
     * @param sample what the pixel sample was when this is an estimate from one, or null for an exact
     *     count over everything processed
     */
    public record Report(
            String value,
            String notMeasured,
            long processedPixels,
            long anyPixels,
            List<String> names,
            long[] saturated,
            Double pixelAreaUm2,
            int planes,
            double seconds,
            String sample) {

        /** @return true when any channel has a saturated pixel */
        public boolean anySaturated() {
            for (long n : saturated) {
                if (n > 0) {
                    return true;
                }
            }
            return false;
        }

        /** @return percent of the processed pixels */
        public double percent(long pixels) {
            return processedPixels == 0 ? 0 : 100.0 * pixels / processedPixels;
        }

        /** @return the channel's name, or "channel n" */
        public String name(int c) {
            return c < names.size() && names.get(c) != null ? names.get(c) : "channel " + (c + 1);
        }

        /** @return "Texas Red 252,414 pixels = 62,600.1 um^2 = 0.029 %" for one channel */
        public String channelText(int c) {
            long n = saturated[c];
            StringBuilder sb = new StringBuilder(name(c))
                    .append(' ')
                    .append(String.format(Locale.ROOT, "%,d", n))
                    .append(n == 1 ? " pixel" : " pixels");
            if (pixelAreaUm2 != null) {
                sb.append(" = ")
                        .append(String.format(Locale.ROOT, "%,.1f", n * pixelAreaUm2))
                        .append(" um^2");
            }
            sb.append(" = ").append(Preflight.percentText(percent(n))).append(" %");
            return sb.toString();
        }

        /**
         * @return the WARNING for one image when a channel has saturated pixels, else null: a header
         *     line, one indented line per saturated channel, the any-channel count and why it matters
         * @param image the image's name
         */
        public String warning(String image) {
            if (notMeasured != null || !anySaturated()) {
                return null;
            }
            if (sample != null) {
                return sampleWarning(image);
            }
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (int c = 0; c < saturated.length; c++) {
                if (saturated[c] > 0) {
                    sb.append("\n  ").append(channelText(c));
                    n++;
                }
            }
            return String.format(
                            Locale.ROOT,
                            "WARNING: %s has saturated pixels (value %s) in %d of %d channels, as percent of the %s"
                                    + " processed%s%s:",
                            image,
                            value,
                            n,
                            saturated.length,
                            processedText(),
                            planes > 1 ? ", summed over " + planes + " planes" : "",
                            pixelAreaUm2 == null ? " (no areas in um^2: the image has no pixel size)" : "")
                    + sb
                    + "\n  "
                    + anyText()
                    + "\n  "
                    + WHY;
        }

        private String sampleWarning(String image) {
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (int c = 0; c < saturated.length; c++) {
                if (saturated[c] > 0) {
                    sb.append("\n  ").append(channelText(c));
                    n++;
                }
            }
            return String.format(
                            Locale.ROOT,
                            "WARNING: %s: an estimate from a sample (%s): saturated pixels (value %s) in %d of %d"
                                    + " channels, as percent of the %,d sampled pixels:",
                            image,
                            sample,
                            value,
                            n,
                            saturated.length,
                            processedPixels)
                    + sb
                    + "\n  "
                    + anyText()
                    + "\n  "
                    + WHY
                    + " A sample gives no areas; Run counts every pixel it unmixes.";
        }

        /** @return for the log: the warning, "none found" or why it was not measured */
        public String text(String image) {
            String w = warning(image);
            if (w != null) {
                return w;
            }
            if (notMeasured != null) {
                return image + ": saturation could not be measured: " + notMeasured + ".";
            }
            if (sample != null) {
                return String.format(
                        Locale.ROOT,
                        "%s: an estimate from a sample (%s): none in the sample (no channel at value %s in the %,d"
                                + " sampled pixels). Pixels outside the sample can still be saturated; Run counts every"
                                + " pixel it unmixes.",
                        image,
                        sample,
                        value,
                        processedPixels);
            }
            return String.format(
                    Locale.ROOT,
                    "%s: no saturated pixels (value %s) in any channel of the %s processed.",
                    image,
                    value,
                    processedText());
        }

        private String processedText() {
            StringBuilder sb = new StringBuilder(String.format(Locale.ROOT, "%,d pixels", processedPixels));
            if (pixelAreaUm2 != null) {
                sb.append(String.format(Locale.ROOT, " (%,.1f um^2)", processedPixels * pixelAreaUm2));
            }
            return sb.toString();
        }

        private String anyText() {
            return String.format(
                    Locale.ROOT,
                    "In at least one channel: %,d pixels = %s %%",
                    anyPixels,
                    Preflight.percentText(percent(anyPixels)));
        }

        /**
         * @param image the image's name, for the warning
         * @return the run record's form
         */
        public RunRecord.Saturation toRecord(String image) {
            RunRecord.Saturation s = new RunRecord.Saturation();
            s.value = value;
            s.notMeasured = notMeasured;
            s.processedPixels = processedPixels;
            s.planes = planes;
            s.pixelAreaUm2 = pixelAreaUm2;
            s.processedAreaUm2 = pixelAreaUm2 == null ? null : processedPixels * pixelAreaUm2;
            s.anyChannelPixels = anyPixels;
            s.anyChannelPercent = percent(anyPixels);
            s.note = CEILING_NOTE;
            s.sample = sample;
            s.channels = new ArrayList<>();
            for (int c = 0; c < saturated.length; c++) {
                RunRecord.SaturatedChannel ch = new RunRecord.SaturatedChannel();
                ch.channel = c;
                ch.name = name(c);
                ch.pixels = saturated[c];
                ch.areaUm2 = pixelAreaUm2 == null ? null : saturated[c] * pixelAreaUm2;
                ch.percent = percent(saturated[c]);
                s.channels.add(ch);
            }
            s.warning = warning(image);
            return s;
        }
    }
}
