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

import java.awt.image.BufferedImage;
import java.awt.image.WritableRaster;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.unmixing.spectra.DetectorSpec;
import qupath.lib.images.servers.ImageChannel;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.servers.PixelCalibration;
import qupath.lib.images.servers.PixelType;
import qupath.lib.regions.RegionRequest;

/**
 * What the data check needs to know about one image. Built from an {@link ImageServer} by {@link
 * #read}, or directly in tests.
 *
 * @param name image name as the user sees it
 * @param entryId project entry ID, or null
 * @param width full-resolution width
 * @param height full-resolution height
 * @param nChannels channel count
 * @param channelNames channel names in order
 * @param wavelengthsNm channel centers in nm, or null when unknown
 * @param wavelengthSource {@link DetectorSpec#SOURCE_OME} or {@link DetectorSpec#SOURCE_CHANNEL_NAMES}, or null
 * @param pixelType QuPath pixel type name, e.g. {@code UINT16}
 * @param bitDepth bits per pixel value
 * @param pixelSizeUm averaged pixel size in um, or null when the image has none
 * @param sizeZ z-slices
 * @param sizeT time points
 * @param rgb true for an RGB image
 * @param saturatedFraction fraction of sampled pixels with any channel at the type maximum, or null when not measured
 * @param saturatedChannels names of channels with any pixel at the maximum
 * @param readError why the image could not be read, or null
 * @param saturationSample what the saturation check read (level and downsample, or tiles), or null
 * @param unmixedBy what says the image is already unmixed (e.g. inForm's IsUnmixedComponent flag),
 *     or null when nothing does
 * @param saturatedChannelFractions per channel, the fraction of sampled pixels at the type maximum
 *     (an estimate from the sample), or null when not measured
 */
public record ImageFacts(
        String name,
        String entryId,
        int width,
        int height,
        int nChannels,
        List<String> channelNames,
        double[] wavelengthsNm,
        String wavelengthSource,
        String pixelType,
        int bitDepth,
        Double pixelSizeUm,
        int sizeZ,
        int sizeT,
        boolean rgb,
        Double saturatedFraction,
        List<String> saturatedChannels,
        String readError,
        String saturationSample,
        String unmixedBy,
        double[] saturatedChannelFractions) {

    private static final Logger logger = LoggerFactory.getLogger(ImageFacts.class);

    /** The saturation sample reads at most about this many full-resolution pixels. */
    static final long SAMPLE_MAX_PIXELS = 4_000_000;
    /** Edge of the tiles read when the sampled level is too large to read whole. */
    static final int SAMPLE_TILE = 512;

    public ImageFacts {
        channelNames = channelNames == null ? List.of() : List.copyOf(channelNames);
        saturatedChannels = saturatedChannels == null ? List.of() : List.copyOf(saturatedChannels);
        wavelengthsNm = wavelengthsNm == null ? null : wavelengthsNm.clone();
        saturatedChannelFractions = saturatedChannelFractions == null ? null : saturatedChannelFractions.clone();
    }

    @Override
    public double[] saturatedChannelFractions() {
        return saturatedChannelFractions == null ? null : saturatedChannelFractions.clone();
    }

    @Override
    public double[] wavelengthsNm() {
        return wavelengthsNm == null ? null : wavelengthsNm.clone();
    }

    /** @return true when the image could be read */
    public boolean readable() {
        return readError == null;
    }

    /** @return planes unmixed with the given {@code planes} setting ("all" or "current") */
    public int planes(String planesSetting) {
        return "current".equals(planesSetting) ? 1 : Math.max(1, sizeZ) * Math.max(1, sizeT);
    }

    /** Facts for an image that could not be opened. */
    public static ImageFacts unreadable(String name, String entryId, String error) {
        return new ImageFacts(
                name, entryId, 0, 0, 0, List.of(), null, null, null, 0, null, 1, 1, false, null, List.of(), error, null,
                null, null);
    }

    /** @return a copy whose {@link #unmixedBy} is {@code why} */
    public ImageFacts withUnmixedBy(String why) {
        return new ImageFacts(
                name,
                entryId,
                width,
                height,
                nChannels,
                channelNames,
                wavelengthsNm,
                wavelengthSource,
                pixelType,
                bitDepth,
                pixelSizeUm,
                sizeZ,
                sizeT,
                rgb,
                saturatedFraction,
                saturatedChannels,
                readError,
                saturationSample,
                why,
                saturatedChannelFractions);
    }

    /**
     * What says this image is already unmixed: PerkinElmer inForm's {@code IsUnmixedComponent}
     * flag in the TIFF description, or this extension's own output (32-bit float channels ending
     * in {@code Residual}).
     *
     * @return the reason, or null
     */
    static String alreadyUnmixed(ImageServer<BufferedImage> server, List<String> names) {
        if (server.getPixelType().isFloatingPoint()
                && !names.isEmpty()
                && "Residual".equals(names.get(names.size() - 1))) {
            return "an unmixed image made by this extension (float channels ending in Residual)";
        }
        for (var uri : server.getURIs()) {
            if (!"file".equals(uri.getScheme())) {
                continue;
            }
            try {
                String d = TiffDescription.firstImageDescription(java.nio.file.Path.of(uri), 1 << 20);
                if (d != null && d.replaceAll("\\s", "").contains("<IsUnmixedComponent>True</IsUnmixedComponent>")) {
                    return "PerkinElmer inForm component data (IsUnmixedComponent=True in the TIFF description)";
                }
            } catch (java.io.IOException | RuntimeException e) {
                logger.debug("No TIFF description in {}: {}", uri, e.toString());
            }
        }
        return null;
    }

    /**
     * Reads the facts from an open server. Wavelengths come from the OME emission wavelengths
     * when the server is Bio-Formats and has them, else from channel names like "500 nm".
     *
     * @param measureSaturation also read full-resolution tiles to count pixels at the type maximum
     */
    public static ImageFacts read(
            String name, String entryId, ImageServer<BufferedImage> server, boolean measureSaturation) {
        try {
            List<String> names = server.getMetadata().getChannels().stream()
                    .map(ImageChannel::getName)
                    .collect(Collectors.toList());
            double[] wl = omeEmissionWavelengths(server);
            String wlSource = wl != null ? DetectorSpec.SOURCE_OME : null;
            if (wl == null) {
                wl = DetectorSpec.parseChannelNames(names);
                wlSource = wl != null ? DetectorSpec.SOURCE_CHANNEL_NAMES : null;
            }
            PixelCalibration cal = server.getPixelCalibration();
            Double px = cal.hasPixelSizeMicrons() ? cal.getAveragedPixelSizeMicrons() : null;
            PixelType type = server.getPixelType();
            Double satFraction = null;
            List<String> satChannels = List.of();
            double[] satPerChannel = null;
            String sampleText = null;
            if (measureSaturation && !server.isRGB() && !type.isFloatingPoint()) {
                Sample sample = sampleRegions(server);
                sampleText = sample.description();
                double max = type.getUpperBound().doubleValue();
                long hits = 0;
                long total = 0;
                long[] perChannel = new long[server.nChannels()];
                java.util.TreeSet<Integer> hitChannels = new java.util.TreeSet<>();
                for (RegionRequest rr : sample.requests()) {
                    BufferedImage img = server.readRegion(rr);
                    if (img == null) {
                        continue;
                    }
                    Saturation s = saturation(img, max);
                    long n = (long) img.getWidth() * img.getHeight();
                    hits += Math.round(s.fraction() * n);
                    total += n;
                    hitChannels.addAll(s.channels());
                    for (int c = 0; c < Math.min(perChannel.length, s.perChannel().length); c++) {
                        perChannel[c] += s.perChannel()[c];
                    }
                }
                satFraction = total == 0 ? 0.0 : hits / (double) total;
                satPerChannel = new double[perChannel.length];
                for (int c = 0; c < perChannel.length; c++) {
                    satPerChannel[c] = total == 0 ? 0.0 : perChannel[c] / (double) total;
                }
                List<String> sc = new ArrayList<>();
                for (int c : hitChannels) {
                    sc.add(c < names.size() ? names.get(c) : "channel " + (c + 1));
                }
                satChannels = sc;
            }
            return new ImageFacts(
                    name,
                    entryId,
                    server.getWidth(),
                    server.getHeight(),
                    server.nChannels(),
                    names,
                    wl,
                    wlSource,
                    type.name(),
                    type.getBitsPerPixel(),
                    px,
                    server.nZSlices(),
                    server.nTimepoints(),
                    server.isRGB(),
                    satFraction,
                    satChannels,
                    null,
                    sampleText,
                    alreadyUnmixed(server, names),
                    satPerChannel);
        } catch (Exception | LinkageError e) {
            logger.warn("Could not read image facts of {}: {}", name, e.toString());
            return unreadable(name, entryId, e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    /**
     * What the saturation check reads.
     *
     * @param requests regions to read
     * @param description for the run record, e.g. "level 2 (downsample 4), 1024 x 1024 pixels"
     */
    record Sample(List<RegionRequest> requests, String description) {}

    /**
     * Full-resolution pixels (plane 0): the whole image when it has at most {@link
     * #SAMPLE_MAX_PIXELS}, otherwise an evenly spread set of {@link #SAMPLE_TILE}-pixel level-0
     * tiles up to that many pixels. Never a reduced pyramid level: averaging there hides small
     * saturated spots.
     */
    static Sample sampleRegions(ImageServer<BufferedImage> server) {
        int level = 0;
        var lm = server.getMetadata().getLevel(level);
        double d = server.getDownsampleForResolution(level);
        String path = server.getPath();
        long pixels = (long) lm.getWidth() * lm.getHeight();
        String where = "level 0 (full resolution)";
        if (pixels <= SAMPLE_MAX_PIXELS) {
            return new Sample(
                    List.of(RegionRequest.createInstance(path, d, 0, 0, server.getWidth(), server.getHeight())),
                    String.format(java.util.Locale.ROOT, "%s, %d x %d pixels", where, lm.getWidth(), lm.getHeight()));
        }
        int across = Math.max(1, lm.getWidth() / SAMPLE_TILE);
        int down = Math.max(1, lm.getHeight() / SAMPLE_TILE);
        int n = (int)
                Math.min((long) across * down, Math.max(1, SAMPLE_MAX_PIXELS / ((long) SAMPLE_TILE * SAMPLE_TILE)));
        List<RegionRequest> requests = new ArrayList<>();
        int size = (int) Math.round(SAMPLE_TILE * d);
        for (int i = 0; i < n; i++) {
            // Every tile column is visited in turn; rows follow a golden-ratio sequence, so the
            // tiles spread over the whole level without a regular grid's blind stripes.
            int col = (int) ((long) i * across / n);
            int row = (int) Math.floor(((i * 0.6180339887498949) % 1.0) * down);
            int tx = col * size;
            int ty = row * size;
            requests.add(RegionRequest.createInstance(
                    path, d, tx, ty, Math.min(size, server.getWidth() - tx), Math.min(size, server.getHeight() - ty)));
        }
        return new Sample(
                requests,
                String.format(
                        java.util.Locale.ROOT,
                        "%s, %d tiles of %d x %d pixels (%.1f of %.1f M pixels)",
                        where,
                        requests.size(),
                        SAMPLE_TILE,
                        SAMPLE_TILE,
                        requests.size() * (double) SAMPLE_TILE * SAMPLE_TILE / 1e6,
                        pixels / 1e6));
    }

    /**
     * @param fraction pixels with any channel at {@code max}, over all pixels
     * @param channels indices of channels with any pixel at {@code max}
     * @param perChannel pixels at {@code max}, per channel
     */
    record Saturation(double fraction, List<Integer> channels, long[] perChannel) {}

    /** Counts pixels with any band at {@code max}. */
    static Saturation saturation(BufferedImage img, double max) {
        WritableRaster r = img.getRaster();
        int w = r.getWidth();
        int h = r.getHeight();
        int bands = r.getNumBands();
        boolean[] pixelHit = new boolean[w * h];
        boolean[] bandHit = new boolean[bands];
        long[] perBand = new long[bands];
        double[] row = new double[w];
        for (int b = 0; b < bands; b++) {
            for (int y = 0; y < h; y++) {
                r.getSamples(0, y, w, 1, b, row);
                for (int x = 0; x < w; x++) {
                    if (row[x] >= max) {
                        pixelHit[y * w + x] = true;
                        bandHit[b] = true;
                        perBand[b]++;
                    }
                }
            }
        }
        int n = 0;
        for (boolean p : pixelHit) {
            if (p) {
                n++;
            }
        }
        List<Integer> channels = new ArrayList<>();
        for (int b = 0; b < bands; b++) {
            if (bandHit[b]) {
                channels.add(b);
            }
        }
        return new Saturation(w * h == 0 ? 0 : n / (double) (w * h), channels, perBand);
    }

    /**
     * OME {@code EmissionWavelength} per channel from a Bio-Formats server, read by reflection so
     * this extension needs no compile-time Bio-Formats dependency.
     *
     * @return nm per channel, or null when the server is not Bio-Formats or any channel lacks one
     */
    static double[] omeEmissionWavelengths(ImageServer<?> server) {
        try {
            Method getStore = server.getClass().getMethod("getMetadataStore");
            Method getSeries = server.getClass().getMethod("getSeries");
            Object store = getStore.invoke(server);
            int series = ((Number) getSeries.invoke(server)).intValue();
            if (store == null) {
                return null;
            }
            ClassLoader cl = store.getClass().getClassLoader();
            Class<?> unitClass = Class.forName("ome.units.unit.Unit", true, cl);
            Object nanometer = Class.forName("ome.units.UNITS", true, cl)
                    .getField("NANOMETER")
                    .get(null);
            Method emission = store.getClass().getMethod("getChannelEmissionWavelength", int.class, int.class);
            int n = server.nChannels();
            double[] out = new double[n];
            for (int c = 0; c < n; c++) {
                Object length = emission.invoke(store, series, c);
                if (length == null) {
                    return null;
                }
                Number v =
                        (Number) length.getClass().getMethod("value", unitClass).invoke(length, nanometer);
                if (v == null || !(v.doubleValue() > 0)) {
                    return null;
                }
                out[c] = v.doubleValue();
            }
            return out;
        } catch (NoSuchMethodException e) {
            return null; // not a Bio-Formats server
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            logger.debug("No OME emission wavelengths: {}", e.toString());
            return null;
        }
    }
}
