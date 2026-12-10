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

import java.awt.image.BufferedImage;
import java.awt.image.Raster;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import qupath.ext.unmixing.analysis.RegionPlan;
import qupath.lib.images.ImageData;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.servers.PixelType;
import qupath.lib.objects.PathObject;
import qupath.lib.regions.RegionRequest;
import qupath.lib.roi.interfaces.ROI;

/**
 * The per-channel offset (camera dark level or background) to subtract before the fit: none,
 * values entered, or the median of each channel over the pixels inside the image's area
 * annotations of one class.
 *
 * @param values C values entered, or null
 * @param backgroundClass class of the background annotations to measure, or empty
 */
public record OffsetSpec(double[] values, String backgroundClass) {

    /** No offset (the default). */
    public static final OffsetSpec NONE = new OffsetSpec(null, "");

    /** Most values collected for a floating-point median (4 bytes each). */
    static final long MAX_FLOAT_VALUES = 64L * 1024 * 1024;

    public OffsetSpec {
        values = values == null ? null : values.clone();
        backgroundClass = backgroundClass == null ? "" : backgroundClass.strip();
        if (values != null && !backgroundClass.isEmpty()) {
            throw new IllegalArgumentException(
                    "Give either offset (values) or offsetClass (background annotations), not both");
        }
    }

    /**
     * Parses the run options.
     *
     * @param offset null, empty, 0, or one number per channel
     * @param offsetClass null or empty, or a class name
     */
    public static OffsetSpec of(Object offset, String offsetClass) {
        double[] v = null;
        if (offset != null
                && !(offset instanceof CharSequence cs && cs.toString().isBlank())) {
            v = InputCorrection.numbers(offset, "offset");
            if (Arrays.stream(v).allMatch(d -> d == 0)) {
                v = null;
            }
        }
        return new OffsetSpec(v, offsetClass);
    }

    /** @return true when nothing is subtracted */
    public boolean none() {
        return values == null && backgroundClass.isEmpty();
    }

    @Override
    public double[] values() {
        return values == null ? null : values.clone();
    }

    /** @return true when an annotation of this spec's background class is {@code p} */
    public boolean isBackground(PathObject p) {
        return !backgroundClass.isEmpty()
                && p.getPathClass() != null
                && backgroundClass.equals(p.getPathClass().toString());
    }

    /**
     * An offset for one image.
     *
     * @param values C values, or null for none
     * @param source how they were obtained, for the record; null for none
     * @param pixels background pixels measured (0 when entered)
     */
    public record Resolved(double[] values, String source, long pixels) {
        /** No offset. */
        public static final Resolved NONE = new Resolved(null, null, 0);

        @Override
        public double[] values() {
            return values == null ? null : values.clone();
        }
    }

    /**
     * The offset for one image: the values entered, or the background measured on it.
     *
     * @param imageName for messages
     * @throws IllegalArgumentException for values of another channel count, or no background
     *     annotation of the class on the image
     */
    public Resolved resolve(ImageData<BufferedImage> imageData, String imageName) throws IOException {
        ImageServer<BufferedImage> server = imageData.getServer();
        int c = server.nChannels();
        if (values != null) {
            if (values.length != c) {
                throw new IllegalArgumentException(String.format(
                        Locale.ROOT, "offset has %d values but %s has %d channels", values.length, imageName, c));
            }
            return new Resolved(values, "entered", 0);
        }
        if (backgroundClass.isEmpty()) {
            return Resolved.NONE;
        }
        List<PathObject> bg = new ArrayList<>();
        for (PathObject p : imageData.getHierarchy().getAnnotationObjects()) {
            if (isBackground(p) && p.getROI() != null && p.getROI().isArea()) {
                bg.add(p);
            }
        }
        if (bg.isEmpty()) {
            throw new IllegalArgumentException(imageName + " has no area annotation of class " + backgroundClass
                    + " to measure the offset on. Draw one on background (no stain, no tissue), or give the "
                    + "offset values instead.");
        }
        Median m = median(server, bg);
        String source = String.format(
                Locale.ROOT,
                "median of %d pixels in %d annotation(s) of class %s",
                m.pixels,
                bg.size(),
                backgroundClass);
        return new Resolved(m.values, source, m.pixels);
    }

    /** Exact per-channel medians and the pixel count. */
    record Median(double[] values, long pixels) {}

    /**
     * The exact median of each channel over the pixels whose centers are inside the annotations (as
     * the reference measurement counts them), at full resolution on each annotation's plane. Integer
     * types use a histogram; floating point collects every value. An even count gives the mean of
     * the two middle values, as NumPy's median.
     */
    static Median median(ImageServer<BufferedImage> server, List<PathObject> annotations) throws IOException {
        int c = server.nChannels();
        PixelType type = server.getPixelType();
        int histBase =
                switch (type) {
                    case UINT8, UINT16 -> 0;
                    case INT8 -> 128;
                    case INT16 -> 32768;
                    default -> -1;
                };
        int bins =
                switch (type) {
                    case UINT8, INT8 -> 256;
                    case UINT16, INT16 -> 65536;
                    default -> 0;
                };
        long[][] hist = bins > 0 ? new long[c][bins] : null;
        List<float[]> collected = new ArrayList<>();
        long count = 0;
        for (PathObject a : annotations) {
            ROI roi = a.getROI();
            RegionPlan plan = RegionPlan.of(roi, server.getWidth(), server.getHeight(), c);
            String problem = plan.problem();
            if (problem != null) {
                throw new IllegalArgumentException(a.getDisplayedName() + ": " + problem);
            }
            if (plan.isEmpty()) {
                continue;
            }
            BufferedImage img = server.readRegion(RegionRequest.createInstance(
                    server.getPath(), 1.0, plan.x(), plan.y(), plan.width(), plan.height(), roi.getZ(), roi.getT()));
            Raster r = img.getRaster();
            int w = plan.width();
            int h = plan.height();
            boolean[] inside = new boolean[w * h];
            int n = 0;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    if (roi.contains(plan.x() + x + 0.5, plan.y() + y + 0.5)) {
                        inside[y * w + x] = true;
                        n++;
                    }
                }
            }
            if (n == 0) {
                continue;
            }
            if (hist == null && (count + n) * c > MAX_FLOAT_VALUES) {
                throw new IllegalArgumentException(String.format(
                        Locale.ROOT,
                        "The background annotations hold more than %d pixel values; draw smaller ones.",
                        MAX_FLOAT_VALUES));
            }
            for (int b = 0; b < c; b++) {
                float[] band = r.getSamples(0, 0, w, h, b, (float[]) null);
                if (hist != null) {
                    for (int i = 0; i < band.length; i++) {
                        if (inside[i]) {
                            hist[b][(int) band[i] + histBase]++;
                        }
                    }
                } else {
                    float[] keep = new float[n];
                    int k = 0;
                    for (int i = 0; i < band.length; i++) {
                        if (inside[i]) {
                            keep[k++] = band[i];
                        }
                    }
                    collected.add(keep);
                }
            }
            count += n;
        }
        if (count == 0) {
            throw new IllegalArgumentException("The background annotations contain no pixels.");
        }
        double[] med = new double[c];
        for (int b = 0; b < c; b++) {
            if (hist != null) {
                med[b] = histMedian(hist[b], count) - histBase;
            } else {
                float[] all = new float[(int) count];
                int pos = 0;
                for (int i = b; i < collected.size(); i += c) {
                    float[] part = collected.get(i);
                    System.arraycopy(part, 0, all, pos, part.length);
                    pos += part.length;
                }
                Arrays.sort(all);
                med[b] = count % 2 == 1
                        ? all[(int) (count / 2)]
                        : ((double) all[(int) (count / 2) - 1] + all[(int) (count / 2)]) / 2.0;
            }
        }
        return new Median(med, count);
    }

    /** Median of {@code count} values from a histogram (bin index = value). */
    static double histMedian(long[] hist, long count) {
        long lowRank = (count - 1) / 2; // 0-based ranks of the middle value(s)
        long highRank = count / 2;
        double low = Double.NaN;
        long seen = 0;
        for (int v = 0; v < hist.length; v++) {
            if (hist[v] == 0) {
                continue;
            }
            long next = seen + hist[v];
            if (Double.isNaN(low) && lowRank < next) {
                low = v;
            }
            if (highRank < next) {
                return (low + v) / 2.0;
            }
            seen = next;
        }
        throw new IllegalStateException("histogram holds fewer than " + count + " values");
    }
}
