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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.awt.image.BufferedImage;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apposed.appose.NDArray;
import org.junit.jupiter.api.Test;
import qupath.ext.unmixing.service.ApposeArrays;
import qupath.lib.images.ImageData;
import qupath.lib.objects.PathObject;
import qupath.lib.objects.PathObjects;
import qupath.lib.objects.classes.PathClass;
import qupath.lib.regions.ImagePlane;
import qupath.lib.roi.ROIs;

class AnnotationReferencesTest {

    static final int[] A = {100, 200, 300, 400};
    static final int[] B = {50, 60, 70, 80};

    /** Left half spectrum A, right half B; pixel (5, 5) saturated in channel 2. */
    static ImageData<BufferedImage> image() {
        SyntheticServer s = new SyntheticServer(100, 40, List.of("500 nm", "520 nm", "540 nm", "560 nm"), (x, y, c) -> {
            if (x == 5 && y == 5 && c == 2) {
                return 65535;
            }
            return x < 50 ? A[c] : B[c];
        });
        return new ImageData<>(s);
    }

    /** region_spectrum.py's arithmetic in Java, over the real arrays the builder sends. */
    static final class FakeRegionRunner implements ScriptRunner {
        final List<Map<String, Object>> calls = new ArrayList<>();

        @Override
        public JsonObject run(String script, Map<String, Object> inputs, java.util.function.BiConsumer<Long, Long> p) {
            assertEquals("region_spectrum", script);
            calls.add(new LinkedHashMap<>(inputs));
            NDArray image = (NDArray) inputs.get("image");
            NDArray mask = (NDArray) inputs.get("mask");
            int[] shape = ApposeArrays.shape(image);
            int c = shape[0];
            int hw = shape[1] * shape[2];
            FloatBuffer f = ApposeArrays.bytes(image).asFloatBuffer();
            byte[] m = ApposeArrays.toBytes(mask);
            double max = (Double) inputs.get("type_max");
            boolean skip = (Boolean) inputs.get("skip_saturated");
            double[] sum = new double[c];
            double[] sq = new double[c];
            long n = 0;
            long sat = 0;
            for (int i = 0; i < hw; i++) {
                if (m[i] == 0) {
                    continue;
                }
                boolean s = false;
                for (int ch = 0; ch < c; ch++) {
                    s |= max > 0 && f.get(ch * hw + i) >= max;
                }
                sat += s ? 1 : 0;
                if (s && skip) {
                    continue;
                }
                n++;
                for (int ch = 0; ch < c; ch++) {
                    double v = f.get(ch * hw + i);
                    sum[ch] += v;
                    sq[ch] += v * v;
                }
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("n", n);
            r.put("sum", sum);
            r.put("sum_sq", sq);
            r.put("saturated", sat);
            r.put("excluded_dim", 0);
            return new Gson().toJsonTree(r).getAsJsonObject();
        }
    }

    static PathObject rect(double x, double y, double w, double h, String cls, String name) {
        PathObject p = PathObjects.createAnnotationObject(
                ROIs.createRectangleROI(x, y, w, h, ImagePlane.getDefaultPlane()),
                cls == null ? null : PathClass.fromString(cls));
        p.setName(name);
        return p;
    }

    @Test
    void oneComponentPerClassPoolsItsAnnotations() throws Exception {
        var runner = new FakeRegionRunner();
        PathObject a1 = rect(10, 10, 10, 10, "Dye", null);
        PathObject a2 = rect(30, 20, 10, 5, "Dye", null);
        PathObject b1 = rect(60, 10, 20, 20, "Background", null);
        var r = AnnotationReferences.measure(
                runner, image(), "img", "7", List.of(a1, a2, b1), AnnotationReferences.Options.defaults(), null, null);
        assertEquals(3, runner.calls.size(), "one task per annotation");
        assertEquals(
                List.of("Dye", "Background"),
                r.components().stream().map(ReferenceDraft.Component::name).toList());
        assertArrayEquals(
                new double[] {100, 200, 300, 400}, r.components().get(0).values(), 1e-12);
        assertArrayEquals(new double[] {50, 60, 70, 80}, r.components().get(1).values(), 1e-12);
        Map<String, Object> p = r.components().get(0).provenance();
        assertEquals(150L, p.get("pixels"));
        assertEquals(2, ((List<?>) p.get("annotation_ids")).size());
        assertEquals("Dye", p.get("classification"));
        assertArrayEquals(new double[] {500, 520, 540, 560}, r.wavelengthsNm(), 0);
        assertEquals("channel_names", r.detectorProvenance().get("source"));
        assertEquals("img", r.imageProvenance().get("name"));
    }

    @Test
    void pooledStdIsThePopulationStdOverAllPixels() throws Exception {
        PathObject left = rect(40, 0, 10, 10, "Mix", null);
        PathObject right = rect(50, 0, 10, 10, "Mix", null);
        var r = AnnotationReferences.measure(
                new FakeRegionRunner(),
                image(),
                "img",
                null,
                List.of(left, right),
                AnnotationReferences.Options.defaults(),
                null,
                null);
        @SuppressWarnings("unchecked")
        List<Double> std = (List<Double>) r.components().get(0).provenance().get("std");
        for (int c = 0; c < 4; c++) {
            assertEquals(Math.abs(A[c] - B[c]) / 2.0, std.get(c), 1e-9, "channel " + c);
            assertEquals((A[c] + B[c]) / 2.0, r.components().get(0).values()[c], 1e-9);
        }
    }

    @Test
    void saturatedPixelsAreLeftOutAndCounted() throws Exception {
        PathObject a = rect(0, 0, 10, 10, null, "Spot");
        var r = AnnotationReferences.measure(
                new FakeRegionRunner(),
                image(),
                "img",
                null,
                List.of(a),
                AnnotationReferences.Options.defaults(),
                null,
                null);
        var p = r.components().get(0).provenance();
        assertEquals(99L, p.get("pixels"));
        assertEquals(1L, p.get("saturated_pixels"));
        assertArrayEquals(
                new double[] {100, 200, 300, 400}, r.components().get(0).values(), 1e-12);
    }

    @Test
    void perAnnotationNamesAreFilledInAndMadeUnique() throws Exception {
        List<PathObject> list = List.of(
                rect(0, 20, 5, 5, null, null),
                rect(10, 20, 5, 5, null, "GFP"),
                rect(20, 20, 5, 5, null, "gfp"),
                rect(30, 20, 5, 5, null, "Residual"));
        var r = AnnotationReferences.measure(
                new FakeRegionRunner(),
                image(),
                "img",
                null,
                list,
                AnnotationReferences.Options.defaults(),
                null,
                null);
        assertEquals(
                List.of("Annotation 1", "GFP", "gfp 2", "Residual 2"),
                r.components().stream().map(ReferenceDraft.Component::name).toList());
    }

    @Test
    void classGroupingNeedsAClassOnEveryAnnotation() {
        var e = assertThrows(
                IllegalArgumentException.class,
                () -> AnnotationReferences.measure(
                        new FakeRegionRunner(),
                        image(),
                        "img",
                        null,
                        List.of(rect(0, 0, 5, 5, "A", null), rect(10, 0, 5, 5, null, null)),
                        new AnnotationReferences.Options("class", false, true),
                        null,
                        null));
        assertTrue(e.getMessage().contains("class on every annotation"), e.getMessage());
        assertThrows(
                IllegalArgumentException.class,
                () -> AnnotationReferences.measure(
                        new FakeRegionRunner(),
                        image(),
                        "img",
                        null,
                        List.of(),
                        AnnotationReferences.Options.defaults(),
                        null,
                        null));
    }
}
