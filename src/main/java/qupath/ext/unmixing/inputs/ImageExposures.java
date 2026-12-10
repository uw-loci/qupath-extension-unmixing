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

import java.lang.reflect.Method;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.lib.images.servers.ImageServer;

/**
 * The exposure time of each channel of an image, in milliseconds, and where it came from.
 *
 * @param ms one value per channel, or null when unknown
 * @param source where the values came from, or why they are unknown, for the log and run record
 */
public record ImageExposures(double[] ms, String source) {

    private static final Logger logger = LoggerFactory.getLogger(ImageExposures.class);

    /** Project entry metadata key holding exposures a person entered: ms per channel, comma separated. */
    public static final String KEY_METADATA = "unmixing.exposures_ms";

    /** Source labels. */
    public static final String SOURCE_OPTION = "script or dialog option";

    public static final String SOURCE_METADATA = "project entry metadata (" + KEY_METADATA + ")";
    public static final String SOURCE_IM3 = "file: .im3 SpectralBasisInfo Exposure records";
    public static final String SOURCE_OME = "file: OME Plane ExposureTime";

    public ImageExposures {
        ms = ms == null ? null : ms.clone();
    }

    /** @return exposures that are not known, with the reason */
    public static ImageExposures unknown(String why) {
        return new ImageExposures(null, "unknown: " + why);
    }

    /** @return true when every channel has a positive exposure */
    public boolean known() {
        return ms != null;
    }

    /** @return a copy of the values, or null when unknown */
    @Override
    public double[] ms() {
        return ms == null ? null : ms.clone();
    }

    /** @return true when the values are known and not all equal (channels acquired with separate exposures) */
    public boolean separate() {
        return ms != null && Arrays.stream(ms).distinct().count() > 1;
    }

    @Override
    public String toString() {
        return (ms == null ? "exposures unknown" : "exposures " + text() + " ms") + " (" + source + ")";
    }

    /** @return the values as text, e.g. {@code 3.24, 3.24, 6.86}; "unknown" when unknown */
    public String text() {
        return ms == null ? "unknown" : InputCorrection.join(ms);
    }

    /**
     * The image's exposures: the run option first, then the project entry's metadata (entered by a
     * person), then the file.
     *
     * @param option the {@code exposures} option: null or "file" (read them), "ignore" (unknown on
     *     purpose), or a list of milliseconds per channel
     * @param entryMetadata the project entry's metadata, or null
     * @throws IllegalArgumentException for a malformed list, or one with another channel count
     */
    public static ImageExposures resolve(ImageServer<?> server, Map<String, String> entryMetadata, Object option) {
        int channels = server.nChannels();
        if (isIgnore(option)) {
            return unknown("exposures: 'ignore' was given");
        }
        if (!isFile(option)) {
            return new ImageExposures(parseList(option, channels, "exposures"), SOURCE_OPTION);
        }
        String meta = entryMetadata == null ? null : entryMetadata.get(KEY_METADATA);
        if (meta != null && !meta.isBlank()) {
            try {
                return new ImageExposures(parseList(meta, channels, KEY_METADATA), SOURCE_METADATA);
            } catch (IllegalArgumentException e) {
                return unknown("the project entry's " + KEY_METADATA + " cannot be used: " + e.getMessage());
            }
        }
        return fromFile(server);
    }

    /** @return true for a null, empty or {@code "file"} option */
    public static boolean isFile(Object option) {
        return option == null
                || (option instanceof CharSequence cs
                        && (cs.toString().isBlank()
                                || "file".equalsIgnoreCase(cs.toString().strip())));
    }

    /** @return true for the {@code "ignore"} option */
    public static boolean isIgnore(Object option) {
        return option instanceof CharSequence cs
                && "ignore".equalsIgnoreCase(cs.toString().strip());
    }

    /** @return the exposures recorded in the image file: .im3 records, else OME plane exposure times */
    public static ImageExposures fromFile(ImageServer<?> server) {
        Path file = localFile(server);
        if (file != null
                && file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".im3")) {
            try {
                double[] ms = Im3Exposures.read(file);
                if (ms.length != server.nChannels()) {
                    return unknown(String.format(
                            Locale.ROOT,
                            "the .im3 file records %d exposures for %d channels",
                            ms.length,
                            server.nChannels()));
                }
                return new ImageExposures(ms, SOURCE_IM3);
            } catch (java.io.IOException e) {
                return unknown("the .im3 exposure records could not be read (" + e.getMessage() + ")");
            }
        }
        return omeExposures(server);
    }

    /** @return the local file behind a single-file server, or null */
    static Path localFile(ImageServer<?> server) {
        Collection<URI> uris = server.getURIs();
        if (uris.size() != 1) {
            return null;
        }
        URI uri = uris.iterator().next();
        if (!"file".equalsIgnoreCase(uri.getScheme())) {
            return null;
        }
        try {
            return Path.of(uri);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * OME {@code Plane ExposureTime} of each channel (z 0, t 0) from a Bio-Formats server, read by
     * reflection as {@code ImageFacts.omeEmissionWavelengths} reads wavelengths.
     */
    static ImageExposures omeExposures(ImageServer<?> server) {
        try {
            Method getStore = server.getClass().getMethod("getMetadataStore");
            Method getSeries = server.getClass().getMethod("getSeries");
            Object store = getStore.invoke(server);
            int series = ((Number) getSeries.invoke(server)).intValue();
            if (store == null) {
                return unknown("the file has no OME metadata");
            }
            ClassLoader cl = store.getClass().getClassLoader();
            Class<?> unitClass = Class.forName("ome.units.unit.Unit", true, cl);
            Object millisecond = Class.forName("ome.units.UNITS", true, cl)
                    .getField("MILLISECOND")
                    .get(null);
            Method planeCount = store.getClass().getMethod("getPlaneCount", int.class);
            Method theC = store.getClass().getMethod("getPlaneTheC", int.class, int.class);
            Method theZ = store.getClass().getMethod("getPlaneTheZ", int.class, int.class);
            Method theT = store.getClass().getMethod("getPlaneTheT", int.class, int.class);
            Method exposure = store.getClass().getMethod("getPlaneExposureTime", int.class, int.class);
            int n = server.nChannels();
            double[] out = new double[n];
            int planes = ((Number) planeCount.invoke(store, series)).intValue();
            for (int p = 0; p < planes; p++) {
                Integer c = index(theC.invoke(store, series, p));
                Integer z = index(theZ.invoke(store, series, p));
                Integer t = index(theT.invoke(store, series, p));
                if (c == null || c < 0 || c >= n || (z != null && z != 0) || (t != null && t != 0) || out[c] > 0) {
                    continue;
                }
                Object time = exposure.invoke(store, series, p);
                if (time == null) {
                    continue;
                }
                Number v =
                        (Number) time.getClass().getMethod("value", unitClass).invoke(time, millisecond);
                if (v != null && v.doubleValue() > 0 && Double.isFinite(v.doubleValue())) {
                    out[c] = v.doubleValue();
                }
            }
            List<Integer> missing = new ArrayList<>();
            for (int c = 0; c < n; c++) {
                if (!(out[c] > 0)) {
                    missing.add(c + 1);
                }
            }
            if (missing.size() == n) {
                return unknown("the file records no exposure times");
            }
            if (!missing.isEmpty()) {
                return unknown("the file records no exposure time for channel(s) " + missing);
            }
            return new ImageExposures(out, SOURCE_OME);
        } catch (NoSuchMethodException e) {
            return unknown("not read by Bio-Formats, so no exposure times in the file can be read");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            logger.debug("No OME exposure times: {}", e.toString());
            return unknown("the file's OME exposure times could not be read (" + e + ")");
        }
    }

    private static Integer index(Object nonNegativeInteger) throws ReflectiveOperationException {
        if (nonNegativeInteger == null) {
            return null;
        }
        if (nonNegativeInteger instanceof Number num) {
            return num.intValue();
        }
        Object v = nonNegativeInteger.getClass().getMethod("getValue").invoke(nonNegativeInteger);
        return v instanceof Number num ? num.intValue() : null;
    }

    /**
     * Parses a list of positive numbers, one per channel.
     *
     * @param value a collection of numbers or a comma-separated string
     * @param channels the image's channel count
     * @param what the option name, for messages
     * @throws IllegalArgumentException for a malformed list or another length
     */
    public static double[] parseList(Object value, int channels, String what) {
        double[] v = InputCorrection.numbers(value, what);
        if (v.length != channels) {
            throw new IllegalArgumentException(String.format(
                    Locale.ROOT, "%s has %d values but the image has %d channels", what, v.length, channels));
        }
        for (double d : v) {
            if (!(d > 0) || !Double.isFinite(d)) {
                throw new IllegalArgumentException(what + " must be positive milliseconds, not " + d);
            }
        }
        return v;
    }
}
