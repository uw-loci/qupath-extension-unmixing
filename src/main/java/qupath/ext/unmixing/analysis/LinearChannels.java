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

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import qupath.lib.images.servers.ColorTransforms;
import qupath.lib.images.servers.ImageChannel;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.servers.ImageServerMetadata;
import qupath.lib.images.servers.TransformedServerBuilder;

/**
 * Linear virtual channels: each component is a fixed weighted sum of the source channels (the
 * pseudo-inverse of the references), computed by QuPath's own channel transforms whenever the
 * image is shown. No file is written and the project entry holds only QuPath's own classes, so it
 * keeps working without this extension.
 *
 * <p>This is unconstrained least squares. Values can be negative, and they are not the default
 * solver's result, which keeps every abundance at 0 or above.
 */
public final class LinearChannels {

    /** {@link UnmixedEntry#KEY_KIND} of a linear entry. */
    public static final String VALUE_KIND = "Linear channels (unconstrained, no file)";

    /** Entry metadata: the weights, constant and channels, as JSON ({@link Weights#toJson}). */
    public static final String KEY_WEIGHTS = "Unmixing linear weights";

    /** Entry metadata: when the entry was made (UTC, ISO 8601). */
    public static final String KEY_MADE = "Unmixing linear made";

    /** Entry metadata: the comparison with the default solver on a sample ({@link Check#text}). */
    public static final String KEY_CHECK = "Unmixing linear check";

    /** Entry metadata: what the channels are ({@link #ABOUT}). */
    public static final String KEY_ABOUT = "Unmixing linear about";

    /** Default entry name. */
    public static final String DEFAULT_NAME = "{image} [linear, unconstrained: {refs}]";

    /** Added to every channel name, so the viewer's channel list says what the values are. */
    public static final String CHANNEL_SUFFIX = " (linear)";

    /** What the channels are, for the entry, the record, the log and the dialog. */
    public static final String ABOUT =
            "Linear, unconstrained unmixing (the pseudo-inverse of the references), computed by "
                    + "QuPath from the source image when shown; no file is written. Values can be negative, and they are not "
                    + "the default solver's result, which keeps every abundance at 0 or above.";

    /**
     * Smallest singular value of the normalized references, relative to the largest, below which
     * they are treated as linearly dependent. The singular values come from the eigenvalues of the
     * Gram matrix, which resolve about 1.5e-8 of the largest; 1e-7 sits above that.
     */
    static final double RANK_TOLERANCE = 1e-7;

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private LinearChannels() {}

    /**
     * The weights of one linear entry: component k = sum over c of {@code weights[k][c]} times
     * channel c, minus {@code constant[k]}.
     *
     * @param names component names, in reference order
     * @param channelNames the source channels the weights apply to, in image order
     * @param weights {@code [K][C]} pseudo-inverse of the normalized references
     * @param constant {@code [K]} the per-channel offsets carried through the weights
     *     ({@code weights . offsets}); 0 when there are none
     * @param offsets {@code [C]} per-channel offsets subtracted from the image first
     * @param normalization reference normalization, as for the default solver
     * @param conditionNumber largest over smallest singular value of the normalized references:
     *     how much the linear answer can magnify noise (1 is ideal)
     */
    public record Weights(
            List<String> names,
            List<String> channelNames,
            double[][] weights,
            double[] constant,
            double[] offsets,
            String normalization,
            double conditionNumber) {

        /** @return true when a constant term is carried */
        public boolean hasConstant() {
            for (double v : constant) {
                if (v != 0) {
                    return true;
                }
            }
            return false;
        }

        /** @return the components for one pixel ({@code [C]} source values) */
        public double[] apply(double[] pixel) {
            double[] out = new double[weights.length];
            for (int k = 0; k < weights.length; k++) {
                double s = 0;
                for (int c = 0; c < pixel.length; c++) {
                    s += weights[k][c] * pixel[c];
                }
                out[k] = s - constant[k];
            }
            return out;
        }

        /** @return the weights as JSON, for the entry's metadata and the run record */
        public String toJson() {
            return GSON.toJson(toMap());
        }

        /** @return the weights as a map, for the run record */
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("formula", "component[k] = sum_c weights[k][c] * channel[c] - constant[k]");
            m.put("components", names);
            m.put("channels", channelNames);
            m.put("normalization", normalization);
            m.put("weights", weights);
            m.put("constant", constant);
            m.put("offsets", offsets);
            m.put("conditionNumber", conditionNumber);
            return m;
        }
    }

    /**
     * Why linear channels cannot be made from these references, or null when they can.
     *
     * @param k components
     * @param c channels
     */
    public static String refusal(int k, int c) {
        if (k > c) {
            return String.format(
                    Locale.ROOT,
                    "Linear channels need at least as many channels as components: this set has %d components and "
                            + "the image %d channels. With more components than channels, many different mixes "
                            + "fit every pixel exactly, so a linear (pseudo-inverse) result would be one arbitrary "
                            + "choice among them. Use Run instead: it writes the unmixed image to a file with the "
                            + "default solver, which keeps abundances at 0 or above, and the data check says how "
                            + "far each component can be told apart.",
                    k,
                    c);
        }
        return null;
    }

    /**
     * Computes the weights.
     *
     * @param names component names
     * @param channelNames source channel names, in image order
     * @param basis {@code [K][C]} references as the solver receives them (before normalization;
     *     exposure scaling, when known, already applied)
     * @param normalization "none", "L1" or "L2" (LUMIC's normalize_components)
     * @param offsets {@code [C]} per-channel offsets to subtract from the image, or null for none
     * @throws IllegalArgumentException for K &gt; C, or references that are linearly dependent
     */
    public static Weights compute(
            List<String> names, List<String> channelNames, double[][] basis, String normalization, double[] offsets) {
        int k = basis.length;
        int c = k == 0 ? 0 : basis[0].length;
        if (k == 0) {
            throw new IllegalArgumentException("The reference set has no components.");
        }
        String why = refusal(k, c);
        if (why != null) {
            throw new IllegalArgumentException(why);
        }
        if (channelNames.size() != c) {
            throw new IllegalArgumentException(String.format(
                    Locale.ROOT, "The references have %d channels but the image has %d.", c, channelNames.size()));
        }
        double[] off = offsets == null ? new double[c] : offsets.clone();
        if (off.length != c) {
            throw new IllegalArgumentException(
                    String.format(Locale.ROOT, "%d offsets given for %d channels.", off.length, c));
        }
        double[][] s = normalize(basis, normalization);
        Inverse inv = pseudoInverse(s);
        if (inv.minSingular <= RANK_TOLERANCE * inv.maxSingular) {
            throw new IllegalArgumentException(String.format(
                    Locale.ROOT,
                    "The references are linearly dependent (one is a weighted sum of the others, or all zero), "
                            + "so no linear combination of channels can separate them. Smallest singular value "
                            + "%.3g of largest %.3g. Use Run, whose solver keeps abundances at 0 or above.",
                    inv.minSingular,
                    inv.maxSingular));
        }
        double[] constant = new double[k];
        for (int i = 0; i < k; i++) {
            for (int j = 0; j < c; j++) {
                constant[i] += inv.w[i][j] * off[j];
            }
        }
        return new Weights(
                List.copyOf(names),
                List.copyOf(channelNames),
                inv.w,
                constant,
                off,
                normalization,
                inv.maxSingular / inv.minSingular);
    }

    /**
     * Scales each reference row as LUMIC's {@code normalize_components} does; an all-zero row
     * stays zero.
     */
    static double[][] normalize(double[][] basis, String normalization) {
        double[][] out = new double[basis.length][];
        for (int k = 0; k < basis.length; k++) {
            double norm;
            switch (normalization == null ? "none" : normalization) {
                case "L1" -> norm = Arrays.stream(basis[k]).map(Math::abs).sum();
                case "L2" ->
                    norm = Math.sqrt(Arrays.stream(basis[k]).map(v -> v * v).sum());
                case "none", "" -> norm = 1;
                default -> throw new IllegalArgumentException("Unknown normalization " + normalization);
            }
            out[k] = new double[basis[k].length];
            if (norm != 0) {
                for (int c = 0; c < basis[k].length; c++) {
                    out[k][c] = basis[k][c] / norm;
                }
            }
        }
        return out;
    }

    /** Pseudo-inverse and singular-value range of a {@code [K][C]} matrix with K &lt;= C. */
    record Inverse(double[][] w, double minSingular, double maxSingular) {}

    /**
     * For S ({@code [K][C]}, K &lt;= C), returns W ({@code [K][C]}) with W S^T = I, so that
     * a = W x is the least-squares solution of x = S^T a. W = (S S^T)^-1 S, the inverse taken
     * through the eigenvectors of the Gram matrix (Jacobi rotations).
     */
    static Inverse pseudoInverse(double[][] s) {
        int k = s.length;
        int c = s[0].length;
        double[][] g = new double[k][k];
        for (int i = 0; i < k; i++) {
            for (int j = 0; j < k; j++) {
                double sum = 0;
                for (int m = 0; m < c; m++) {
                    sum += s[i][m] * s[j][m];
                }
                g[i][j] = sum;
            }
        }
        double[][] v = new double[k][k];
        double[] lambda = jacobiEigen(g, v);
        double max = 0;
        double min = Double.POSITIVE_INFINITY;
        for (double l : lambda) {
            double sv = Math.sqrt(Math.max(l, 0));
            max = Math.max(max, sv);
            min = Math.min(min, sv);
        }
        double[][] w = new double[k][c];
        if (min > RANK_TOLERANCE * max) {
            // G^-1 = V diag(1/lambda) V^T; W = G^-1 S
            double[][] ginv = new double[k][k];
            for (int i = 0; i < k; i++) {
                for (int j = 0; j < k; j++) {
                    double sum = 0;
                    for (int e = 0; e < k; e++) {
                        sum += v[i][e] * v[j][e] / lambda[e];
                    }
                    ginv[i][j] = sum;
                }
            }
            for (int i = 0; i < k; i++) {
                for (int m = 0; m < c; m++) {
                    double sum = 0;
                    for (int j = 0; j < k; j++) {
                        sum += ginv[i][j] * s[j][m];
                    }
                    w[i][m] = sum;
                }
            }
        }
        return new Inverse(w, min, max);
    }

    /**
     * Eigen-decomposition of a symmetric matrix by cyclic Jacobi rotations.
     *
     * @param a symmetric {@code [n][n]}; overwritten
     * @param v receives the eigenvectors as columns
     * @return the eigenvalues
     */
    static double[] jacobiEigen(double[][] a, double[][] v) {
        int n = a.length;
        for (int i = 0; i < n; i++) {
            Arrays.fill(v[i], 0);
            v[i][i] = 1;
        }
        for (int sweep = 0; sweep < 100; sweep++) {
            double off = 0;
            double diag = 0;
            for (int i = 0; i < n; i++) {
                diag += a[i][i] * a[i][i];
                for (int j = i + 1; j < n; j++) {
                    off += a[i][j] * a[i][j];
                }
            }
            if (off <= 1e-30 * diag || off == 0) {
                break;
            }
            for (int p = 0; p < n; p++) {
                for (int q = p + 1; q < n; q++) {
                    if (a[p][q] == 0) {
                        continue;
                    }
                    double theta = (a[q][q] - a[p][p]) / (2 * a[p][q]);
                    double t = Math.signum(theta) / (Math.abs(theta) + Math.sqrt(theta * theta + 1));
                    if (theta == 0) {
                        t = 1;
                    }
                    double cs = 1 / Math.sqrt(t * t + 1);
                    double sn = t * cs;
                    for (int r = 0; r < n; r++) {
                        double arp = a[r][p];
                        double arq = a[r][q];
                        a[r][p] = cs * arp - sn * arq;
                        a[r][q] = sn * arp + cs * arq;
                    }
                    for (int r = 0; r < n; r++) {
                        double apr = a[p][r];
                        double aqr = a[q][r];
                        a[p][r] = cs * apr - sn * aqr;
                        a[q][r] = sn * apr + cs * aqr;
                    }
                    for (int r = 0; r < n; r++) {
                        double vrp = v[r][p];
                        double vrq = v[r][q];
                        v[r][p] = cs * vrp - sn * vrq;
                        v[r][q] = sn * vrp + cs * vrq;
                    }
                }
            }
        }
        double[] out = new double[n];
        for (int i = 0; i < n; i++) {
            out[i] = a[i][i];
        }
        return out;
    }

    /**
     * Builds the virtual image from QuPath's own transforms only: one linear-combination channel
     * per component, then (when there are offsets) the constant subtracted from those float
     * channels. Channel names get {@link #CHANNEL_SUFFIX}; colors follow source channels of the
     * same name, as in the file output.
     *
     * @param source the spectral image
     * @param w the weights
     * @param name the image name in the metadata
     */
    public static ImageServer<BufferedImage> buildServer(ImageServer<BufferedImage> source, Weights w, String name) {
        List<ColorTransforms.ColorTransform> transforms = new ArrayList<>();
        for (double[] row : w.weights()) {
            List<Double> coefficients = new ArrayList<>(row.length);
            for (double v : row) {
                coefficients.add(v);
            }
            transforms.add(ColorTransforms.createLinearCombinationChannelTransform(coefficients));
        }
        TransformedServerBuilder builder = new TransformedServerBuilder(source).applyColorTransforms(transforms);
        if (w.hasConstant()) {
            // The linear channels are 32-bit float, so subtracting here neither clips nor rounds.
            builder = builder.subtractOffset(w.constant());
        }
        ImageServer<BufferedImage> server = builder.build();
        List<String> labeled = new ArrayList<>();
        for (String n : w.names()) {
            labeled.add(n + CHANNEL_SUFFIX);
        }
        List<ImageChannel> channels = new ArrayList<>();
        List<ImageChannel> colored = UnmixedImageServer.outputChannels(
                w.names(), false, source.getMetadata().getChannels());
        for (int i = 0; i < labeled.size(); i++) {
            channels.add(ImageChannel.getInstance(labeled.get(i), colored.get(i).getColor()));
        }
        server.setMetadata(new ImageServerMetadata.Builder(server.getMetadata())
                .channels(channels)
                .name(name)
                .build());
        return server;
    }

    /**
     * How the linear channels compare with the default solver's result on a pixel sample.
     *
     * @param names component names
     * @param pixels pixels compared
     * @param sample how they were chosen
     * @param negativeFraction per component, fraction of pixels where the linear value is below 0
     * @param pearson per component, Pearson r between the linear and the solver's values; null when
     *     either is constant over the sample
     * @param anyNegativeFraction fraction of pixels with at least one negative component
     * @param solver the solver compared with, as it named itself
     */
    public record Check(
            List<String> names,
            int pixels,
            String sample,
            double[] negativeFraction,
            List<Double> pearson,
            double anyNegativeFraction,
            String solver) {

        /** @return one paragraph for the log, the entry and the dialog */
        public String text() {
            List<String> neg = new ArrayList<>();
            List<String> r = new ArrayList<>();
            for (int i = 0; i < names.size(); i++) {
                neg.add(String.format(Locale.ROOT, "%s %.1f %%", names.get(i), 100 * negativeFraction[i]));
                Double p = pearson.get(i);
                r.add(
                        p == null
                                ? names.get(i) + " n/a (constant in the sample)"
                                : String.format(Locale.ROOT, "%s %.4f", names.get(i), p));
            }
            return String.format(
                    Locale.ROOT,
                    "Compared on %d sampled pixels with the default solver (%s): negative values %s (%.1f %% of "
                            + "pixels have at least one); Pearson r with the default solver's result %s.",
                    pixels,
                    solver == null ? "solver not reported" : solver,
                    String.join(", ", neg),
                    100 * anyNegativeFraction,
                    String.join(", ", r));
        }

        /** @return the check as a map, for the run record */
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("pixels", pixels);
            m.put("sample", sample);
            m.put("solver", solver);
            Map<String, Object> neg = new LinkedHashMap<>();
            Map<String, Object> r = new LinkedHashMap<>();
            for (int i = 0; i < names.size(); i++) {
                neg.put(names.get(i), negativeFraction[i]);
                r.put(names.get(i), pearson.get(i));
            }
            m.put("negativeFraction", neg);
            m.put("anyNegativeFraction", anyNegativeFraction);
            m.put("pearsonWithSolver", r);
            return m;
        }
    }

    /**
     * Compares the linear channels with the solver's result.
     *
     * @param w the weights
     * @param pixels {@code [N][C]} source values
     * @param exact {@code [N][K]} the solver's abundances for the same pixels
     * @param sample how the pixels were chosen
     * @param solver the solver's name
     */
    public static Check compare(Weights w, double[][] pixels, double[][] exact, String sample, String solver) {
        int k = w.names().size();
        int n = pixels.length;
        double[][] lin = new double[n][];
        long anyNeg = 0;
        long[] neg = new long[k];
        for (int p = 0; p < n; p++) {
            lin[p] = w.apply(pixels[p]);
            boolean any = false;
            for (int i = 0; i < k; i++) {
                if (lin[p][i] < 0) {
                    neg[i]++;
                    any = true;
                }
            }
            if (any) {
                anyNeg++;
            }
        }
        double[] negFrac = new double[k];
        List<Double> r = new ArrayList<>();
        for (int i = 0; i < k; i++) {
            negFrac[i] = n == 0 ? Double.NaN : (double) neg[i] / n;
            double[] a = new double[n];
            double[] b = new double[n];
            for (int p = 0; p < n; p++) {
                a[p] = lin[p][i];
                b[p] = exact[p][i];
            }
            r.add(pearson(a, b));
        }
        return new Check(
                w.names(),
                n,
                sample,
                negFrac,
                java.util.Collections.unmodifiableList(r),
                n == 0 ? Double.NaN : (double) anyNeg / n,
                solver);
    }

    /** @return Pearson r, or null when either side is constant or there are fewer than two values */
    static Double pearson(double[] a, double[] b) {
        int n = a.length;
        if (n < 2) {
            return null;
        }
        double ma = 0;
        double mb = 0;
        for (int i = 0; i < n; i++) {
            ma += a[i];
            mb += b[i];
        }
        ma /= n;
        mb /= n;
        double sab = 0;
        double saa = 0;
        double sbb = 0;
        for (int i = 0; i < n; i++) {
            double da = a[i] - ma;
            double db = b[i] - mb;
            sab += da * db;
            saa += da * da;
            sbb += db * db;
        }
        if (!(saa > 0 && sbb > 0)) {
            return null;
        }
        return sab / Math.sqrt(saa * sbb);
    }
}
