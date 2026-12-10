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

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apposed.appose.NDArray;
import org.apposed.appose.Service.Task;
import qupath.ext.unmixing.service.ApposeArrays;
import qupath.ext.unmixing.service.ApposeUnmixingService;

/** Runs {@code unmix_tile.py} on the next free Python process. */
public final class PoolTileUnmixer implements TileUnmixer {

    private final ApposeUnmixingService service;
    private final double[][] basis;
    private final UnmixingSettings settings;

    /**
     * @param service the started service
     * @param basis reference spectra as stored, {@code [K][C]}
     * @param settings normalization, residual and unfit-pixel policy
     */
    public PoolTileUnmixer(ApposeUnmixingService service, double[][] basis, UnmixingSettings settings) {
        this.service = service;
        this.basis = basis;
        this.settings = settings;
    }

    @Override
    public Result unmix(float[] chw, int channels, int height, int width) throws IOException {
        int k = basis.length;
        NDArray image = null;
        NDArray out = null;
        NDArray refs = null;
        try {
            image = ApposeArrays.allocate(NDArray.DType.FLOAT32, channels, height, width);
            ApposeArrays.bytes(image).asFloatBuffer().put(chw);
            out = ApposeArrays.allocate(NDArray.DType.FLOAT32, k + 1, height, width);
            refs = ApposeArrays.float64Matrix(basis, k, channels);
            Map<String, Object> inputs = new LinkedHashMap<>();
            inputs.put("image", image);
            inputs.put("out", out);
            inputs.put("basis", refs);
            inputs.put("normalization", settings.normalization());
            inputs.put("residual", settings.pythonResidual());
            inputs.put("nan_policy", settings.nanPolicy());
            inputs.putAll(solverInputs(settings));
            Task task = service.runTask("unmix_tile", inputs);
            float[] flat = ApposeArrays.toFloats(out);
            int n = height * width;
            float[][] bands = new float[k + 1][n];
            for (int b = 0; b <= k; b++) {
                System.arraycopy(flat, b * n, bands[b], 0, n);
            }
            return new Result(bands, parseStats(String.valueOf(task.outputs.get("stats"))));
        } finally {
            ApposeArrays.closeQuietly(image, out, refs);
        }
    }

    /**
     * The solver inputs every task script reads ({@code solver_options} in {@code init_unmixing.py}).
     *
     * @return {@code solver_method}, and for Richardson-Lucy {@code rl_iterations} and {@code
     *     rl_tolerance}
     */
    public static Map<String, Object> solverInputs(UnmixingSettings settings) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("solver_method", settings.solver());
        if (settings.richardsonLucy()) {
            m.put("rl_iterations", settings.rlIterations());
            m.put("rl_tolerance", settings.rlTolerance());
        }
        return m;
    }

    static TileStats parseStats(String json) {
        JsonObject o = JsonParser.parseString(json).getAsJsonObject();
        return new TileStats(
                o.get("solved_pixels").getAsLong(),
                o.get("zero_pixels").getAsLong(),
                o.get("nan_pixels").getAsLong(),
                o.get("bvls_fallback").getAsLong(),
                o.get("sum_sq_res").getAsDouble(),
                o.get("sum_sq_x").getAsDouble(),
                o.has("solver") && !o.get("solver").isJsonNull()
                        ? o.get("solver").getAsString()
                        : null,
                parseGpu(o),
                parseRl(o));
    }

    /** The {@code "rl"} entry of a tile or region result; {@link RlCounts#NONE} for NNLS. */
    static RlCounts parseRl(JsonObject o) {
        if (!o.has("rl") || !o.get("rl").isJsonObject()) {
            return RlCounts.NONE;
        }
        JsonObject r = o.getAsJsonObject("rl");
        long gpuTiles = 0;
        long cpuTiles = 0;
        long checked = 0;
        double diff = Double.NaN;
        String note = null;
        if (r.has("gpu") && r.get("gpu").isJsonObject()) {
            JsonObject g = r.getAsJsonObject("gpu");
            boolean fellBack = g.has("fell_back") && g.get("fell_back").getAsBoolean();
            gpuTiles = fellBack ? 0 : 1;
            cpuTiles = fellBack ? 1 : 0;
            checked = g.has("checked") ? g.get("checked").getAsLong() : 0;
            diff = g.has("max_rel_diff") && !g.get("max_rel_diff").isJsonNull()
                    ? g.get("max_rel_diff").getAsDouble()
                    : Double.NaN;
            note = g.has("note") && !g.get("note").isJsonNull() ? g.get("note").getAsString() : null;
        }
        return new RlCounts(
                r.get("pixels").getAsLong(),
                r.get("iterations_sum").getAsLong(),
                r.get("iterations_max").getAsLong(),
                r.get("at_cap").getAsLong(),
                r.get("clipped_values").getAsLong(),
                r.get("clipped_reference_values").getAsLong(),
                gpuTiles,
                cpuTiles,
                checked,
                diff,
                note);
    }

    /** The tile's {@code "gpu"} entry; {@link GpuCheck#NONE} when the GPU solver was off. */
    static GpuCheck parseGpu(JsonObject o) {
        if (!o.has("gpu") || !o.get("gpu").isJsonObject()) {
            return GpuCheck.NONE;
        }
        JsonObject g = o.getAsJsonObject("gpu");
        boolean fellBack = g.has("fell_back") && g.get("fell_back").getAsBoolean();
        double diff = g.has("max_rel_diff") && !g.get("max_rel_diff").isJsonNull()
                ? g.get("max_rel_diff").getAsDouble()
                : Double.NaN;
        String note =
                g.has("note") && !g.get("note").isJsonNull() ? g.get("note").getAsString() : null;
        long checked = g.has("checked") ? g.get("checked").getAsLong() : 0;
        return new GpuCheck(fellBack ? 0 : 1, checked, diff, fellBack ? 1 : 0, note);
    }
}
