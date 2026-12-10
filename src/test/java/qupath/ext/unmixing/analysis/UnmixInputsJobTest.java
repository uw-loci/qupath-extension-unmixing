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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.DoubleAdder;
import java.util.concurrent.atomic.LongAdder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import qupath.ext.unmixing.inputs.RefFixtures;
import qupath.ext.unmixing.run.RunRecord;
import qupath.ext.unmixing.run.UnmixingPaths;
import qupath.ext.unmixing.scripting.UnmixingScripts;
import qupath.ext.unmixing.spectra.ReferenceSet;
import qupath.lib.images.ImageData;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.servers.ImageServers;
import qupath.lib.images.writers.ome.OMEPyramidWriter;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;
import qupath.lib.projects.Projects;

/** The offset and exposure options through a whole run, on the harness bands image. */
class UnmixInputsJobTest {

    @TempDir
    Path tmp;

    Project<BufferedImage> project;
    ProjectImageEntry<BufferedImage> entry;
    ImageData<BufferedImage> imageData;
    ReferenceSet plain;

    @BeforeEach
    void setUp() throws Exception {
        Path refsDir = tmp.resolve("project/unmixing/references");
        plain = ReferenceSet.read(RefFixtures.egfpMcherry(refsDir.resolve("plain.json")));
        RefFixtures.egfpMcherry(refsDir.resolve("exposed.json"), 10.0, 20.0);
        RefFixtures.egfpMcherry(refsDir.resolve("equal.json"), 40.0, 40.0);
        Path source = tmp.resolve("images/bands_32ch.ome.tif");
        Files.createDirectories(source.getParent());
        try (var server = new UnmixImageJobTest.BandsServer(plain.values())) {
            new OMEPyramidWriter.Builder(server)
                    .downsamples(1.0)
                    .tileSize(256)
                    .channelsInterleaved()
                    .uncompressed()
                    .build()
                    .writeSeries(source.toString());
        }
        project = Projects.createProject(tmp.resolve("project").toFile(), BufferedImage.class);
        ImageServer<BufferedImage> server = ImageServers.buildServer(source.toUri());
        entry = project.addImage(server.getBuilder());
        entry.setImageName("bands_32ch.ome.tif");
        imageData = new ImageData<>(server);
        entry.saveImageData(imageData);
        project.syncChanges();
    }

    @AfterEach
    void closeSource() throws Exception {
        imageData.getServer().close();
    }

    /** Records the references and tile values the job hands the solver. */
    static final class CapturingEngine extends UnmixImageJobTest.FakeEngine {
        volatile double[][] given;
        final DoubleAdder sum = new DoubleAdder();
        final LongAdder values = new LongAdder();
        final List<Float> minima = Collections.synchronizedList(new ArrayList<>());

        CapturingEngine(double[][] basis) {
            super(basis);
        }

        @Override
        public TileUnmixer unmixer(double[][] b, UnmixingSettings s) {
            given = b;
            TileUnmixer inner = super.unmixer(b, s);
            return (chw, c, h, w) -> {
                float min = Float.MAX_VALUE;
                for (float v : chw) {
                    sum.add(v);
                    min = Math.min(min, v);
                }
                values.add(chw.length);
                minima.add(min);
                return inner.unmix(chw, c, h, w);
            };
        }
    }

    private RunRecord run(String refs, Map<String, Object> options, CapturingEngine engine) throws IOException {
        Map<String, Object> o = new LinkedHashMap<>(options);
        o.put("workers", 1);
        o.put("normalization", "none");
        o.put("existing", "add");
        var outcome = UnmixingScripts.createJob(project, entry, imageData, refs, o, List.of(), engine)
                .run()
                .images()
                .get(0);
        assertTrue(outcome.isComplete(), outcome.toString());
        return RunRecord.read(UnmixingPaths.forProject(project).runJson(outcome.runId()));
    }

    private static List<Double> repeat(double v) {
        return Collections.nCopies(32, v);
    }

    @Test
    void theOffsetIsSubtractedFromEveryTileValueAndRecorded() throws Exception {
        CapturingEngine none = new CapturingEngine(plain.values());
        run("plain.json", Map.of(), none);
        CapturingEngine five = new CapturingEngine(plain.values());
        RunRecord rec = run("plain.json", Map.of("offset", repeat(5)), five);

        assertEquals(none.values.sum(), five.values.sum());
        assertEquals(
                none.sum.sum() - 5.0 * none.values.sum(),
                five.sum.sum(),
                1e-6 * Math.abs(none.sum.sum()),
                "every value of every (nonzero) pixel is 5 lower");
        float lowestBefore = Collections.min(none.minima);
        assertEquals(lowestBefore - 5f, Collections.min(five.minima));
        RunRecord.Inputs in = rec.images.get(0).inputs;
        assertArrayEquals(repeat(5).stream().mapToDouble(Double::doubleValue).toArray(), in.offset);
        assertEquals("entered", in.offsetSource);
        assertTrue(
                rec.images.get(0).fingerprintParts.get("settings").contains(" offset=5,5,"),
                rec.images.get(0).fingerprintParts.get("settings"));
        assertArrayEquals(repeat(5).stream().mapToDouble(Double::doubleValue).toArray(), rec.settings.offset);
    }

    @Test
    void referencesMeasuredAtOtherExposuresAreRescaledToTheImagesExposures() throws Exception {
        CapturingEngine engine = new CapturingEngine(plain.values());
        RunRecord rec = run("exposed.json", Map.of("exposures", repeat(40)), engine);

        double[][] raw = plain.values();
        for (int ch = 0; ch < raw[0].length; ch++) {
            assertEquals(raw[0][ch] * 4, engine.given[0][ch], 0.0, "EGFP x 40/10");
            assertEquals(raw[1][ch] * 2, engine.given[1][ch], 0.0, "mCherry x 40/20");
        }
        RunRecord.Inputs in = rec.images.get(0).inputs;
        assertEquals(4.0, in.scaleFactors.get("EGFP")[0]);
        assertEquals(2.0, in.scaleFactors.get("mCherry")[31]);
        assertEquals("script or dialog option", in.exposureSource);
        assertTrue(rec.preflight.stream().anyMatch(r -> "I10".equals(r.get("code"))), rec.preflight.toString());
        assertTrue(
                rec.preflight.stream()
                        .noneMatch(r -> "warning".equals(r.get("severity")) && "I10".equals(r.get("code"))),
                rec.preflight.toString());
        assertTrue(
                rec.images.get(0).fingerprintParts.get("settings").contains(" exposureScale="),
                rec.images.get(0).fingerprintParts.get("settings"));
    }

    @Test
    void equalExposuresAndAZeroOffsetChangeNothing() throws Exception {
        CapturingEngine before = new CapturingEngine(plain.values());
        RunRecord base = run("plain.json", Map.of(), before);
        CapturingEngine after = new CapturingEngine(plain.values());
        RunRecord same = run("equal.json", Map.of("exposures", repeat(40), "offset", repeat(0)), after);

        double[][] raw = plain.values();
        for (int j = 0; j < raw.length; j++) {
            for (int ch = 0; ch < raw[0].length; ch++) {
                assertEquals(
                        Double.doubleToRawLongBits(raw[j][ch]),
                        Double.doubleToRawLongBits(after.given[j][ch]),
                        "reference value handed to the solver");
            }
        }
        assertEquals(before.sum.sum(), after.sum.sum(), 0.0, "tile values");
        assertEquals(base.images.get(0).pixelSha256, same.images.get(0).pixelSha256);
        assertEquals(
                base.images.get(0).fingerprintParts.get("settings"),
                same.images.get(0).fingerprintParts.get("settings"));
        assertFalse(same.preflight.stream()
                .anyMatch(r -> String.valueOf(r.get("code")).matches("W1[01]")));
        assertNull(same.images.get(0).inputs.scaleFactors);
        assertNull(same.images.get(0).inputs.offset);
        assertNotNull(base.images.get(0).inputs, "the run records what it did even when nothing changed");
        assertTrue(
                base.images.get(0).inputs.exposureSource.startsWith("unknown"),
                base.images.get(0).inputs.exposureSource);
    }
}
