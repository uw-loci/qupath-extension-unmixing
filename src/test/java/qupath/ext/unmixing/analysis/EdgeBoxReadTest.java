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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.awt.image.Raster;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import qupath.ext.unmixing.spectra.ReferenceSet;
import qupath.lib.regions.ImageRegion;
import qupath.lib.regions.RegionRequest;

/** Script boxes past the image edge: a 32-channel padded read, the preview and the re-mix sample. */
class EdgeBoxReadTest {

    ReferenceSet refs;

    @BeforeEach
    void setUp() throws Exception {
        refs = ReferenceSet.read(Path.of(EdgeBoxReadTest.class
                .getResource("/qupath/ext/unmixing/spectra/egfp_mcherry_980_32ch.json")
                .toURI()));
    }

    @Test
    void overhangPastEveryEdgeIsZeroAndTheInsideIsTheImage() throws Exception {
        try (var source = new UnmixImageJobTest.BandsServer(refs.values())) {
            int w = source.getWidth();
            int h = source.getHeight();
            for (int[] box :
                    new int[][] {{w - 100, h - 60, 200, 120}, {-40, -30, 140, 90}, {-10, -10, w + 20, h + 20}}) {
                var rr = RegionRequest.createInstance(source.getPath(), 1.0, box[0], box[1], box[2], box[3]);
                BufferedImage img = RegionReads.readRegionPadded(source, rr);
                assertEquals(box[2], img.getWidth());
                assertEquals(box[3], img.getHeight());
                int ix = Math.max(0, box[0]);
                int iy = Math.max(0, box[1]);
                int iw = Math.min(w, box[0] + box[2]) - ix;
                int ih = Math.min(h, box[1] + box[3]) - iy;
                Raster inside = source.readRegion(RegionRequest.createInstance(source.getPath(), 1.0, ix, iy, iw, ih))
                        .getRaster();
                Raster r = img.getRaster();
                for (int y = 0; y < box[3]; y++) {
                    for (int x = 0; x < box[2]; x++) {
                        int sx = box[0] + x;
                        int sy = box[1] + y;
                        boolean in = sx >= 0 && sy >= 0 && sx < w && sy < h;
                        float want = in ? inside.getSampleFloat(sx - ix, sy - iy, 5) : 0f;
                        assertEquals(
                                want,
                                r.getSampleFloat(x, y, 5),
                                0f,
                                "box " + Arrays.toString(box) + " at " + x + "," + y);
                    }
                }
            }
        }
    }

    @Test
    void aPreviewBoxPastTheEdgeUnmixesTheInsideAndGivesZeroOutside() throws Exception {
        UnmixingSettings settings = UnmixingSettings.fromOptions(Map.of("normalization", "none"));
        try (var source = new UnmixImageJobTest.BandsServer(refs.values())) {
            int w = source.getWidth();
            int h = source.getHeight();
            var engine = new UnmixImageJobTest.FakeEngine(refs.values());
            ImageRegion over = ImageRegion.createInstance(w - 100, h - 50, 200, 100, 0, 0);
            var p = UnmixPreview.compute(
                    source,
                    "bands",
                    refs,
                    settings,
                    over,
                    null,
                    "region",
                    engine.unmixer(refs.values(), settings),
                    null,
                    null);
            ImageRegion inside = ImageRegion.createInstance(w - 100, h - 50, 100, 50, 0, 0);
            var q = UnmixPreview.compute(
                    source,
                    "bands",
                    refs,
                    settings,
                    inside,
                    null,
                    "region",
                    engine.unmixer(refs.values(), settings),
                    null,
                    null);
            for (int b = 0; b < 2; b++) {
                for (int y = 0; y < 100; y++) {
                    for (int x = 0; x < 200; x++) {
                        float want = x < 100 && y < 50 ? q.value(b, x, y) : 0f;
                        assertEquals(want, p.value(b, x, y), 1e-3f, "band " + b + " at " + x + "," + y);
                    }
                }
            }
            // x 400-599 of the image is the 600/900 band
            assertEquals(600f, p.value(0, 10, 10), 0.5f);
        }
    }

    @Test
    void aRemixSampleOverThePastTheEdgeBoxKeepsOnlyImagePixels() throws Exception {
        try (var source = new UnmixImageJobTest.BandsServer(refs.values(), refs.values()[0].length, 0.2, 100, 80)) {
            RemixScore.Sample over =
                    RemixScore.samplePixels(source, ImageRegion.createInstance(-30, -20, 160, 120, 0, 0), null);
            RemixScore.Sample exact =
                    RemixScore.samplePixels(source, ImageRegion.createInstance(0, 0, 100, 80, 0, 0), null);
            assertEquals(100 * 80, exact.pixels().length);
            assertEquals(exact.pixels().length, over.pixels().length);
            Comparator<double[]> order = Arrays::compare;
            double[][] a = exact.pixels().clone();
            double[][] b = over.pixels().clone();
            Arrays.sort(a, order);
            Arrays.sort(b, order);
            for (int i = 0; i < a.length; i++) {
                assertArrayEquals(a[i], b[i], 0.0);
            }
            assertTrue(Arrays.stream(b).allMatch(v -> Arrays.stream(v).anyMatch(x -> x != 0)));
        }
    }
}
