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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.Raster;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import qupath.ext.unmixing.spectra.ReferenceSet;
import qupath.lib.regions.ImageRegion;
import qupath.lib.regions.RegionRequest;
import qupath.lib.roi.ROIs;

class UnmixPreviewTest {

    ReferenceSet refs;
    UnmixingSettings settings;

    @BeforeEach
    void setUp() throws Exception {
        refs = ReferenceSet.read(Path.of(UnmixPreviewTest.class
                .getResource("/qupath/ext/unmixing/spectra/egfp_mcherry_980_32ch.json")
                .toURI()));
        settings = UnmixingSettings.fromOptions(Map.of("normalization", "none"));
    }

    private TileUnmixer unmixer(UnmixImageJobTest.FakeEngine engine) {
        return engine.unmixer(refs.values(), settings);
    }

    @Test
    void previewPixelsEqualTheWholeImageOutputForTheSameBox() throws Exception {
        try (var source = new UnmixImageJobTest.BandsServer(refs.values())) {
            ImageRegion box = ImageRegion.createInstance(150, 100, 300, 200, 0, 0);
            var engine = new UnmixImageJobTest.FakeEngine(refs.values());
            var p = UnmixPreview.compute(
                    source, "bands", refs, settings, box, null, "region", unmixer(engine), null, null);
            var whole = new UnmixedImageServer(
                    source,
                    refs.names(),
                    true,
                    unmixer(engine),
                    ImageRegion.createInstance(0, 0, source.getWidth(), source.getHeight(), 0, 0),
                    null,
                    true,
                    null,
                    "whole");
            Raster r = whole.readRegion(RegionRequest.createInstance(whole.getPath(), 1.0, 150, 100, 300, 200))
                    .getRaster();
            assertEquals(List.of("EGFP", "mCherry", "Residual"), p.names());
            for (int b = 0; b < 3; b++) {
                float[] expected = new float[300 * 200];
                r.getSamples(0, 0, 300, 200, b, expected);
                assertArrayEquals(expected, p.bands()[b], 0f, "band " + b);
            }
            // x 150-199 is the EGFP band, 200-399 mCherry: 1000 and 2000 there
            assertEquals(1000f, p.value(0, 10, 10), 0.1f);
            assertEquals(2000f, p.value(1, 100, 10), 0.1f);
        }
    }

    @Test
    void tilesAreComputedOneByOneOnTheCallingThread() throws Exception {
        try (var source = new UnmixImageJobTest.BandsServer(refs.values())) {
            var engine = new UnmixImageJobTest.FakeEngine(refs.values());
            Set<String> threads = ConcurrentHashMap.newKeySet();
            TileUnmixer inner = unmixer(engine);
            TileUnmixer recording = (chw, c, h, w) -> {
                threads.add(Thread.currentThread().getName());
                return inner.unmix(chw, c, h, w);
            };
            ImageRegion box = ImageRegion.createInstance(0, 0, 600, 530, 0, 0);
            AtomicInteger lastTotal = new AtomicInteger();
            UnmixPreview.compute(
                    source,
                    "bands",
                    refs,
                    settings,
                    box,
                    null,
                    "view",
                    recording,
                    null,
                    (done, total) -> lastTotal.set(total));
            assertEquals(4, lastTotal.get());
            assertEquals(4, engine.tiles.get(), "each tile computed once");
            assertEquals(Set.of(Thread.currentThread().getName()), threads);
        }
    }

    @Test
    void cancelStopsBeforeTheNextTile() throws Exception {
        try (var source = new UnmixImageJobTest.BandsServer(refs.values())) {
            var engine = new UnmixImageJobTest.FakeEngine(refs.values());
            AtomicInteger calls = new AtomicInteger();
            TileUnmixer inner = unmixer(engine);
            TileUnmixer counting = (chw, c, h, w) -> {
                calls.incrementAndGet();
                return inner.unmix(chw, c, h, w);
            };
            ImageRegion box = ImageRegion.createInstance(0, 0, 600, 530, 0, 0);
            assertThrows(
                    CancellationException.class,
                    () -> UnmixPreview.compute(
                            source,
                            "bands",
                            refs,
                            settings,
                            box,
                            null,
                            "view",
                            counting,
                            () -> calls.get() >= 1,
                            null));
            assertEquals(1, calls.get(), "no tile after the cancel");
        }
    }

    @Test
    void pixelsOutsideTheAnnotationAreZero() throws Exception {
        try (var source = new UnmixImageJobTest.BandsServer(refs.values())) {
            var roi = ROIs.createEllipseROI(20, 20, 100, 60, qupath.lib.regions.ImagePlane.getDefaultPlane());
            ImageRegion box = UnmixPreview.boxFor(roi, source.getWidth(), source.getHeight());
            var p = UnmixPreview.compute(
                    source,
                    "bands",
                    refs,
                    settings,
                    box,
                    roi.getShape(),
                    "annotation",
                    unmixer(new UnmixImageJobTest.FakeEngine(refs.values())),
                    null,
                    null);
            assertEquals(0f, p.value(0, 1, 1), "corner of the bounding box, outside the ellipse");
            assertEquals(1000f, p.value(0, 50, 30), 0.1f);
        }
    }

    @Test
    void boxesAreClippedToTheImageAndCroppedAboutTheirCenter() {
        ImageRegion b = UnmixPreview.centered(-10, 100, 3000, 500, 2000, 1500, 0, 0);
        assertEquals(488, b.getX());
        assertEquals(1024, b.getWidth());
        assertEquals(100, b.getY());
        assertEquals(500, b.getHeight());
        assertThrows(IllegalArgumentException.class, () -> UnmixPreview.centered(5000, 0, 10, 10, 2000, 1500, 0, 0));
    }

    @Test
    void rangesIgnoreNaNAndTheHeaderNamesEverything() {
        var p = new UnmixPreview.Result(
                "img.tif",
                ImageRegion.createInstance(5, 6, 2, 1, 0, 0),
                List.of("A", "Residual"),
                new float[][] {{Float.NaN, 3f}, {Float.NaN, Float.NaN}},
                TileUnmixer.TileStats.EMPTY,
                "refs",
                "L1",
                "region");
        assertArrayEquals(new float[] {3f, 3f}, p.displayRange(0, 0));
        assertArrayEquals(new float[] {0f, 0f}, p.displayRange(0, 1));
        assertArrayEquals(new float[] {3f, 3f}, p.displayRange(UnmixPreview.DEFAULT_CLIP, 0));
        assertEquals("Preview of img.tif, region 2 x 1 at (5, 6), refs, L1. Not saved.", p.header());
        assertTrue(p.header().endsWith("Not saved."));
    }

    @Test
    void theHeaderAndCreditNameThePoissonSolverWhenItRan() {
        var rl = new TileUnmixer.RlCounts(2, 20, 12, 0, 0, 0, 0, 0, 0, Double.NaN, null);
        var p = new UnmixPreview.Result(
                "img.tif",
                ImageRegion.createInstance(5, 6, 2, 1, 0, 0),
                List.of("A", "Residual"),
                new float[][] {{1f, 3f}, {0f, 0f}},
                new TileUnmixer.TileStats(2, 0, 0, 0, 0, 1, "RL", TileUnmixer.GpuCheck.NONE, rl),
                "refs",
                "L1",
                "region");
        assertEquals(
                "Preview of img.tif, region 2 x 1 at (5, 6), refs, L1, Poisson solver (Richardson-Lucy). Not saved.",
                p.header());
        assertTrue(p.credit().startsWith("Computed by the Poisson solver (Richardson-Lucy"), p.credit());
    }

    @Test
    void percentileRangeIgnoresAFewSaturatedPixels() {
        // 1000 values 0..999 plus 4 saturated pixels (0.4 %) and NaN: the 0.5 % clip skips the
        // saturated ones, so the panel is scaled to the real signal, not to 65535.
        float[] a = new float[1010];
        for (int i = 0; i < 1000; i++) {
            a[i] = i;
        }
        for (int i = 1000; i < 1004; i++) {
            a[i] = 65535f;
        }
        for (int i = 1004; i < a.length; i++) {
            a[i] = Float.NaN;
        }
        float[] r = UnmixPreview.displayRange(UnmixPreview.DEFAULT_CLIP, a);
        assertEquals(5f, r[0], 1f, "low end: 0.5th percentile of 1004 values");
        assertEquals(998f, r[1], 2f, "high end: below the saturated pixels");
        assertArrayEquals(new float[] {0f, 65535f}, UnmixPreview.displayRange(0, a), "clip 0 is min to max");
    }

    @Test
    void pooledRangeCoversEveryBandGiven() {
        float[] a = {1f, 2f, 3f};
        float[] b = {10f, 20f, Float.NaN};
        assertArrayEquals(new float[] {1f, 20f}, UnmixPreview.displayRange(0, a, b));
        assertArrayEquals(new float[] {0f, 0f}, UnmixPreview.displayRange(0.005, new float[] {Float.NaN}));
    }
}
