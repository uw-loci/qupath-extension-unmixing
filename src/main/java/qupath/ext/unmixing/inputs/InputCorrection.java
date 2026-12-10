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
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import qupath.ext.unmixing.analysis.RunFingerprint;
import qupath.ext.unmixing.analysis.TileUnmixer;
import qupath.ext.unmixing.run.RunRecord;
import qupath.ext.unmixing.spectra.ReferenceSet;
import qupath.lib.images.ImageData;

/**
 * What one image's pixels and the references go through before the fit: a per-channel offset
 * subtracted from the image, and the references rescaled from the exposures they were measured
 * at to the image's exposures.
 *
 * <p>Offset: every pixel that is not all zero has {@code offset[c]} subtracted in channel c. An
 * all-zero pixel is outside the region (the run sets those to 0) or has no data, and stays 0, so it
 * still unmixes to 0 without a fit. Values may become negative; the least-squares fit takes them as
 * they are.
 *
 * <p>Exposure: reference j in channel c becomes {@code value[j][c] * image[c] / reference[j][c]},
 * so the output stays in the image's counts. That needs every reference's exposure in every
 * channel and every image exposure; otherwise nothing is rescaled. When every factor is exactly 1
 * nothing is rescaled either, so equal exposures give the same numbers as no exposures at all.
 *
 * <p>Immutable; {@link #NONE} changes nothing.
 */
public final class InputCorrection {

    /** No offset, no rescaling. */
    public static final InputCorrection NONE = new InputCorrection(
            null,
            null,
            ImageExposures.unknown("not read"),
            null,
            null,
            "no exposures were compared",
            List.of(),
            null,
            List.of());

    private final double[] offset;
    private final String offsetSource;
    private final ImageExposures imageExposures;
    private final double[][] factors;
    private final double[][] references;
    private final String exposureNote;
    private final List<String> names;
    private final double[][] referenceExposures;
    private final List<String> exposureFree;

    private InputCorrection(
            double[] offset,
            String offsetSource,
            ImageExposures imageExposures,
            double[][] factors,
            double[][] references,
            String exposureNote,
            List<String> names,
            double[][] referenceExposures,
            List<String> exposureFree) {
        this.offset = offset;
        this.offsetSource = offsetSource;
        this.imageExposures = imageExposures;
        this.factors = factors;
        this.references = references;
        this.exposureNote = exposureNote;
        this.names = names;
        this.referenceExposures = referenceExposures;
        this.exposureFree = exposureFree;
    }

    /**
     * Decides what to do for one image.
     *
     * @param rawReferences K x C reference values as stored
     * @param referenceExposures K rows of C exposures in ms; a null row is a component whose
     *     exposures are unknown; null = all unknown
     * @param names component names, for notes
     * @param image the image's exposures
     * @param offset C values subtracted from the image, or null for none
     * @param offsetSource where the offset came from, for the record (null when there is none)
     */
    public static InputCorrection of(
            double[][] rawReferences,
            double[][] referenceExposures,
            List<String> names,
            ImageExposures image,
            double[] offset,
            String offsetSource) {
        return of(rawReferences, referenceExposures, null, names, image, offset, offsetSource);
    }

    /**
     * As {@link #of(double[][], double[][], List, ImageExposures, double[], String)}, with
     * exposure-free components (library curves: signal per unit time, no absolute unit). Such a
     * component counts as known and is multiplied by {@code image[c] / max(image)}, so it follows
     * the image's per-channel exposures, and equal image exposures leave it unchanged.
     *
     * @param exposureFree one flag per component, or null for none
     */
    public static InputCorrection of(
            double[][] rawReferences,
            double[][] referenceExposures,
            boolean[] exposureFree,
            List<String> names,
            ImageExposures image,
            double[] offset,
            String offsetSource) {
        int k = rawReferences.length;
        int c = rawReferences[0].length;
        if (offset != null && offset.length != c) {
            throw new IllegalArgumentException(String.format(
                    Locale.ROOT, "offset has %d values but the references have %d channels", offset.length, c));
        }
        double[] off = offset == null || allZero(offset) ? null : offset.clone();
        double[][] refExp = referenceExposures == null ? new double[k][] : referenceExposures;
        ImageExposures img = image == null ? ImageExposures.unknown("not read") : image;
        double[][] factors = null;
        String note;
        List<String> unknownRefs = new ArrayList<>();
        boolean[] free = exposureFree == null ? new boolean[k] : exposureFree.clone();
        List<String> freeNames = new ArrayList<>();
        for (int j = 0; j < k; j++) {
            if (free[j]) {
                freeNames.add(names.get(j));
            } else if (refExp[j] == null || refExp[j].length != c) {
                unknownRefs.add(names.get(j));
            }
        }
        if (img.known() && img.ms().length != c) {
            note = "not rescaled: the image has " + img.ms().length + " exposures for " + c + " reference channels";
        } else if (!img.known() && !unknownRefs.isEmpty()) {
            note = "not rescaled: the image's exposures are " + img.source() + "; the references for "
                    + listed(unknownRefs) + " have no recorded exposures";
        } else if (!img.known()) {
            note = "not rescaled: the image's exposures are " + img.source();
        } else if (!unknownRefs.isEmpty()) {
            note = "not rescaled: the references for " + listed(unknownRefs) + " have no recorded exposures";
        } else {
            double[] e = img.ms();
            double longest = Arrays.stream(e).max().orElse(1);
            double[][] f = new double[k][c];
            boolean allOne = true;
            for (int j = 0; j < k; j++) {
                for (int ch = 0; ch < c; ch++) {
                    f[j][ch] = free[j] ? e[ch] / longest : e[ch] / refExp[j][ch];
                    allOne &= f[j][ch] == 1.0;
                }
            }
            if (allOne) {
                note = "not rescaled: the references were measured at this image's exposures";
            } else {
                factors = f;
                note = "references rescaled to this image's exposures (" + img.source() + ")";
            }
        }
        if (!freeNames.isEmpty()) {
            note += "; exposure-free (library curves, scaled by the image's exposures alone): " + listed(freeNames);
        }
        double[][] refs = rawReferences;
        if (factors != null) {
            refs = new double[k][c];
            for (int j = 0; j < k; j++) {
                for (int ch = 0; ch < c; ch++) {
                    refs[j][ch] = rawReferences[j][ch] * factors[j][ch];
                }
            }
        }
        return new InputCorrection(
                off,
                off == null ? null : offsetSource,
                img,
                factors,
                refs,
                note,
                List.copyOf(names),
                copy(refExp),
                List.copyOf(freeNames));
    }

    /**
     * The correction for one open image, as a run, the Preview and scripts make it.
     *
     * @param entryMetadata the project entry's metadata (exposures a person entered), or null
     * @param exposuresOption the {@code exposures} option ("file", "ignore" or ms per channel)
     * @param offset the {@code offset} option, or null
     * @param offsetClass the {@code offsetClass} option, or empty
     * @throws IllegalArgumentException for options that do not fit the image, or no background
     *     annotation of {@code offsetClass}
     */
    public static InputCorrection forImage(
            ImageData<BufferedImage> imageData,
            Map<String, String> entryMetadata,
            String imageName,
            ReferenceSet refs,
            Object exposuresOption,
            double[] offset,
            String offsetClass)
            throws IOException {
        ImageExposures e = ImageExposures.resolve(imageData.getServer(), entryMetadata, exposuresOption);
        OffsetSpec.Resolved off = OffsetSpec.of(offset, offsetClass).resolve(imageData, imageName);
        List<String> names = new ArrayList<>();
        for (int i = 0; i < refs.nComponents(); i++) {
            names.add(refs.displayName(i));
        }
        return of(
                refs.values(),
                refs.componentExposuresMs(),
                refs.componentExposureFree(),
                names,
                e,
                off.values(),
                off.source());
    }

    /**
     * @return the references to give the solver: rescaled, or the raw values unchanged; null for
     *     {@link #NONE}, which has no references (use the set's values)
     */
    public double[][] references() {
        return copy(references);
    }

    /** @return the offset subtracted from the image, or null for none */
    public double[] offset() {
        return offset == null ? null : offset.clone();
    }

    /** @return true when the references were rescaled */
    public boolean rescaled() {
        return factors != null;
    }

    /** @return true when nothing is changed: no offset and no rescaling */
    public boolean identity() {
        return offset == null && factors == null;
    }

    /** @return the K x C rescaling factors, or null when not rescaled */
    public double[][] factors() {
        return copy(factors);
    }

    /** @return the image's exposures as used */
    public ImageExposures imageExposures() {
        return imageExposures;
    }

    /** @return what was done about exposures, and why */
    public String exposureNote() {
        return exposureNote;
    }

    /**
     * A solver that subtracts the offset from each tile, in place, before {@code unmixer} sees it.
     *
     * @return {@code unmixer} itself when there is no offset
     */
    public TileUnmixer wrap(TileUnmixer unmixer) {
        if (offset == null) {
            return unmixer;
        }
        double[] off = offset.clone();
        return (chw, channels, height, width) -> {
            subtractOffset(chw, channels, height * width, off);
            return unmixer.unmix(chw, channels, height, width);
        };
    }

    /**
     * The offset-subtracted image values, the seam every solver reads through: subtracts {@code
     * offset[c]} from channel c of every pixel that is not all zero, in place.
     *
     * @param chw {@code [channel][pixel]} flattened, C order
     * @param channels C
     * @param pixels pixels per channel
     * @param offset C values, or null to change nothing
     */
    public static void subtractOffset(float[] chw, int channels, int pixels, double[] offset) {
        if (offset == null) {
            return;
        }
        if (offset.length != channels || chw.length < (long) channels * pixels) {
            throw new IllegalArgumentException(String.format(
                    Locale.ROOT,
                    "offset has %d values for %d channels of %d pixels (%d values given)",
                    offset.length,
                    channels,
                    pixels,
                    chw.length));
        }
        for (int p = 0; p < pixels; p++) {
            boolean zero = true;
            for (int b = 0; b < channels && zero; b++) {
                zero = chw[b * pixels + p] == 0f;
            }
            if (!zero) {
                for (int b = 0; b < channels; b++) {
                    chw[b * pixels + p] = (float) (chw[b * pixels + p] - offset[b]);
                }
            }
        }
    }

    /** As {@link #subtractOffset(float[], int, int, double[])}, on a float32 buffer (an Appose array). */
    public static void subtractOffset(ByteBuffer buffer, int channels, int pixels, double[] offset) {
        if (offset == null) {
            return;
        }
        FloatBuffer f = buffer.duplicate().order(ByteOrder.nativeOrder()).asFloatBuffer();
        float[] chw = new float[channels * pixels];
        f.get(0, chw);
        subtractOffset(chw, channels, pixels, offset);
        f.put(0, chw);
    }

    /**
     * @param pixels N rows of C values (a pixel sample)
     * @return a copy with the offset subtracted from every row that is not all zero; the same
     *     array when there is no offset
     */
    public double[][] subtractOffset(double[][] pixels) {
        if (offset == null) {
            return pixels;
        }
        double[][] out = new double[pixels.length][];
        for (int i = 0; i < pixels.length; i++) {
            double[] row = pixels[i].clone();
            boolean zero = true;
            for (double v : row) {
                zero &= v == 0;
            }
            if (!zero) {
                for (int b = 0; b < row.length; b++) {
                    row[b] -= offset[b];
                }
            }
            out[i] = row;
        }
        return out;
    }

    /**
     * @return text appended to the fingerprint's settings part: empty when nothing changes (so an
     *     unchanged run keeps its fingerprint), else {@code offset=...} and {@code
     *     exposureScale=<SHA-256 of the factors, 12 digits>}
     */
    public String fingerprintText() {
        StringBuilder sb = new StringBuilder();
        if (offset != null) {
            sb.append(" offset=").append(join(offset).replace(" ", ""));
        }
        if (factors != null) {
            StringBuilder f = new StringBuilder();
            for (double[] row : factors) {
                for (double v : row) {
                    f.append(Double.toString(v)).append(',');
                }
                f.append(';');
            }
            sb.append(" exposureScale=").append(RunFingerprint.sha256(f.toString()), 0, 12);
        }
        return sb.toString();
    }

    /** @return one line per fact, for the run log */
    public List<String> logLines() {
        List<String> out = new ArrayList<>();
        out.add("exposures " + (imageExposures.known() ? imageExposures.text() + " ms" : "unknown") + " ("
                + imageExposures.source() + "); " + exposureNote);
        if (factors != null) {
            out.add("rescaling factors (image / reference exposure): " + factorSummary());
        }
        out.add(offset == null ? "offset: none" : "offset " + join(offset) + " subtracted (" + offsetSource + ")");
        return out;
    }

    /** @return per component the range of its factors, e.g. {@code CD8 x0.0198-x1.86} */
    public String factorSummary() {
        if (factors == null) {
            return "none";
        }
        List<String> parts = new ArrayList<>();
        for (int j = 0; j < factors.length; j++) {
            double lo = Arrays.stream(factors[j]).min().orElse(1);
            double hi = Arrays.stream(factors[j]).max().orElse(1);
            String freeMark = exposureFree.contains(names.get(j)) ? " (exposure-free)" : "";
            parts.add(
                    (lo == hi ? names.get(j) + " x" + num(lo, 4) : names.get(j) + " x" + num(lo, 4) + "-x" + num(hi, 4))
                            + freeMark);
        }
        return String.join(", ", parts);
    }

    /** @return the image result's {@code inputs} entry */
    public RunRecord.Inputs toRecord() {
        RunRecord.Inputs r = new RunRecord.Inputs();
        r.exposuresMs = imageExposures.ms();
        r.exposureSource = imageExposures.source();
        r.exposureScaling = exposureNote;
        if (factors != null) {
            r.scaleFactors = new java.util.LinkedHashMap<>();
            for (int j = 0; j < factors.length; j++) {
                r.scaleFactors.put(names.get(j), factors[j].clone());
            }
        }
        r.offset = offset();
        r.offsetSource = offsetSource;
        r.exposureFree = exposureFree.isEmpty() ? null : exposureFree;
        return r;
    }

    /** @return values joined by ", " with up to 6 significant digits */
    public static String join(double[] v) {
        return Arrays.stream(v).mapToObj(d -> num(d, 6)).collect(Collectors.joining(", "));
    }

    /** @return {@code v} with up to {@code digits} significant digits, trailing zeros removed */
    public static String num(double v, int digits) {
        String s = new java.math.BigDecimal(v)
                .round(new java.math.MathContext(digits))
                .stripTrailingZeros()
                .toPlainString();
        return "-0".equals(s) ? "0" : s;
    }

    /** @return values joined by "," at full precision (an option's canonical text) */
    public static String joinExact(double[] v) {
        return Arrays.stream(v).mapToObj(Double::toString).collect(Collectors.joining(","));
    }

    /**
     * Parses numbers from a collection or a comma- or whitespace-separated string.
     *
     * @throws IllegalArgumentException for anything that is not a finite number
     */
    public static double[] numbers(Object value, String what) {
        List<Object> items = new ArrayList<>();
        if (value instanceof Collection<?> col) {
            items.addAll(col);
        } else if (value instanceof double[] d) {
            for (double x : d) {
                items.add(x);
            }
        } else if (value != null) {
            String s = value.toString().strip();
            if (s.startsWith("[") && s.endsWith("]")) {
                s = s.substring(1, s.length() - 1);
            }
            for (String part : s.split("[,\\s]+")) {
                if (!part.isBlank()) {
                    items.add(part);
                }
            }
        }
        if (items.isEmpty()) {
            throw new IllegalArgumentException(what + " must be a list of numbers, one per channel");
        }
        double[] out = new double[items.size()];
        for (int i = 0; i < out.length; i++) {
            Object o = items.get(i);
            try {
                out[i] = o instanceof Number n
                        ? n.doubleValue()
                        : Double.parseDouble(o.toString().strip());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(what + " must hold only numbers, not " + o);
            }
            if (!Double.isFinite(out[i])) {
                throw new IllegalArgumentException(what + " must hold only finite numbers, not " + o);
            }
        }
        return out;
    }

    /** @return the K rows of reference exposures used to decide (null rows = unknown) */
    double[][] referenceExposures() {
        return copy(referenceExposures);
    }

    private static boolean allZero(double[] v) {
        for (double d : v) {
            if (d != 0) {
                return false;
            }
        }
        return true;
    }

    private static String listed(List<String> names) {
        return names.size() <= 4
                ? String.join(", ", names)
                : String.join(", ", names.subList(0, 4)) + " and " + (names.size() - 4) + " more";
    }

    private static double[][] copy(double[][] m) {
        if (m == null) {
            return null;
        }
        double[][] out = new double[m.length][];
        for (int i = 0; i < m.length; i++) {
            out[i] = m[i] == null ? null : m[i].clone();
        }
        return out;
    }
}
