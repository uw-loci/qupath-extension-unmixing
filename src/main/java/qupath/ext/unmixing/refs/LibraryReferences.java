/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.refs;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import qupath.ext.unmixing.spectra.DetectorSpec;
import qupath.ext.unmixing.spectra.ReferenceSet;
import qupath.ext.unmixing.spectra.SpectrumCache;

/**
 * References from emission curves (LUMIC's bundled curves, FPbase downloads, the user's CSV
 * files), sampled by LUMIC's {@code SpectralDetector} for a detector profile or channel centers.
 */
public final class LibraryReferences {

    /**
     * @param components one per curve, in curve order
     * @param centersNm channel centers of the detector
     * @param bandsNm channel band edges {@code [lower, upper]} per channel
     * @param detectorProvenance the detector as recorded in the set
     */
    public record Result(
            List<ReferenceDraft.Component> components,
            double[] centersNm,
            double[][] bandsNm,
            Map<String, Object> detectorProvenance) {}

    private LibraryReferences() {}

    /**
     * Samples the curves through the detector.
     *
     * @throws IllegalArgumentException for no curves
     */
    public static Result sample(ScriptRunner runner, List<SpectrumCache.Curve> curves, DetectorSpec detector)
            throws IOException {
        if (curves == null || curves.isEmpty()) {
            throw new IllegalArgumentException("Choose at least one curve.");
        }
        List<Map<String, Object>> keys = new ArrayList<>();
        for (SpectrumCache.Curve c : curves) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", c.key());
            m.put(
                    "dir",
                    c.directory() == null
                            ? null
                            : c.directory().toAbsolutePath().toString());
            keys.add(m);
        }
        Map<String, Object> det = new LinkedHashMap<>();
        if ("profile".equals(detector.kind())) {
            det.put("profile", detector.profileName());
        } else {
            det.put("centers", Arrays.stream(detector.centersNm()).boxed().toList());
        }
        Gson gson = new Gson();
        Map<String, Object> inputs = new LinkedHashMap<>();
        inputs.put("curves_json", gson.toJson(keys));
        inputs.put("detector_json", gson.toJson(det));
        JsonObject r = runner.run("library_references", inputs, null);

        JsonArray values = r.getAsJsonArray("values");
        JsonArray coverage = r.getAsJsonArray("coverage");
        JsonArray ranges = r.getAsJsonArray("curve_range_nm");
        List<ReferenceDraft.Component> out = new ArrayList<>();
        for (int i = 0; i < curves.size(); i++) {
            SpectrumCache.Curve c = curves.get(i);
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("source", c.source());
            p.putAll(c.provenance());
            p.put("curve_key", c.key());
            if (c.directory() != null) {
                p.put("cache_dir", c.directory().toAbsolutePath().toString());
            }
            p.put(
                    "curve_range_nm",
                    List.of(
                            ranges.get(i).getAsJsonArray().get(0).getAsDouble(),
                            ranges.get(i).getAsJsonArray().get(1).getAsDouble()));
            p.put("detector_coverage", coverage.get(i).getAsDouble());
            p.put(ReferenceSet.KEY_EXPOSURE_FREE, true);
            out.add(new ReferenceDraft.Component(
                    c.displayName(), doubles(values.get(i).getAsJsonArray()), p, ReferenceDraft.sourceLabel(p), true));
        }
        double[] centers = doubles(r.getAsJsonArray("centers"));
        double[] edges = doubles(r.getAsJsonArray("edges"));
        double[][] bands = new double[centers.length][];
        for (int i = 0; i < centers.length; i++) {
            bands[i] = new double[] {edges[i], edges[i + 1]};
        }
        return new Result(out, centers, bands, detector.toProvenance());
    }

    static double[] doubles(JsonArray a) {
        double[] d = new double[a.size()];
        for (int i = 0; i < d.length; i++) {
            d[i] = a.get(i).getAsDouble();
        }
        return d;
    }
}
