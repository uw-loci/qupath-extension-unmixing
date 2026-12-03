/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.ui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Finds emission curves that are cut off inside the detector's range: a curve whose first (or
 * last) point is still a sizable fraction of its peak is missing part of the dye's light, so the
 * reference made from it is too.
 */
final class CurveEnds {

    /** An end above this fraction of the peak counts as cut off. */
    static final double CUT_FRACTION = 0.10;

    private CurveEnds() {}

    /**
     * @param csv a {@code wavelength_nm,relative_emission} file
     * @param detectorMinNm shortest detector channel center
     * @param detectorMaxNm longest detector channel center
     * @return a one-sentence warning, or null when neither end is cut off inside the detector
     */
    static String warning(String name, Path csv, double detectorMinNm, double detectorMaxNm) throws IOException {
        List<double[]> points = new ArrayList<>();
        for (String line : Files.readAllLines(csv, StandardCharsets.UTF_8)) {
            String[] f = line.split(",");
            if (f.length < 2) {
                continue;
            }
            try {
                points.add(new double[] {Double.parseDouble(f[0].strip()), Double.parseDouble(f[1].strip())});
            } catch (NumberFormatException e) {
                // header line
            }
        }
        if (points.size() < 2) {
            return null;
        }
        double peak = 0;
        for (double[] p : points) {
            peak = Math.max(peak, p[1]);
        }
        if (!(peak > 0)) {
            return null;
        }
        double[] first = points.get(0);
        double[] last = points.get(points.size() - 1);
        List<String> cuts = new ArrayList<>();
        if (first[1] / peak > CUT_FRACTION && first[0] > detectorMinNm) {
            cuts.add(String.format(
                    Locale.ROOT, "starts at %.0f nm at %.0f %% of its peak", first[0], 100 * first[1] / peak));
        }
        if (last[1] / peak > CUT_FRACTION && last[0] < detectorMaxNm) {
            cuts.add(String.format(
                    Locale.ROOT, "ends at %.0f nm at %.0f %% of its peak", last[0], 100 * last[1] / peak));
        }
        if (cuts.isEmpty()) {
            return null;
        }
        return "[WARNING] The " + name + " curve " + String.join(" and ", cuts)
                + ", inside the detector's range: the reference misses the dye's light beyond that point. "
                + "Measure this dye on your sample, or use a complete curve.";
    }
}
