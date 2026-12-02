/*
 * Copyright 2026 Mike Nelson and contributors.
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
        String readError) {

    private static final Logger logger = LoggerFactory.getLogger(ImageFacts.class);

    /** Longest side of the downsampled read used for the saturation check. */
    static final int SATURATION_SAMPLE_SIDE = 2048;

    public ImageFacts {
        channelNames = channelNames == null ? List.of() : List.copyOf(channelNames);
        saturatedChannels = saturatedChannels == null ? List.of() : List.copyOf(saturatedChannels);
        wavelengthsNm = wavelengthsNm == null ? null : wavelengthsNm.clone();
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
                name, entryId, 0, 0, 0, List.of(), null, null, null, 0, null, 1, 1, false, null, List.of(), error);
    }

    /**
     * Reads the facts from an open server. Wavelengths come from the OME emission wavelengths
     * when the server is Bio-Formats and has them, else from channel names like "500 nm".
     *
     * @param measureSaturation also read a downsampled copy to count pixels at the type maximum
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
            if (measureSaturation && !server.isRGB() && !type.isFloatingPoint()) {
                double downsample = Math.max(
                        1.0, Math.max(server.getWidth(), server.getHeight()) / (double) SATURATION_SAMPLE_SIDE);
                BufferedImage img = server.readRegion(RegionRequest.createInstance(
                        server.getPath(), downsample, 0, 0, server.getWidth(), server.getHeight()));
                Saturation s = saturation(img, type.getUpperBound().doubleValue());
                satFraction = s.fraction();
                List<String> sc = new ArrayList<>();
                for (int c : s.channels()) {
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
                    null);
        } catch (Exception | LinkageError e) {
            logger.warn("Could not read image facts of {}: {}", name, e.toString());
            return unreadable(name, entryId, e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    /**
     * @param fraction pixels with any channel at {@code max}, over all pixels
     * @param channels indices of channels with any pixel at {@code max}
     */
    record Saturation(double fraction, List<Integer> channels) {}

    /** Counts pixels with any band at {@code max}. */
    static Saturation saturation(BufferedImage img, double max) {
        WritableRaster r = img.getRaster();
        int w = r.getWidth();
        int h = r.getHeight();
        int bands = r.getNumBands();
        boolean[] pixelHit = new boolean[w * h];
        boolean[] bandHit = new boolean[bands];
        double[] row = new double[w];
        for (int b = 0; b < bands; b++) {
            for (int y = 0; y < h; y++) {
                r.getSamples(0, y, w, 1, b, row);
                for (int x = 0; x < w; x++) {
                    if (row[x] >= max) {
                        pixelHit[y * w + x] = true;
                        bandHit[b] = true;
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
        return new Saturation(w * h == 0 ? 0 : n / (double) (w * h), channels);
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
