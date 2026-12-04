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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import qupath.ext.unmixing.spectra.ReferenceSet;

/**
 * The cone test: how far each reference is from every nonnegative mix of the other references.
 * Each reference is scaled to length 1 (L2), then fit with nonnegative least squares on the others;
 * the residual length is the component's distance (0 = some mix of the others reproduces it
 * exactly, 1 = it shares nothing with them).
 */
public final class Identifiability {

    /**
     * Below this distance a component's light cannot be told from a mix of the others by the pixel
     * values alone.
     */
    public static final double MATCHES_MIX_BELOW = 0.02;

    /** Below this distance a component is close to a mix of the others and trades light with it. */
    public static final double CLOSE_TO_MIX_BELOW = 0.25;

    /** Mix terms with a smaller weight are left out of {@link ComponentDistance#mixText()}. */
    static final double MIX_TERM_MIN = 0.05;

    /** At most this many terms are named in {@link ComponentDistance#mixText()}. */
    static final int MIX_TERMS_SHOWN = 4;

    private Identifiability() {}

    /**
     * One reference's term in the nearest mix of the others.
     *
     * @param name the other reference
     * @param weight its weight, with every reference scaled to length 1
     */
    public record MixTerm(String name, double weight) {}

    /**
     * One component's cone test.
     *
     * @param index row in the reference set
     * @param name display name
     * @param distance distance from the nearest nonnegative mix of the others, 0 to 1
     * @param mix that mix, largest weight first (terms with weight 0 left out)
     */
    public record ComponentDistance(int index, String name, double distance, List<MixTerm> mix) {

        /** @return "matches a mix", "close to a mix" or "separable" */
        public String verdict() {
            if (distance < MATCHES_MIX_BELOW) {
                return "matches a mix of the others";
            }
            return distance < CLOSE_TO_MIX_BELOW ? "close to a mix of the others" : "separable";
        }

        /** @return true when the distance is below {@link #MATCHES_MIX_BELOW} */
        public boolean matchesMix() {
            return distance < MATCHES_MIX_BELOW;
        }

        /** @return true when the distance is below {@link #CLOSE_TO_MIX_BELOW} */
        public boolean closeToMix() {
            return distance < CLOSE_TO_MIX_BELOW;
        }

        /** @return the mix as text, e.g. "0.61 DAPI + 0.59 PD-L1 + 0.30 FoxP3", or "nothing" */
        public String mixText() {
            List<String> parts = new ArrayList<>();
            for (MixTerm t : mix) {
                if (t.weight() < MIX_TERM_MIN || parts.size() == MIX_TERMS_SHOWN) {
                    break;
                }
                parts.add(String.format(Locale.ROOT, "%.2f %s", t.weight(), t.name()));
            }
            return parts.isEmpty() ? "nothing" : String.join(" + ", parts);
        }

        /** @return the distance with three decimals */
        public String distanceText() {
            return String.format(Locale.ROOT, "%.3f", distance);
        }
    }

    /**
     * Runs the cone test on a reference set.
     *
     * @return one entry per component, in row order; empty when the set has fewer than two
     *     components or an all-zero component
     */
    public static List<ComponentDistance> coneTest(ReferenceSet refs) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < refs.nComponents(); i++) {
            names.add(refs.displayName(i));
        }
        return coneTest(refs.values(), names);
    }

    /**
     * Runs the cone test.
     *
     * @param values {@code [K][C]} reference spectra as stored
     * @param names K display names
     * @return one entry per component, in row order; empty when K is below 2 or a row is all zero
     */
    public static List<ComponentDistance> coneTest(double[][] values, List<String> names) {
        int k = values.length;
        if (k < 2) {
            return List.of();
        }
        int c = values[0].length;
        double[][] unit = new double[k][];
        for (int i = 0; i < k; i++) {
            double norm = 0;
            for (double v : values[i]) {
                norm += v * v;
            }
            norm = Math.sqrt(norm);
            if (!(norm > 0)) {
                return List.of();
            }
            unit[i] = new double[c];
            for (int j = 0; j < c; j++) {
                unit[i][j] = values[i][j] / norm;
            }
        }
        List<ComponentDistance> out = new ArrayList<>();
        for (int target = 0; target < k; target++) {
            double[][] columns = new double[k - 1][];
            int[] which = new int[k - 1];
            for (int i = 0, n = 0; i < k; i++) {
                if (i != target) {
                    columns[n] = unit[i];
                    which[n++] = i;
                }
            }
            double[] w = nnls(columns, unit[target]);
            double[] r = unit[target].clone();
            for (int n = 0; n < columns.length; n++) {
                for (int j = 0; j < c; j++) {
                    r[j] -= w[n] * columns[n][j];
                }
            }
            double d = 0;
            for (double v : r) {
                d += v * v;
            }
            List<MixTerm> mix = new ArrayList<>();
            for (int n = 0; n < w.length; n++) {
                if (w[n] > 0) {
                    mix.add(new MixTerm(names.get(which[n]), w[n]));
                }
            }
            mix.sort(Comparator.comparingDouble(MixTerm::weight).reversed());
            out.add(new ComponentDistance(target, names.get(target), Math.min(1.0, Math.sqrt(d)), List.copyOf(mix)));
        }
        return out;
    }

    /**
     * Nonnegative least squares (Lawson and Hanson 1974, algorithm NNLS): the {@code w >= 0}
     * minimizing {@code || sum_n w[n] columns[n] - b ||}.
     *
     * @param columns N vectors of length C
     * @param b target, length C
     * @return N weights
     */
    static double[] nnls(double[][] columns, double[] b) {
        int n = columns.length;
        int c = b.length;
        double[] x = new double[n];
        boolean[] passive = new boolean[n];
        double tol = 1e-12;
        int maxIter = 30 * Math.max(1, n);
        for (int iter = 0; iter < maxIter; iter++) {
            double[] grad = gradient(columns, b, x);
            int best = -1;
            double bestValue = tol;
            for (int i = 0; i < n; i++) {
                if (!passive[i] && grad[i] > bestValue) {
                    bestValue = grad[i];
                    best = i;
                }
            }
            if (best < 0) {
                break;
            }
            passive[best] = true;
            while (true) {
                double[] z = leastSquares(columns, b, passive, c);
                boolean feasible = true;
                for (int i = 0; i < n; i++) {
                    if (passive[i] && z[i] <= tol) {
                        feasible = false;
                        break;
                    }
                }
                if (feasible) {
                    x = z;
                    break;
                }
                double alpha = Double.POSITIVE_INFINITY;
                for (int i = 0; i < n; i++) {
                    if (passive[i] && z[i] <= tol) {
                        double denom = x[i] - z[i];
                        if (denom > 0) {
                            alpha = Math.min(alpha, x[i] / denom);
                        }
                    }
                }
                if (!Double.isFinite(alpha)) {
                    alpha = 0;
                }
                for (int i = 0; i < n; i++) {
                    if (passive[i]) {
                        x[i] += alpha * (z[i] - x[i]);
                        if (x[i] <= tol) {
                            x[i] = 0;
                            passive[i] = false;
                        }
                    }
                }
                boolean any = false;
                for (boolean p : passive) {
                    any |= p;
                }
                if (!any) {
                    break;
                }
            }
        }
        return x;
    }

    /** @return {@code A^T (b - A x)} */
    private static double[] gradient(double[][] columns, double[] b, double[] x) {
        int c = b.length;
        double[] r = b.clone();
        for (int n = 0; n < columns.length; n++) {
            if (x[n] != 0) {
                for (int j = 0; j < c; j++) {
                    r[j] -= x[n] * columns[n][j];
                }
            }
        }
        double[] g = new double[columns.length];
        for (int n = 0; n < columns.length; n++) {
            double s = 0;
            for (int j = 0; j < c; j++) {
                s += columns[n][j] * r[j];
            }
            g[n] = s;
        }
        return g;
    }

    /**
     * Unconstrained least squares on the passive columns, by Householder QR with column checks;
     * columns that add nothing new (rank deficiency) get weight 0.
     *
     * @return N weights, 0 outside the passive set
     */
    private static double[] leastSquares(double[][] columns, double[] b, boolean[] passive, int c) {
        List<Integer> idx = new ArrayList<>();
        for (int i = 0; i < passive.length; i++) {
            if (passive[i]) {
                idx.add(i);
            }
        }
        int m = idx.size();
        double[][] a = new double[c][m];
        for (int col = 0; col < m; col++) {
            double[] v = columns[idx.get(col)];
            for (int j = 0; j < c; j++) {
                a[j][col] = v[j];
            }
        }
        double[] y = b.clone();
        int rank = 0;
        int[] pivotRow = new int[m];
        boolean[] used = new boolean[m];
        for (int col = 0; col < m && rank < c; col++) {
            double norm = 0;
            for (int j = rank; j < c; j++) {
                norm += a[j][col] * a[j][col];
            }
            norm = Math.sqrt(norm);
            if (norm < 1e-10) {
                continue; // dependent on earlier columns
            }
            double alpha = a[rank][col] > 0 ? -norm : norm;
            double[] v = new double[c];
            for (int j = rank; j < c; j++) {
                v[j] = a[j][col];
            }
            v[rank] -= alpha;
            double vv = 0;
            for (int j = rank; j < c; j++) {
                vv += v[j] * v[j];
            }
            if (vv > 0) {
                for (int cc = col; cc < m; cc++) {
                    double s = 0;
                    for (int j = rank; j < c; j++) {
                        s += v[j] * a[j][cc];
                    }
                    s = 2 * s / vv;
                    for (int j = rank; j < c; j++) {
                        a[j][cc] -= s * v[j];
                    }
                }
                double s = 0;
                for (int j = rank; j < c; j++) {
                    s += v[j] * y[j];
                }
                s = 2 * s / vv;
                for (int j = rank; j < c; j++) {
                    y[j] -= s * v[j];
                }
            }
            pivotRow[col] = rank;
            used[col] = true;
            rank++;
        }
        double[] z = new double[m];
        for (int col = m - 1; col >= 0; col--) {
            if (!used[col]) {
                continue;
            }
            int row = pivotRow[col];
            double s = y[row];
            for (int cc = col + 1; cc < m; cc++) {
                if (used[cc]) {
                    s -= a[row][cc] * z[cc];
                }
            }
            z[col] = s / a[row][col];
        }
        double[] out = new double[passive.length];
        for (int col = 0; col < m; col++) {
            out[idx.get(col)] = z[col];
        }
        return out;
    }
}
