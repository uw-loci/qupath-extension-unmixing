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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.awt.image.BandedSampleModel;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferUShort;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import qupath.ext.unmixing.run.RunLog;
import qupath.ext.unmixing.run.RunRecord;
import qupath.ext.unmixing.run.UnmixingPaths;
import qupath.ext.unmixing.scripting.UnmixingScripts;
import qupath.ext.unmixing.spectra.ReferenceSet;
import qupath.lib.color.ColorModelFactory;
import qupath.lib.images.ImageData;
import qupath.lib.images.servers.AbstractTileableImageServer;
import qupath.lib.images.servers.ImageChannel;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.servers.ImageServerBuilder.ServerBuilder;
import qupath.lib.images.servers.ImageServerMetadata;
import qupath.lib.images.servers.ImageServers;
import qupath.lib.images.servers.PixelType;
import qupath.lib.images.servers.TileRequest;
import qupath.lib.images.writers.ome.OMEPyramidWriter;
import qupath.lib.objects.PathObject;
import qupath.lib.objects.PathObjects;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;
import qupath.lib.projects.Projects;
import qupath.lib.regions.ImagePlane;
import qupath.lib.regions.RegionRequest;
import qupath.lib.roi.ROIs;

/**
 * The single-pass pyramid write, the output entry and the run folder, with the real QuPath writer and reader
 * and a Java stand-in for the Python solver (exact least squares for two components).
 */
class UnmixImageJobTest {

    static final int W = 600;
    static final int H = 530;
    /** Abundances per band (EGFP, mCherry), as in harness/make_test_image.py. */
    static final double[][] BANDS = {{1000, 0}, {0, 2000}, {600, 900}};

    @TempDir
    Path tmp;

    Project<BufferedImage> project;
    ProjectImageEntry<BufferedImage> entry;
    ImageData<BufferedImage> imageData;
    ReferenceSet refs;
    String refsName;

    @BeforeEach
    void setUp() throws Exception {
        Path refsDir = tmp.resolve("project/unmixing/references");
        Files.createDirectories(refsDir);
        Path refsFile = refsDir.resolve("egfp_mcherry.json");
        try (InputStream in =
                getClass().getResourceAsStream("/qupath/ext/unmixing/spectra/egfp_mcherry_980_32ch.json")) {
            Files.copy(in, refsFile);
        }
        refs = ReferenceSet.read(refsFile);
        refsName = refsFile.getFileName().toString();

        Path source = tmp.resolve("images/bands_32ch.ome.tif");
        Files.createDirectories(source.getParent());
        try (var server = new BandsServer(refs.values())) {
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
        PathObject a = PathObjects.createAnnotationObject(
                ROIs.createRectangleROI(20, 20, 100, 100, ImagePlane.getDefaultPlane()));
        a.setName("EGFP region");
        PathObject b = PathObjects.createAnnotationObject(
                ROIs.createRectangleROI(450, 300, 100, 150, ImagePlane.getDefaultPlane()));
        b.setName("Mix region");
        imageData.getHierarchy().addObjects(List.of(a, b));
        entry.saveImageData(imageData);
        project.syncChanges();
    }

    /** Windows cannot delete the temp folder while the source image is open. */
    @AfterEach
    void closeSource() throws Exception {
        imageData.getServer().close();
    }

    private UnmixOutcome run(Map<String, Object> options, FakeEngine engine, List<PathObject> region)
            throws IOException {
        return UnmixingScripts.createJob(project, entry, imageData, refsName, options, region, engine)
                .run()
                .images()
                .get(0);
    }

    private static Map<String, Object> opts(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("workers", 2);
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    void everyTileIsComputedOnceAndTheOutputHoldsTheBands() throws Exception {
        FakeEngine engine = new FakeEngine(refs.values());
        UnmixImageJob job = UnmixingScripts.createJob(
                project, entry, imageData, refsName, opts("normalization", "none"), List.of(), engine);

        UnmixOutcome outcome = job.run().images().get(0);

        assertTrue(outcome.isComplete(), outcome.toString());
        UnmixedImageServer computed = job.server();
        // 600 x 530 at 512: 2 x 2 tiles, each computed once while the pyramid is written.
        assertEquals(4, computed.tileCount());
        assertEquals(computed.tileCount(), computed.tilesComputed(), "a tile was computed more than once");
        assertEquals(4, engine.tiles.get());

        ProjectImageEntry<BufferedImage> out = project.getImageList().stream()
                .filter(UnmixedEntry::isOutput)
                .findFirst()
                .orElseThrow();
        assertEquals("bands_32ch.ome.tif [unmixed: egfp_mcherry]", out.getImageName());
        Map<String, String> meta = out.getMetadata();
        for (String key : List.of(
                UnmixedEntry.KEY_KIND,
                UnmixedEntry.KEY_SOURCE_IMAGE,
                UnmixedEntry.KEY_SOURCE_ID,
                UnmixedEntry.KEY_REFERENCE_SET,
                UnmixedEntry.KEY_REFERENCES,
                UnmixedEntry.KEY_REFERENCES_SHA,
                UnmixedEntry.KEY_RUN,
                UnmixedEntry.KEY_LUMIC,
                UnmixedEntry.KEY_NORMALIZATION,
                UnmixedEntry.KEY_RESIDUAL,
                UnmixedEntry.KEY_UNMIXED_WITH)) {
            assertNotNull(meta.get(key), key);
        }
        assertEquals(entry.getID(), meta.get(UnmixedEntry.KEY_SOURCE_ID));
        assertEquals(refs.sha256(), meta.get(UnmixedEntry.KEY_REFERENCES_SHA));
        assertEquals(outcome.runId(), meta.get(UnmixedEntry.KEY_RUN));

        ImageData<BufferedImage> outData = out.readImageData();
        ImageServer<BufferedImage> s = outData.getServer();
        assertEquals(W, s.getWidth());
        assertEquals(H, s.getHeight());
        assertEquals(List.of("EGFP", "mCherry", "Residual"), channelNames(s));
        assertTrue(s.nResolutions() >= 2, "pyramid levels: " + s.nResolutions());
        assertEquals(2, outData.getHierarchy().getAnnotationObjects().size());
        for (int band = 0; band < 3; band++) {
            BufferedImage px = s.readRegion(RegionRequest.createInstance(s.getPath(), 1, band * 200 + 100, 265, 1, 1));
            for (int k = 0; k < 2; k++) {
                double got = px.getRaster().getSampleDouble(0, 0, k);
                assertEquals(
                        BANDS[band][k], got, 0.001 * (BANDS[band][0] + BANDS[band][1]), "band " + band + " k " + k);
            }
            assertTrue(px.getRaster().getSampleDouble(0, 0, 2) < 1.0, "residual of rounded data");
        }
        s.close();

        // Run folder: record, readable record, log, references copy, rerun script, index row.
        UnmixingPaths paths = UnmixingPaths.forProject(project);
        String id = outcome.runId();
        RunRecord rec = RunRecord.read(paths.runJson(id));
        assertEquals(RunRecord.STATUS_COMPLETE, rec.status);
        assertEquals(1, rec.images.size());
        assertEquals(4, rec.images.get(0).tiles);
        assertEquals(W * H, rec.images.get(0).solvedPixels);
        assertEquals("Java stand-in", rec.images.get(0).solverPath);
        assertTrue(Files.readString(paths.runText(id)).contains("    solver: Java stand-in"));
        assertNotNull(rec.images.get(0).outputEntryId);
        assertTrue(Files.isRegularFile(paths.runText(id)));
        String runLog = Files.readString(paths.runLog(id));
        assertTrue(runLog.contains("written in"), runLog);
        assertTrue(runLog.contains("0 tiles from QuPath's own pyramid"), runLog);
        assertEquals(
                refs.sha256(), ReferenceSet.read(paths.runReferencesCopy(id)).sha256());
        String rerun = Files.readString(paths.rerunScript(id), StandardCharsets.UTF_8);
        assertTrue(rerun.contains("trigger: 'rerun'"), rerun);
        assertTrue(rerun.contains("runs/" + id + "/references.json"), rerun);
        assertEquals(id, RunLog.readIndex(paths).get(0)[0]);
        assertFalse(Files.exists(paths.tempRun(id)), "temporary folder left behind");
        assertTrue(Files.isRegularFile(paths.baseDir().resolve(rec.images.get(0).outputFile)));
    }

    @Test
    void theRemixScoreGoesToTheRecordTheLogAndTheImageMessage() throws Exception {
        FakeEngine engine = new FakeEngine(refs.values());
        engine.remix = new RemixScore(
                List.of("EGFP", "mCherry"),
                List.of(0.99, 0.62),
                List.of(0.7, 0.6),
                1234,
                new double[32],
                0,
                "L1",
                null);

        UnmixOutcome outcome = run(opts(), engine, List.of());

        assertTrue(outcome.isComplete(), outcome.toString());
        assertTrue(outcome.message().endsWith("; re-mix score below 0.90: mCherry"), outcome.message());
        assertTrue(engine.remixPixels.length > 0 && engine.remixPixels.length <= RemixScore.MAX_PIXELS);
        assertEquals(32, engine.remixPixels[0].length);
        UnmixingPaths paths = UnmixingPaths.forProject(project);
        RunRecord rec = RunRecord.read(paths.runJson(outcome.runId()));
        RunRecord.RemixScore score = rec.images.get(0).remixScore;
        assertEquals("a ranking of the components, not an accuracy", score.about);
        assertEquals(Map.of("EGFP", 0.99, "mCherry", 0.62), score.scores);
        assertEquals(List.of("mCherry"), score.below);
        assertTrue(score.method.contains("Gaussian noise with the first fit's RMS residual"), score.method);
        assertTrue(score.sample.contains("pixels with signal"), score.sample);
        assertEquals(2, rec.components.size());
        assertEquals("separable", rec.components.get(0).verdict);
        ProjectImageEntry<BufferedImage> out = project.getImageList().stream()
                .filter(UnmixedEntry::isOutput)
                .findFirst()
                .orElseThrow();
        assertFalse(out.getMetadata().containsKey(UnmixedEntry.KEY_NOT_SEPARABLE));
        String text = Files.readString(paths.runText(outcome.runId()));
        assertTrue(
                text.contains("re-mix score (a ranking of the components, not an accuracy; 1234 pixels, L1): EGFP "
                        + "0.99, mCherry 0.62; below 0.90: mCherry; mean 0.80 (n/a counted as 0)"),
                text);
        assertTrue(text.contains("Distance from the nearest mix of the other references"), text);
        assertTrue(Files.readString(paths.runLog(outcome.runId())).contains("Re-mix score (a ranking"));
    }

    @Test
    void richardsonLucyIsRecordedInTheSettingsTheImageTheFingerprintAndTheEntry() throws Exception {
        UnmixOutcome outcome = run(
                opts("solver", "rl", "rlIterations", 200, "rlTolerance", 0.001),
                new FakeEngine(refs.values()),
                List.of());
        UnmixingPaths paths = UnmixingPaths.forProject(project);
        RunRecord rec = RunRecord.read(paths.runJson(outcome.runId()));
        assertEquals("rl", rec.settings.solver);
        assertEquals(200, rec.settings.richardsonLucy.maxIterations);
        assertEquals(0.001, rec.settings.richardsonLucy.tolerance);
        assertTrue(rec.settings.richardsonLucy.method.contains("doi:10.1038/s41566-025-01745-7"));
        RunRecord.ImageResult im = rec.images.get(0);
        long pixels = (long) im.width * im.height;
        assertEquals(pixels, im.richardsonLucy.pixels);
        assertEquals(10.0, im.richardsonLucy.iterationsMean);
        assertTrue(im.richardsonLucy.summary.contains("reached the limit of 200"), im.richardsonLucy.summary);
        assertEquals(
                "normalization=L1 residual=rms unfit=zero planes=all tile=512 solver=rl(iterations=200,tolerance=0.001)",
                im.fingerprintParts.get("settings"));
        String text = Files.readString(paths.runText(outcome.runId()));
        assertTrue(text.contains("Richardson-Lucy: Poisson maximum likelihood"), text);
        assertTrue(text.contains("[NOTE]") && text.contains("(I20)"), text);
        assertTrue(byId(outcome.outputEntryId())
                .getMetadata()
                .get(UnmixedEntry.KEY_UNMIXED_WITH)
                .startsWith("Richardson-Lucy"));
        assertTrue(Files.readString(paths.rerunScript(outcome.runId())).contains("solver: 'rl'"));
    }

    @Test
    void nnlsRecordsAndFingerprintsReadAsBeforeTheSolverOption() throws Exception {
        UnmixOutcome outcome = run(opts(), new FakeEngine(refs.values()), List.of());
        RunRecord rec = RunRecord.read(UnmixingPaths.forProject(project).runJson(outcome.runId()));
        assertEquals("auto", rec.settings.solver);
        assertNull(rec.settings.richardsonLucy);
        assertNull(rec.images.get(0).richardsonLucy);
        assertEquals(
                "normalization=L1 residual=rms unfit=zero planes=all tile=512 solver=auto",
                rec.images.get(0).fingerprintParts.get("settings"));
    }

    @Test
    void anEngineWithoutARemixScoreRecordsWhy() throws Exception {
        UnmixOutcome outcome = run(opts(), new FakeEngine(refs.values()), List.of());
        RunRecord rec = RunRecord.read(UnmixingPaths.forProject(project).runJson(outcome.runId()));
        assertEquals("this solver does not compute it", rec.images.get(0).remixScore.error);
        assertFalse(outcome.message().contains("re-mix"), outcome.message());
    }

    @Test
    void aSecondRunUpdatesTheSameEntryAndKeepsTheOldFile() throws Exception {
        UnmixOutcome first = run(opts(), new FakeEngine(refs.values()), List.of());
        UnmixOutcome second = run(opts(), new FakeEngine(refs.values()), List.of());

        assertEquals(first.outputEntryId(), second.outputEntryId());
        assertEquals(2, project.getImageList().size());
        assertTrue(Files.exists(Path.of(first.outputFile())), "earlier file is kept");
        RunRecord rec = RunRecord.read(UnmixingPaths.forProject(project).runJson(second.runId()));
        assertNotNull(rec.images.get(0).supersededFile);
        var out = project.getImageList().stream()
                .filter(UnmixedEntry::isOutput)
                .findFirst()
                .orElseThrow();
        assertEquals(
                2, out.readImageData().getHierarchy().getAnnotationObjects().size(), "annotations doubled");

        UnmixOutcome third = run(opts("existing", "add"), new FakeEngine(refs.values()), List.of());
        assertFalse(third.outputEntryId().equals(first.outputEntryId()));
        assertEquals(3, project.getImageList().size());
    }

    /** The output entry made by {@code outcome}, with one detection carrying a measurement added to it. */
    private ProjectImageEntry<BufferedImage> addDetectionToOutput(UnmixOutcome outcome) throws Exception {
        ProjectImageEntry<BufferedImage> out = byId(outcome.outputEntryId());
        ImageData<BufferedImage> d = out.readImageData();
        PathObject cell = PathObjects.createDetectionObject(
                ROIs.createRectangleROI(10, 10, 20, 20, ImagePlane.getDefaultPlane()));
        cell.getMeasurementList().put("EGFP: Mean", 43955.19);
        d.getHierarchy().addObject(cell);
        out.saveImageData(d);
        d.getServer().close();
        return out;
    }

    private long detections(String entryId) throws Exception {
        ImageData<BufferedImage> d = byId(entryId).readImageData();
        long n = d.getHierarchy().getDetectionObjects().size();
        d.getServer().close();
        return n;
    }

    private RunRecord.ImageResult record(UnmixOutcome o) throws IOException {
        return RunRecord.read(UnmixingPaths.forProject(project).runJson(o.runId()))
                .images
                .get(0);
    }

    @Test
    void updateWithAnotherNormalizationAddsANewEntryAndLeavesTheOldOneAlone() throws Exception {
        UnmixOutcome first = run(opts("normalization", "L1"), new FakeEngine(refs.values()), List.of());
        addDetectionToOutput(first);
        String firstRun = byId(first.outputEntryId()).getMetadata().get(UnmixedEntry.KEY_RUN);

        UnmixOutcome second = run(opts("normalization", "none"), new FakeEngine(refs.values()), List.of());

        assertNotEquals(first.outputEntryId(), second.outputEntryId(), "old objects would sit on new pixels");
        assertEquals(1, detections(first.outputEntryId()), "the earlier entry was changed");
        assertEquals(0, detections(second.outputEntryId()));
        assertEquals(firstRun, byId(first.outputEntryId()).getMetadata().get(UnmixedEntry.KEY_RUN));
        assertNotEquals(
                byId(first.outputEntryId()).getImageName(),
                byId(second.outputEntryId()).getImageName(),
                "two entries with one name");
        RunRecord.ImageResult r = record(second);
        assertTrue(r.entryDecision.contains("normalization L1 -> none"), r.entryDecision);
        assertEquals(first.outputEntryId(), r.earlierEntryId);
        assertNotEquals(r.earlierFingerprint, r.fingerprint);
        String txt = Files.readString(UnmixingPaths.forProject(project).runText(second.runId()));
        assertTrue(txt.contains("normalization L1 -> none"), txt);
        assertTrue(txt.contains("fingerprint " + r.fingerprint), txt);
    }

    @Test
    void updateWithAnotherRegionAddsANewEntry() throws Exception {
        UnmixOutcome first = run(opts(), new FakeEngine(refs.values()), List.of());
        addDetectionToOutput(first);
        PathObject a =
                imageData.getHierarchy().getAnnotationObjects().iterator().next();

        UnmixOutcome second = run(opts("region", "annotations"), new FakeEngine(refs.values()), List.of(a));

        assertNotEquals(first.outputEntryId(), second.outputEntryId());
        assertEquals(1, detections(first.outputEntryId()));
        RunRecord.ImageResult r = record(second);
        assertTrue(r.entryDecision.contains("region differs"), r.entryDecision);
        assertEquals("selected annotations", r.region.kind);
        assertEquals(1, r.region.shapes.size());
        assertEquals(a.getID().toString(), r.region.shapes.get(0).id);
        assertTrue(r.region.shapes.get(0).wkt.startsWith("POLYGON"), r.region.shapes.get(0).wkt);
    }

    @Test
    void updateAfterTheReferenceSetWasSavedAgainUnderItsNameAddsANewEntry() throws Exception {
        UnmixOutcome first = run(opts(), new FakeEngine(refs.values()), List.of());
        addDetectionToOutput(first);
        // Same name, other values: the "fix the references and run again" loop.
        var json = com.google.gson.JsonParser.parseString(Files.readString(refs.path()))
                .getAsJsonObject();
        var row0 = json.getAsJsonObject("values").getAsJsonArray("data").get(0).getAsJsonArray();
        row0.set(0, new com.google.gson.JsonPrimitive(row0.get(0).getAsDouble() * 1.5 + 0.01));
        Files.writeString(refs.path(), json.toString());

        UnmixOutcome second = run(opts(), new FakeEngine(refs.values()), List.of());

        assertNotEquals(first.outputEntryId(), second.outputEntryId());
        assertEquals(1, detections(first.outputEntryId()));
        assertTrue(record(second).entryDecision.contains("reference values differ"), record(second).entryDecision);
    }

    @Test
    void anIdenticalRunRefreshesTheEntryInPlaceAndKeepsItsObjects() throws Exception {
        UnmixOutcome first = run(opts(), new FakeEngine(refs.values()), List.of());
        addDetectionToOutput(first);

        UnmixOutcome second = run(opts("workers", 1), new FakeEngine(refs.values()), List.of());

        assertEquals(first.outputEntryId(), second.outputEntryId());
        assertEquals(1, detections(second.outputEntryId()), "objects dropped on an identical run");
        RunRecord.ImageResult r = record(second);
        assertTrue(r.entryDecision.startsWith("refreshed entry"), r.entryDecision);
        assertEquals(r.fingerprint, r.earlierFingerprint);
        assertEquals(r.fingerprint, byId(second.outputEntryId()).getMetadata().get(UnmixedEntry.KEY_FINGERPRINT));
        assertEquals(
                "unmixing/runs/" + second.runId() + "/references.json",
                byId(second.outputEntryId()).getMetadata().get(UnmixedEntry.KEY_REFERENCES));
    }

    @Test
    void aRerunSaysWhetherItReproducesTheRunItReplays() throws Exception {
        ProjectImageEntry<BufferedImage> other = addImage("other_32ch.ome.tif", 32);
        BatchOutcome first = UnmixingScripts.createJob(
                        project,
                        List.of(new UnmixImageJob.Target(other, null, null)),
                        refsName,
                        opts(),
                        new FakeEngine(refs.values()))
                .run();
        String rerunScript = Files.readString(UnmixingPaths.forProject(project).rerunScript(first.runId()));
        assertTrue(rerunScript.contains("rerunOf: '" + first.runId() + "'"), rerunScript);

        BatchOutcome same = UnmixingScripts.createJob(
                        project,
                        List.of(new UnmixImageJob.Target(other, null, null)),
                        refsName,
                        opts("trigger", "rerun", "rerunOf", first.runId()),
                        new FakeEngine(refs.values()))
                .run();
        RunRecord sameRec = RunRecord.read(UnmixingPaths.forProject(project).runJson(same.runId()));
        assertEquals(first.runId(), sameRec.rerunOf);
        assertTrue(sameRec.images.get(0).rerunCheck.startsWith("SAME"), sameRec.images.get(0).rerunCheck);
        assertTrue(
                same.images().get(0).warnings().stream().noneMatch(w -> w.contains("does not reproduce")),
                same.images().get(0).warnings().toString());

        // The file behind the entry is replaced (re-export, re-scan): the rerun says so.
        Path replaced = tmp.resolve("images/replaced_32ch.ome.tif");
        try (var srv = new BandsServer(new double[][] {refs.values()[1], refs.values()[0]})) {
            new OMEPyramidWriter.Builder(srv)
                    .downsamples(1.0)
                    .tileSize(256)
                    .channelsInterleaved()
                    .uncompressed()
                    .build()
                    .writeSeries(replaced.toString());
        }
        URI old = other.getURIs().iterator().next();
        other.updateURIs(Map.of(old, replaced.toUri()));
        project.syncChanges();

        BatchOutcome changed = UnmixingScripts.createJob(
                        project,
                        List.of(new UnmixImageJob.Target(other, null, null)),
                        refsName,
                        opts("trigger", "rerun", "rerunOf", first.runId()),
                        new FakeEngine(refs.values()))
                .run();
        RunRecord rec = RunRecord.read(UnmixingPaths.forProject(project).runJson(changed.runId()));
        assertTrue(rec.images.get(0).rerunCheck.startsWith("DIFFERENT"), rec.images.get(0).rerunCheck);
        assertTrue(rec.images.get(0).rerunCheck.contains("source pixels differ"), rec.images.get(0).rerunCheck);
        assertTrue(
                changed.images().get(0).warnings().stream().anyMatch(w -> w.contains("does not reproduce run")),
                changed.toString());
        String txt = Files.readString(UnmixingPaths.forProject(project).runText(changed.runId()));
        assertTrue(txt.contains("replays run " + first.runId()), txt);
        assertTrue(txt.contains("rerun check: DIFFERENT"), txt);
    }

    @Test
    void theWorkflowStepOfARegionRunReplaysThatRegionWhateverIsSelected() throws Exception {
        PathObject a =
                imageData.getHierarchy().getAnnotationObjects().iterator().next();
        UnmixOutcome first = run(opts("region", "annotations"), new FakeEngine(refs.values()), List.of(a));
        var steps = imageData.getHistoryWorkflow().getSteps();
        String cmd = ((qupath.lib.plugins.workflow.ScriptableWorkflowStep) steps.get(steps.size() - 1)).getScript();
        assertTrue(cmd.contains("regionIds: ['" + a.getID() + "']"), cmd);
        assertTrue(cmd.contains("rerunOf: '" + first.runId() + "'"), cmd);

        // Replayed with nothing selected, as Run for project does.
        UnmixOutcome replay = run(
                opts("region", "annotations", "regionIds", List.of(a.getID().toString()), "rerunOf", first.runId()),
                new FakeEngine(refs.values()),
                List.of());

        assertTrue(replay.isComplete(), replay.toString());
        assertEquals(first.outputEntryId(), replay.outputEntryId());
        assertTrue(record(replay).rerunCheck.startsWith("SAME"), record(replay).rerunCheck);
    }

    @Test
    void aRerunFromTheRunsCopyOfTheReferencesUpdatesTheSameEntry() throws Exception {
        UnmixOutcome first = run(opts(), new FakeEngine(refs.values()), List.of());
        String copy = "unmixing/runs/" + first.runId() + "/references.json";

        UnmixOutcome again = UnmixingScripts.createJob(
                        project,
                        entry,
                        imageData,
                        copy,
                        opts("trigger", "rerun"),
                        List.of(),
                        new FakeEngine(refs.values()))
                .run()
                .images()
                .get(0);

        assertEquals(first.outputEntryId(), again.outputEntryId(), "the rerun added a new entry");
        assertEquals("bands_32ch.ome.tif [unmixed: egfp_mcherry]", again.outputEntryName());
        assertTrue(again.outputFile().contains("__egfp_mcherry__"), again.outputFile());

        // A rerun of the rerun (its record names a run copy as the file) keeps the name too.
        String copy2 = "unmixing/runs/" + again.runId() + "/references.json";
        UnmixOutcome third = UnmixingScripts.createJob(
                        project,
                        entry,
                        imageData,
                        copy2,
                        opts("trigger", "rerun"),
                        List.of(),
                        new FakeEngine(refs.values()))
                .run()
                .images()
                .get(0);
        assertEquals(first.outputEntryId(), third.outputEntryId());
    }

    @Test
    void aRegionRunCoversTheAnnotationsBoundingBoxWithZerosOutside() throws Exception {
        List<PathObject> region = new ArrayList<>(imageData.getHierarchy().getAnnotationObjects());
        FakeEngine engine = new FakeEngine(refs.values());
        UnmixImageJob job = UnmixingScripts.createJob(
                project,
                entry,
                imageData,
                refsName,
                opts("region", "annotations", "normalization", "none"),
                region,
                engine);

        UnmixOutcome outcome = job.run().images().get(0);

        assertTrue(outcome.isComplete(), outcome.toString());
        var out = project.getImageList().stream()
                .filter(UnmixedEntry::isOutput)
                .findFirst()
                .orElseThrow();
        ImageData<BufferedImage> d = out.readImageData();
        ImageServer<BufferedImage> s = d.getServer();
        assertEquals(530, s.getWidth()); // x 20..550
        assertEquals(430, s.getHeight()); // y 20..450
        BufferedImage inside = s.readRegion(RegionRequest.createInstance(s.getPath(), 1, 50, 50, 1, 1));
        assertEquals(1000, inside.getRaster().getSampleDouble(0, 0, 0), 1.0);
        BufferedImage outside = s.readRegion(RegionRequest.createInstance(s.getPath(), 1, 300, 200, 1, 1));
        for (int b = 0; b < 3; b++) {
            assertEquals(0.0, outside.getRaster().getSampleDouble(0, 0, b), 0.0);
        }
        // Annotations shifted into the new image's frame.
        var copied = d.getHierarchy().getAnnotationObjects().stream()
                .filter(p -> "EGFP region".equals(p.getName()))
                .findFirst()
                .orElseThrow();
        assertEquals(0.0, copied.getROI().getBoundsX(), 1e-9);
        assertEquals(0.0, copied.getROI().getBoundsY(), 1e-9);
        assertEquals(job.server().tileCount(), job.server().tilesComputed());
        s.close();
    }

    @Test
    void cancelHalfwayLeavesNoFilesAndRecordsCanceled() throws Exception {
        // 2000 x 530 at 512: 4 x 2 tiles, so tiles remain after those in flight.
        Path wideFile = tmp.resolve("images/wide_32ch.ome.tif");
        try (var server = new BandsServer(refs.values(), refs.nChannels(), 0.2, 2000, H)) {
            new OMEPyramidWriter.Builder(server)
                    .downsamples(1.0)
                    .tileSize(256)
                    .channelsInterleaved()
                    .uncompressed()
                    .build()
                    .writeSeries(wideFile.toString());
        }
        ImageServer<BufferedImage> wideServer = ImageServers.buildServer(wideFile.toUri());
        ProjectImageEntry<BufferedImage> wide = project.addImage(wideServer.getBuilder());
        wide.setImageName("wide_32ch.ome.tif");
        ImageData<BufferedImage> wideData = new ImageData<>(wideServer);
        wide.saveImageData(wideData);
        project.syncChanges();
        int entriesBefore = project.getImageList().size();
        ListAppender<ILoggingEvent> errors = new ListAppender<>();
        errors.start();
        Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        root.addAppender(errors);

        CountDownLatch secondTile = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        FakeEngine engine = new FakeEngine(refs.values()) {
            @Override
            float[][] solve(float[] chw, int c, int h, int w) throws IOException {
                if (tiles.get() >= 2) {
                    secondTile.countDown();
                    try {
                        // Stand-in for an uninterruptible LUMIC call: only the restart ends it.
                        if (!released.await(30, TimeUnit.SECONDS)) {
                            throw new IOException("never released");
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException("interrupted", e);
                    }
                    throw new IOException("Python process restarted");
                }
                return super.solve(chw, c, h, w);
            }

            @Override
            public void cancelRunning() {
                super.cancelRunning();
                released.countDown();
            }
        };
        UnmixImageJob job =
                UnmixingScripts.createJob(project, wide, wideData, refsName, opts("workers", 1), List.of(), engine);
        Thread canceler = new Thread(() -> {
            try {
                secondTile.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                return;
            }
            job.cancel();
        });
        canceler.start();

        UnmixOutcome outcome;
        try {
            outcome = job.run().images().get(0);
            canceler.join(10_000);
        } finally {
            root.detachAppender(errors);
            wideServer.close();
        }

        assertEquals(RunRecord.STATUS_CANCELED, outcome.status());
        // Interrupting the writer made it log an error per tile in flight ("Stream Closed").
        List<String> logged = errors.list.stream()
                .filter(e -> e.getLevel().isGreaterOrEqual(Level.ERROR))
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
        assertEquals(List.of(), logged, "errors logged during the cancel");
        assertEquals(1, engine.cancels.get(), "busy processes were not restarted");
        assertTrue(job.server().tilesComputed() < job.server().tileCount(), "every tile ran despite cancel");
        UnmixingPaths paths = UnmixingPaths.forProject(project);
        assertFalse(Files.exists(paths.tempRun(outcome.runId())), "temporary folder left behind");
        try (var files = Files.list(paths.images())) {
            assertEquals(0, files.count(), "partial output left behind");
        }
        assertEquals(entriesBefore, project.getImageList().size(), "an entry was added");
        RunRecord rec = RunRecord.read(paths.runJson(outcome.runId()));
        assertEquals(RunRecord.STATUS_CANCELED, rec.status);
        assertEquals(RunRecord.STATUS_CANCELED, rec.images.get(0).status);
        assertNull(rec.images.get(0).outputFile);
        assertEquals("canceled", RunLog.readIndex(paths).get(0)[4]);
    }

    @Test
    void staleTemporaryFoldersAreRemovedAtTheNextRun() throws Exception {
        UnmixingPaths paths = UnmixingPaths.forProject(project);
        Path stale = paths.tempRun("20260101-000000-abcdef");
        Files.createDirectories(stale);
        Files.writeString(stale.resolve("level0.ome.tif"), "x");

        run(opts(), new FakeEngine(refs.values()), List.of());

        assertFalse(Files.exists(stale));
    }

    @Test
    void aRefusedImageIsRecordedAndNothingIsWritten() throws Exception {
        // A 31-channel copy of the reference set: rule E3 refuses the 32-channel image.
        var json = com.google.gson.JsonParser.parseString(Files.readString(refs.path()))
                .getAsJsonObject();
        for (var row : json.getAsJsonObject("values").getAsJsonArray("data")) {
            row.getAsJsonArray().remove(31);
        }
        json.getAsJsonObject("wavelengths_nm").getAsJsonArray("data").remove(31);
        json.getAsJsonObject("detection_bands_nm").getAsJsonArray("data").remove(31);
        json.getAsJsonObject("provenance").remove("image");
        Path shortRefs = UnmixingPaths.forProject(project).references().resolve("short.json");
        Files.writeString(shortRefs, json.toString());
        FakeEngine engine = new FakeEngine(refs.values());

        UnmixImageJob job =
                UnmixingScripts.createJob(project, entry, imageData, "short.json", opts(), List.of(), engine);
        UnmixOutcome outcome = job.run().images().get(0);

        assertEquals(RunRecord.STATUS_SKIPPED, outcome.status());
        assertTrue(outcome.message().contains("31"), outcome.message());
        assertEquals(0, engine.tiles.get());
        assertNull(job.server());
        assertEquals(1, project.getImageList().size());
        RunRecord rec = RunRecord.read(UnmixingPaths.forProject(project).runJson(outcome.runId()));
        assertEquals(RunRecord.STATUS_SKIPPED, rec.status, "nothing failed: the only image was refused");
        assertEquals(RunRecord.STATUS_SKIPPED, rec.images.get(0).status);
        assertEquals("E3", rec.preflight.get(0).get("code"));
    }

    @Test
    void imagesWhoseNamesShareTheirStartGetTheirOwnOutputFiles() throws Exception {
        String prefix = "S26-001234_A1_LuCa_Panel7_PhenoImagerHT_Batch03_2026-11-14_Run2_";
        ProjectImageEntry<BufferedImage> a = addImage(prefix + "[13860,52919]_component_data.tif", 32);
        ProjectImageEntry<BufferedImage> b = addImage(prefix + "[17572,60173]_component_data.tif", 32);
        ProjectImageEntry<BufferedImage> c = addImage("same name.tif", 32);
        ProjectImageEntry<BufferedImage> d = addImage("same name 2.tif", 32);
        d.setImageName("same name.tif");

        BatchOutcome batch = UnmixingScripts.createJob(
                        project,
                        List.of(a, b, c, d).stream()
                                .map(e -> new UnmixImageJob.Target(e, null, null))
                                .toList(),
                        refsName,
                        opts(),
                        new FakeEngine(refs.values()))
                .run();

        assertEquals(RunRecord.STATUS_COMPLETE, batch.status(), batch.toString());
        List<String> files =
                batch.images().stream().map(UnmixOutcome::outputFile).toList();
        assertEquals(4, new java.util.HashSet<>(files).size(), "two images wrote one file: " + files);
        for (String f : files) {
            assertTrue(Files.isRegularFile(Path.of(f)), f);
        }
    }

    /** Adds an image written from the bands server with {@code channels} channels. */
    private ProjectImageEntry<BufferedImage> addImage(String name, int channels) throws Exception {
        return addImage(name, channels, 0.2);
    }

    private ProjectImageEntry<BufferedImage> addImage(String name, int channels, double pixelSize) throws Exception {
        Path file = tmp.resolve("images/" + name);
        try (var s = new BandsServer(refs.values(), channels, pixelSize)) {
            new OMEPyramidWriter.Builder(s)
                    .downsamples(1.0)
                    .tileSize(256)
                    .channelsInterleaved()
                    .uncompressed()
                    .build()
                    .writeSeries(file.toString());
        }
        try (ImageServer<BufferedImage> server = ImageServers.buildServer(file.toUri())) {
            ProjectImageEntry<BufferedImage> e = project.addImage(server.getBuilder());
            e.setImageName(name);
            ImageData<BufferedImage> d = new ImageData<>(server);
            d.getHierarchy()
                    .addObject(PathObjects.createAnnotationObject(
                            ROIs.createRectangleROI(10, 10, 50, 50, ImagePlane.getDefaultPlane()),
                            qupath.lib.objects.classes.PathClass.fromString("Tumor")));
            e.saveImageData(d);
        }
        project.syncChanges();
        return e2(name);
    }

    private ProjectImageEntry<BufferedImage> byId(String id) {
        return project.getImageList().stream()
                .filter(e -> e.getID().equals(id))
                .findFirst()
                .orElseThrow();
    }

    private ProjectImageEntry<BufferedImage> e2(String name) {
        return project.getImageList().stream()
                .filter(e -> e.getImageName().equals(name))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void theRunRecordHoldsTheRegionPlaneAndPythonVersions() throws Exception {
        FakeEngine engine = new FakeEngine(refs.values());
        engine.versions = Map.of("python", "3.12.9", "numpy", "2.3.0", "scipy", "1.16.0", "scikit-learn", "1.7.0");
        PathObject a =
                imageData.getHierarchy().getAnnotationObjects().iterator().next();

        UnmixOutcome outcome = UnmixingScripts.createJob(
                        project,
                        entry,
                        imageData,
                        refsName,
                        opts("region", "annotations", "planes", "current", "z", 0, "t", 0),
                        List.of(a),
                        engine)
                .run()
                .images()
                .get(0);

        RunRecord rec = RunRecord.read(UnmixingPaths.forProject(project).runJson(outcome.runId()));
        assertEquals("annotations", rec.settings.region);
        assertEquals("current", rec.settings.planes);
        assertEquals(0, rec.settings.z);
        assertEquals(0, rec.settings.t);
        assertEquals("3.12.9", rec.software.python);
        assertEquals("2.3.0", rec.software.numpy);
        assertEquals("1.16.0", rec.software.scipy);
        assertEquals("1.7.0", rec.software.scikitLearn);
        String txt = Files.readString(UnmixingPaths.forProject(project).runText(outcome.runId()));
        assertTrue(txt.contains("region annotations"), txt);
        assertTrue(txt.contains("Python 3.12.9"), txt);
    }

    @Test
    void versionsLearnedWhenPythonStartsDuringTheRunAreRecorded() throws Exception {
        // A fresh QuPath: the service knows the versions only once a process has started.
        FakeEngine engine = new FakeEngine(refs.values()) {
            @Override
            public int start(int wanted) {
                versions = Map.of("python", "3.12.16", "numpy", "2.5.5", "scipy", "1.18.1", "scikit-learn", "1.9.1");
                return wanted;
            }
        };

        UnmixOutcome outcome = run(opts(), engine, List.of());

        RunRecord rec = RunRecord.read(UnmixingPaths.forProject(project).runJson(outcome.runId()));
        assertEquals("3.12.16", rec.software.python);
        assertEquals("2.5.5", rec.software.numpy);
        assertEquals("1.18.1", rec.software.scipy);
        assertEquals("1.9.1", rec.software.scikitLearn);
        String txt = Files.readString(UnmixingPaths.forProject(project).runText(outcome.runId()));
        assertTrue(txt.contains("Python 3.12.16 (numpy 2.5.5"), txt);
    }

    @Test
    void unmixingNeedsAProjectAndAnEntry() {
        String refsFile = refs.path().toAbsolutePath().toString();
        IllegalArgumentException noProject = org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> UnmixingScripts.createJob(
                                null, null, imageData, refsFile, opts(), List.of(), new FakeEngine(refs.values()))
                        .run());
        assertTrue(noProject.getMessage().startsWith("Open a project first"), noProject.getMessage());
        IllegalArgumentException noEntry = org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> UnmixingScripts.createJob(
                                project, null, imageData, refsName, opts(), List.of(), new FakeEngine(refs.values()))
                        .run());
        assertTrue(noEntry.getMessage().startsWith("Add the image to the project first"), noEntry.getMessage());
    }

    @Test
    void aGeneratedScriptStopsWhenItsReferenceSetWasChangedSince() throws Exception {
        String script = UnmixingScripts.projectScript(project, List.of(entry.getImageName()), refsName, opts());
        assertTrue(script.contains("referencesSha256: '" + refs.sha256() + "'"), script);
        Map<String, Object> scriptOptions = opts("referencesSha256", refs.sha256(), "trigger", "generated_script");
        // Unchanged: runs.
        assertTrue(run(scriptOptions, new FakeEngine(refs.values()), List.of()).isComplete());

        var json = com.google.gson.JsonParser.parseString(Files.readString(refs.path()))
                .getAsJsonObject();
        var row0 = json.getAsJsonObject("values").getAsJsonArray("data").get(0).getAsJsonArray();
        row0.set(0, new com.google.gson.JsonPrimitive(row0.get(0).getAsDouble() + 0.01));
        Files.writeString(refs.path(), json.toString());

        IllegalArgumentException e = org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class, () -> run(scriptOptions, new FakeEngine(refs.values()), List.of()));
        assertTrue(e.getMessage().startsWith("The reference set egfp_mcherry has changed"), e.getMessage());
    }

    @Test
    void failOnWarningsSkipsOnlyTheImagesWithWarnings() throws Exception {
        addImage("second_32ch.ome.tif", 32);
        addImage("coarse_32ch.ome.tif", 32, 0.5);
        // A copy without the measured-on image, so only the coarse image has a warning (W4).
        var json = com.google.gson.JsonParser.parseString(Files.readString(refs.path()))
                .getAsJsonObject();
        json.getAsJsonObject("provenance").remove("image");
        Files.writeString(UnmixingPaths.forProject(project).references().resolve("plain.json"), json.toString());

        BatchOutcome batch = UnmixingScripts.createJob(
                        project,
                        project.getImageList().stream()
                                .map(e -> new UnmixImageJob.Target(e, null, null))
                                .toList(),
                        "plain.json",
                        opts("failOnWarnings", true),
                        new FakeEngine(refs.values()))
                .run();

        assertEquals(RunRecord.STATUS_PARTIAL, batch.status(), batch.toString());
        assertEquals(2, batch.withStatus("complete").size(), batch.toString());
        UnmixOutcome skipped = batch.withStatus("skipped").get(0);
        assertEquals("coarse_32ch.ome.tif", skipped.imageName());
        assertTrue(skipped.message().contains("W4"), skipped.message());
    }

    @Test
    void imagesTheCheckRefusesDoNotFormTheMajority() throws Exception {
        addImage("short_a_31ch.ome.tif", 31, 0.5);
        addImage("short_b_31ch.ome.tif", 31, 0.5);

        var report = UnmixingScripts.check(project, null, refsName);

        assertEquals(2, report.refusedImages().size(), report.toText());
        assertTrue(
                report.rows().stream()
                        .filter(r -> "bands_32ch.ome.tif".equals(r.image()))
                        .noneMatch(r -> List.of("W3", "W4", "W5").contains(r.code())),
                report.toText());
    }

    @Test
    void anUnmixedOutputNamedInACheckIsRefused() throws Exception {
        UnmixOutcome first = run(opts(), new FakeEngine(refs.values()), List.of());

        var report = UnmixingScripts.check(project, List.of(first.outputEntryName()), refsName);

        assertEquals(List.of(first.outputEntryName()), report.refusedImages(), report.toText());
        assertTrue(report.codes().contains("E7"), report.toText());
    }

    @Test
    void theWriterReadsWithTwoThreadsMoreThanThereAreProcesses() {
        assertEquals(6, UnmixImageJob.writerThreads(4));
        assertEquals(3, UnmixImageJob.writerThreads(1));
        assertEquals(3, UnmixImageJob.writerThreads(0));
    }

    @Test
    void noMoreProcessesStartThanTheImageHasTiles() throws Exception {
        FakeEngine engine = new FakeEngine(refs.values());

        run(opts("workers", 8), engine, List.of());

        // 600 x 530 at 512: 4 tiles.
        assertEquals(4, engine.wanted);
    }

    @Test
    void aPreviewIsLoggedInTheProjectWithoutWritingAnImage() throws Exception {
        UnmixingScripts.preview(
                project,
                imageData,
                refsName,
                opts("normalization", "none"),
                qupath.lib.regions.ImageRegion.createInstance(0, 0, 200, 100, 0, 0),
                null,
                null,
                null,
                new FakeEngine(refs.values()));

        UnmixingPaths paths = UnmixingPaths.forProject(project);
        List<String[]> index = RunLog.readIndex(paths);
        assertEquals(1, index.size(), "no log row for the preview");
        assertEquals(RunRecord.KIND_PREVIEW, index.get(0)[1]);
        RunRecord rec = RunRecord.read(paths.runJson(index.get(0)[0]));
        assertEquals("bands_32ch.ome.tif", rec.build.imageName);
        assertEquals("none", rec.options.get("normalization"));
        assertEquals(refs.sha256(), rec.references.sha256);
        assertTrue(rec.build.result.startsWith("relative residual"), rec.build.result);
        try (var files = Files.list(paths.images())) {
            assertEquals(0, files.count(), "the preview wrote an image");
        }
    }

    @Test
    void measuredAnnotationsNameTheRunInTheirMetadata() throws Exception {
        PathObject a =
                imageData.getHierarchy().getAnnotationObjects().iterator().next();

        UnmixOutcome o = run(
                opts("output", "measurements", "region", "annotations", "normalization", "L2"),
                new FakeEngine(refs.values()),
                List.of(a));

        assertTrue(o.isComplete(), o.toString());
        assertEquals(o.runId(), a.getMetadata().get(UnmixedEntry.KEY_RUN));
        assertEquals(refs.sha256(), a.getMetadata().get(UnmixedEntry.KEY_REFERENCES_SHA));
        assertEquals("L2", a.getMetadata().get(UnmixedEntry.KEY_NORMALIZATION));
    }

    @Test
    void checkOfEveryImageSkipsUnmixedOutputsAsUnmixProjectDoes() throws Exception {
        ProjectImageEntry<BufferedImage> output = addImage("bands_32ch_unmixed_output.ome.tif", 32);
        output.getMetadata().put(UnmixedEntry.KEY_KIND, UnmixedEntry.VALUE_KIND);

        var report = UnmixingScripts.check(project, null, refsName);

        assertEquals(List.of("bands_32ch.ome.tif"), report.imageNames(), report.toText());
    }

    @Test
    void aProjectRunUnmixesTheGoodImagesAndSkipsTheRefusedOneWithItsReason() throws Exception {
        addImage("second_32ch.ome.tif", 32);
        addImage("short_31ch.ome.tif", 31);
        FakeEngine engine = new FakeEngine(refs.values());

        BatchOutcome batch = UnmixingScripts.createJob(
                        project,
                        project.getImageList().stream()
                                .map(e -> new UnmixImageJob.Target(e, null, null))
                                .toList(),
                        refsName,
                        opts(),
                        engine)
                .run();

        assertEquals(RunRecord.STATUS_PARTIAL, batch.status(), batch.toString());
        assertEquals(2, batch.withStatus("complete").size(), batch.toString());
        UnmixOutcome refused = batch.withStatus("skipped").get(0);
        assertEquals("short_31ch.ome.tif", refused.imageName());
        assertTrue(refused.message().contains("31 channels"), refused.message());
        RunRecord rec = RunRecord.read(UnmixingPaths.forProject(project).runJson(batch.runId()));
        assertEquals(3, rec.images.size());
        assertTrue(
                rec.preflight.stream()
                        .anyMatch(r -> "E3".equals(r.get("code")) && "short_31ch.ome.tif".equals(r.get("image"))),
                rec.preflight.toString());
        assertEquals(5, project.getImageList().size());
        // The two outputs hold the same pixels: same source pixels, same settings.
        assertEquals(rec.images.get(0).pixelSha256, rec.images.get(1).pixelSha256);
        assertNotNull(rec.images.get(0).saturationSample);

        // Each source got a runnable workflow step, saved with its data.
        var steps =
                e2("second_32ch.ome.tif").readImageData().getHistoryWorkflow().getSteps();
        var step = steps.get(steps.size() - 1);
        assertEquals(UnmixImageJob.WORKFLOW_STEP_NAME, step.getName());
        String cmd = ((qupath.lib.plugins.workflow.ScriptableWorkflowStep) step).getScript();
        assertTrue(
                cmd.startsWith("qupath.ext.unmixing.scripting.UnmixingScripts.unmixImage(getCurrentImageData(), "),
                cmd);
        assertTrue(cmd.contains("runs/" + batch.runId() + "/references.json"), cmd);

        // A second run over the whole project (names null) leaves the outputs alone.
        BatchOutcome again = UnmixingScripts.createJob(
                        project,
                        project.getImageList().stream()
                                .map(e -> new UnmixImageJob.Target(e, null, null))
                                .toList(),
                        refsName,
                        opts(),
                        new FakeEngine(refs.values()))
                .run();
        long outputsSkipped = again.images().stream()
                .filter(o -> o.message() != null && o.message().contains("an unmixed image"))
                .count();
        assertEquals(2, outputsSkipped, again.toString());
        assertEquals(5, project.getImageList().size(), "refreshed, not added");
        RunRecord rec2 = RunRecord.read(UnmixingPaths.forProject(project).runJson(again.runId()));
        assertEquals(rec.images.get(0).pixelSha256, rec2.images.get(0).pixelSha256, "same pixels on a repeat run");
    }

    @Test
    void aClassRegionUsesEachImagesAnnotationsOfThatClass() throws Exception {
        addImage("second_32ch.ome.tif", 32);
        FakeEngine engine = new FakeEngine(refs.values());

        BatchOutcome batch = UnmixingScripts.createJob(
                        project,
                        List.of(
                                new UnmixImageJob.Target(entry, null, null),
                                new UnmixImageJob.Target(e2("second_32ch.ome.tif"), null, null)),
                        refsName,
                        opts("region", "annotations", "regionClass", "Tumor"),
                        engine)
                .run();

        // The first image has no Tumor annotation: that image fails with the reason, the second runs.
        assertEquals(RunRecord.STATUS_PARTIAL, batch.status(), batch.toString());
        assertTrue(batch.images().get(0).message().contains("No annotations of class Tumor"), batch.toString());
        var out = project.getImageList().stream()
                .filter(UnmixedEntry::isOutput)
                .findFirst()
                .orElseThrow();
        try (var s = out.getServerBuilder().build()) {
            assertEquals(50, s.getWidth());
            assertEquals(50, s.getHeight());
        }
    }

    private static List<String> channelNames(ImageServer<?> s) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < s.nChannels(); i++) {
            names.add(s.getChannel(i).getName());
        }
        return names;
    }

    /** Adds an annotation to the entry's saved data, as a user who opens the image and saves does. */
    private static void saveUserAnnotation(ProjectImageEntry<BufferedImage> e, String name) throws IOException {
        ImageData<BufferedImage> d = e.readImageData();
        try {
            PathObject added = PathObjects.createAnnotationObject(
                    ROIs.createRectangleROI(200, 200, 40, 40, ImagePlane.getDefaultPlane()));
            added.setName(name);
            d.getHierarchy().addObject(added);
            e.saveImageData(d);
        } finally {
            try {
                d.getServer().close();
            } catch (Exception ex) {
                throw new IOException(ex);
            }
        }
    }

    private static List<String> annotationNames(ImageData<BufferedImage> d) {
        return d.getHierarchy().getAnnotationObjects().stream()
                .map(PathObject::getName)
                .toList();
    }

    @Test
    void annotationsSavedWhileABatchImageIsUnmixedSurviveItsSave() throws Exception {
        ProjectImageEntry<BufferedImage> other = addImage("other_32ch.ome.tif", 32);
        AtomicInteger saved = new AtomicInteger();
        FakeEngine engine = new FakeEngine(refs.values()) {
            @Override
            float[][] solve(float[] chw, int c, int h, int w) throws IOException {
                if (saved.getAndIncrement() == 0) {
                    saveUserAnnotation(other, "Drawn during the run");
                }
                return super.solve(chw, c, h, w);
            }
        };

        BatchOutcome batch = UnmixingScripts.createJob(
                        project, List.of(new UnmixImageJob.Target(other, null, null)), refsName, opts(), engine)
                .run();

        assertTrue(batch.images().get(0).isComplete(), batch.toString());
        ImageData<BufferedImage> after = other.readImageData();
        try {
            assertTrue(
                    annotationNames(after).contains("Drawn during the run"),
                    annotationNames(after).toString());
            var steps = after.getHistoryWorkflow().getSteps();
            assertFalse(steps.isEmpty(), "the workflow step is saved with the image");
            assertEquals(
                    UnmixImageJob.WORKFLOW_STEP_NAME,
                    steps.get(steps.size() - 1).getName());
        } finally {
            after.getServer().close();
        }
    }

    @Test
    void annotationsSavedWhileABatchImageIsMeasuredSurviveAndTheMeasurementsAreSaved() throws Exception {
        ProjectImageEntry<BufferedImage> other = addImage("other_32ch.ome.tif", 32);
        FakeEngine engine = new FakeEngine(refs.values()) {
            @Override
            public UnmixResult measure(ImageData<BufferedImage> d, PathObject a, ReferenceSet r, String norm) {
                try {
                    saveUserAnnotation(other, "Drawn during the run");
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
                return super.measure(d, a, r, norm);
            }
        };

        BatchOutcome batch = UnmixingScripts.createJob(
                        project,
                        List.of(new UnmixImageJob.Target(other, null, null)),
                        refsName,
                        opts("output", "measurements", "region", "annotations", "regionClass", "Tumor"),
                        engine)
                .run();

        assertTrue(batch.images().get(0).isComplete(), batch.toString());
        ImageData<BufferedImage> after = other.readImageData();
        try {
            assertTrue(
                    annotationNames(after).contains("Drawn during the run"),
                    annotationNames(after).toString());
            PathObject tumor = after.getHierarchy().getAnnotationObjects().stream()
                    .filter(a -> a.getPathClass() != null)
                    .findFirst()
                    .orElseThrow();
            assertEquals(1.0, tumor.getMeasurements().get(UnmixResult.PREFIX + "EGFP mean abundance"));
            assertEquals(batch.runId(), tumor.getMetadata().get(UnmixedEntry.KEY_RUN));
            assertFalse(after.getHistoryWorkflow().getSteps().isEmpty());
        } finally {
            after.getServer().close();
        }
    }

    @Test
    void anImageOpenInAnyViewerRunsOnItsOpenData() throws Exception {
        ProjectImageEntry<BufferedImage> other = addImage("other_32ch.ome.tif", 32);
        ProjectImageEntry<BufferedImage> third = addImage("third_32ch.ome.tif", 32);
        ImageData<BufferedImage> mainViewer = entry.readImageData();
        ImageData<BufferedImage> secondViewer = other.readImageData();
        try {
            List<ImageData<BufferedImage>> open = new ArrayList<>();
            open.add(mainViewer);
            open.add(null); // a viewer with no image
            open.add(secondViewer);

            List<UnmixImageJob.Target> targets =
                    UnmixImageJob.projectTargets(project, List.of(entry, other, third), open);

            assertEquals(
                    List.of(entry, other, third),
                    targets.stream().map(UnmixImageJob.Target::entry).toList());
            assertTrue(targets.get(0).imageData() == mainViewer);
            assertTrue(targets.get(1).imageData() == secondViewer, "open in a second viewer: not saved behind it");
            assertNull(targets.get(2).imageData());
        } finally {
            mainViewer.getServer().close();
            secondViewer.getServer().close();
        }
    }

    @Test
    void measurementsOfAnAnnotationDeletedDuringTheRunAreReportedNotSaved() {
        PathObject kept =
                PathObjects.createAnnotationObject(ROIs.createRectangleROI(0, 0, 10, 10, ImagePlane.getDefaultPlane()));
        PathObject deleted = PathObjects.createAnnotationObject(
                ROIs.createRectangleROI(20, 0, 10, 10, ImagePlane.getDefaultPlane()));
        for (PathObject p : List.of(kept, deleted)) {
            p.getMeasurements().put(UnmixResult.PREFIX + "EGFP mean abundance", 3.5);
            p.getMeasurements().put("Area px^2", 100.0);
            p.getMetadata().put(UnmixedEntry.KEY_RUN, "run-1");
        }
        PathObject savedCopy = PathObjects.createAnnotationObject(kept.getROI());
        savedCopy.setID(kept.getID());

        List<String> missing = UnmixImageJob.copyMeasured(List.of(kept, deleted), List.of(savedCopy));

        assertEquals(List.of(deleted.getID().toString()), missing);
        assertEquals(3.5, savedCopy.getMeasurements().get(UnmixResult.PREFIX + "EGFP mean abundance"));
        assertFalse(savedCopy.getMeasurements().containsKey("Area px^2"));
        assertEquals("run-1", savedCopy.getMetadata().get(UnmixedEntry.KEY_RUN));
    }

    /** The entry, except that saving its image data fails as on a full disk. */
    @SuppressWarnings("unchecked")
    static ProjectImageEntry<BufferedImage> saveFails(ProjectImageEntry<BufferedImage> real) {
        return (ProjectImageEntry<BufferedImage>) java.lang.reflect.Proxy.newProxyInstance(
                ProjectImageEntry.class.getClassLoader(), new Class<?>[] {ProjectImageEntry.class}, (p, m, args) -> {
                    if ("saveImageData".equals(m.getName())) {
                        throw new IOException("No space left on device");
                    }
                    try {
                        return m.invoke(real, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    /** The project, except that the data of every entry it adds from now on cannot be saved. */
    @SuppressWarnings("unchecked")
    static Project<BufferedImage> addedEntriesFailToSave(Project<BufferedImage> real) {
        return (Project<BufferedImage>) java.lang.reflect.Proxy.newProxyInstance(
                Project.class.getClassLoader(), new Class<?>[] {Project.class}, (p, m, args) -> {
                    try {
                        Object out = m.invoke(real, args);
                        if ("addImage".equals(m.getName())) {
                            return saveFails((ProjectImageEntry<BufferedImage>) out);
                        }
                        return out;
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private static void assertEveryEntryHasItsFile(Project<BufferedImage> project) throws IOException {
        for (ProjectImageEntry<BufferedImage> e : project.getImageList()) {
            for (URI uri : e.getURIs()) {
                assertTrue(Files.exists(Path.of(uri)), e.getImageName() + " points to a missing file: " + uri);
            }
        }
    }

    @Test
    void aFailedSaveOfTheSourceImageLeavesTheNewEntryItsFile() throws Exception {
        ProjectImageEntry<BufferedImage> other = addImage("other_32ch.ome.tif", 32);

        BatchOutcome batch = UnmixingScripts.createJob(
                        project,
                        List.of(new UnmixImageJob.Target(saveFails(other), null, null)),
                        refsName,
                        opts(),
                        new FakeEngine(refs.values()))
                .run();

        UnmixOutcome o = batch.images().get(0);
        assertFalse(o.isComplete(), o.toString());
        assertTrue(o.message().contains("No space left on device"), o.toString());
        assertEveryEntryHasItsFile(project);
        RunRecord.ImageResult rec = RunRecord.read(
                        UnmixingPaths.forProject(project).runJson(batch.runId()))
                .images
                .get(0);
        assertNotNull(rec.outputEntryId, "the record names the entry that was added");
        assertNotNull(rec.outputFile, "the record names the file that was kept");
    }

    @Test
    void aNewEntryWhoseDataCannotBeSavedIsRemovedFromTheProject() throws Exception {
        Project<BufferedImage> failing = addedEntriesFailToSave(project);
        int before = project.getImageList().size();
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put(UnmixedEntry.KEY_RUN, "run-1");
        metadata.put(UnmixedEntry.KEY_REFERENCE_SET, refsName);

        IOException e = org.junit.jupiter.api.Assertions.assertThrows(
                IOException.class,
                () -> UnmixedEntry.addOrRefresh(
                        failing,
                        entry,
                        List.of(),
                        tmp.resolve("images/bands_32ch.ome.tif"),
                        "bands unmixed",
                        metadata,
                        false));

        assertTrue(e.getMessage().contains("No space left on device"), e.toString());
        assertEquals(before, project.getImageList().size(), "no entry is left for an image that was not saved");
    }

    /** The project, except that writing the project file fails, and (optionally) saving existing entries' data. */
    @SuppressWarnings("unchecked")
    private static Project<BufferedImage> updateFails(Project<BufferedImage> real, boolean atEntrySave) {
        return (Project<BufferedImage>) java.lang.reflect.Proxy.newProxyInstance(
                Project.class.getClassLoader(), new Class<?>[] {Project.class}, (p, m, args) -> {
                    if ("syncChanges".equals(m.getName())) {
                        throw new IOException("No space left on device");
                    }
                    try {
                        Object out = m.invoke(real, args);
                        if (atEntrySave && "getImageList".equals(m.getName())) {
                            return ((List<ProjectImageEntry<BufferedImage>>) out)
                                    .stream().map(UnmixImageJobTest::saveFails).toList();
                        }
                        return out;
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private Map<String, String> outputMetadata(String run) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(UnmixedEntry.KEY_KIND, UnmixedEntry.VALUE_KIND);
        m.put(UnmixedEntry.KEY_SOURCE_ID, entry.getID());
        m.put(UnmixedEntry.KEY_REFERENCE_SET, refsName);
        m.put(UnmixedEntry.KEY_FINGERPRINT, "same-fingerprint");
        m.put(UnmixedEntry.KEY_RUN, run);
        return m;
    }

    private void aFailedRefreshLeavesTheEntryAsItWas(boolean atEntrySave) throws Exception {
        Path first = tmp.resolve("images/unmixed_first.ome.tif");
        Path second = tmp.resolve("images/unmixed_second.ome.tif");
        Files.copy(tmp.resolve("images/bands_32ch.ome.tif"), first);
        Files.copy(first, second);
        PathObject kept =
                PathObjects.createAnnotationObject(ROIs.createRectangleROI(5, 5, 20, 20, ImagePlane.getDefaultPlane()));
        ProjectImageEntry<BufferedImage> out = UnmixedEntry.addOrRefresh(
                        project, entry, List.of(kept), first, "bands unmixed", outputMetadata("run-1"), true)
                .entry();
        Path dataFile = out.getEntryPath().resolve("data.qpdata");
        byte[] savedData = Files.readAllBytes(dataFile);
        PathObject extra = PathObjects.createAnnotationObject(
                ROIs.createRectangleROI(50, 50, 20, 20, ImagePlane.getDefaultPlane()));

        IOException e = org.junit.jupiter.api.Assertions.assertThrows(
                IOException.class,
                () -> UnmixedEntry.addOrRefresh(
                        updateFails(project, atEntrySave),
                        entry,
                        List.of(kept, extra),
                        second,
                        "bands unmixed again",
                        outputMetadata("run-2"),
                        true));

        assertTrue(e.getMessage().contains("No space left on device"), e.toString());
        assertEquals(
                List.of(first),
                out.getURIs().stream().map(Path::of).toList(),
                "the entry still opens the earlier file");
        assertEquals("run-1", out.getMetadata().get(UnmixedEntry.KEY_RUN));
        assertEquals("bands unmixed", out.getImageName());
        org.junit.jupiter.api.Assertions.assertArrayEquals(
                savedData, Files.readAllBytes(dataFile), "the entry's saved data is as before");
        try (var files = Files.list(out.getEntryPath())) {
            assertEquals(
                    List.of(),
                    files.map(f -> f.getFileName().toString())
                            .filter(n -> n.contains(".before-"))
                            .toList(),
                    "no backup copies are left");
        }
        ImageData<BufferedImage> reopened = out.readImageData();
        try {
            assertEquals(1, reopened.getHierarchy().getAnnotationObjects().size());
            assertEquals(W, reopened.getServer().getWidth());
        } finally {
            reopened.getServer().close();
        }
    }

    @Test
    void aRefreshWhoseProjectFileCannotBeWrittenLeavesTheEntryOnItsEarlierFile() throws Exception {
        aFailedRefreshLeavesTheEntryAsItWas(false);
    }

    @Test
    void aRefreshWhoseDataCannotBeSavedLeavesTheEntryAsItWas() throws Exception {
        aFailedRefreshLeavesTheEntryAsItWas(true);
    }

    /** Exact least squares for two components, with L1 scaling when asked. */
    static class FakeEngine implements UnmixImageJob.Engine {
        final double[][] basis;
        final AtomicInteger tiles = new AtomicInteger();
        final AtomicInteger cancels = new AtomicInteger();
        UnmixingSettings settings;
        Map<String, String> versions = Map.of();

        FakeEngine(double[][] basis) {
            this.basis = basis;
        }

        /** What {@link #remixScore} returns; null = this engine computes none. */
        RemixScore remix;

        volatile double[][] remixPixels;

        @Override
        public RemixScore remixScore(
                double[][] pixels, double[][] basis, List<String> names, UnmixingSettings settings) {
            remixPixels = pixels;
            return remix;
        }

        volatile int wanted;

        @Override
        public int start(int wanted) {
            this.wanted = wanted;
            return wanted;
        }

        @Override
        public TileUnmixer unmixer(double[][] b, UnmixingSettings s) {
            settings = s;
            return (chw, c, h, w) -> {
                tiles.incrementAndGet();
                float[][] bands = solve(chw, c, h, w);
                long n = (long) h * w;
                TileUnmixer.RlCounts rl = s.richardsonLucy()
                        ? new TileUnmixer.RlCounts(n, 10 * n, 12, 1, 2, 0, 0, 0, 0, Double.NaN, null)
                        : TileUnmixer.RlCounts.NONE;
                return new TileUnmixer.Result(
                        bands,
                        new TileUnmixer.TileStats(n, 0, 0, 0, 0, 1, "Java stand-in", TileUnmixer.GpuCheck.NONE, rl));
            };
        }

        float[][] solve(float[] chw, int c, int h, int w) throws IOException {
            double[] s0 = basis[0];
            double[] s1 = basis[1];
            double n0 = 1;
            double n1 = 1;
            if ("L1".equals(settings.normalization())) {
                n0 = sum(s0);
                n1 = sum(s1);
            }
            double a = dot(s0, s0) / (n0 * n0);
            double b = dot(s0, s1) / (n0 * n1);
            double d = dot(s1, s1) / (n1 * n1);
            double det = a * d - b * b;
            int n = h * w;
            float[][] out = new float[3][n];
            for (int i = 0; i < n; i++) {
                double y0 = 0;
                double y1 = 0;
                double xx = 0;
                for (int ch = 0; ch < c; ch++) {
                    double x = chw[ch * n + i];
                    y0 += x * s0[ch] / n0;
                    y1 += x * s1[ch] / n1;
                    xx += x * x;
                }
                double c0 = (d * y0 - b * y1) / det;
                double c1 = (a * y1 - b * y0) / det;
                out[0][i] = (float) c0;
                out[1][i] = (float) c1;
                double fit = c0 * y0 + c1 * y1; // |proj|^2 for least squares
                out[2][i] = (float) Math.sqrt(Math.max(0, xx - fit) / c);
            }
            return out;
        }

        private static double dot(double[] p, double[] q) {
            double s = 0;
            for (int i = 0; i < p.length; i++) {
                s += p[i] * q[i];
            }
            return s;
        }

        private static double sum(double[] p) {
            double s = 0;
            for (double v : p) {
                s += Math.abs(v);
            }
            return s;
        }

        @Override
        public UnmixResult measure(ImageData<BufferedImage> d, PathObject a, ReferenceSet r, String norm) {
            UnmixResult res = new UnmixResult(List.of("EGFP", "mCherry"), List.of(1.0, 2.0), 100, 0, 0.01, "test");
            try (var ml = a.getMeasurementList()) {
                res.measurements().forEach(ml::put);
            }
            return res;
        }

        @Override
        public void cancelRunning() {
            cancels.incrementAndGet();
        }

        @Override
        public void finish() {}

        @Override
        public String lumicVersion() {
            return "0.1.0-test";
        }

        @Override
        public Map<String, String> pythonVersions() {
            return versions;
        }
    }

    /** 32-channel uint16 source with the three harness bands across x. */
    static final class BandsServer extends AbstractTileableImageServer {
        private final double[][] refs;
        private final ImageServerMetadata metadata;

        BandsServer(double[][] refs) {
            this(refs, refs[0].length);
        }

        /** Only the first {@code channels} channels (a short image for rule E3). */
        BandsServer(double[][] refs, int nChannels) {
            this(refs, nChannels, 0.2);
        }

        /** With another pixel size (rule W4). */
        BandsServer(double[][] refs, int nChannels, double pixelSize) {
            this(refs, nChannels, pixelSize, W, H);
        }

        /** Of another size. */
        BandsServer(double[][] refs, int nChannels, double pixelSize, int width, int height) {
            this.refs = new double[refs.length][];
            for (int k = 0; k < refs.length; k++) {
                this.refs[k] = java.util.Arrays.copyOf(refs[k], nChannels);
            }
            List<ImageChannel> channels = new ArrayList<>();
            for (int c = 0; c < this.refs[0].length; c++) {
                channels.add(ImageChannel.getInstance("Ch" + c, ImageChannel.getDefaultChannelColor(c)));
            }
            metadata = new ImageServerMetadata.Builder(
                            BandsServer.class, "bands" + nChannels + "-" + width + "x" + height, width, height)
                    .pixelType(PixelType.UINT16)
                    .channels(channels)
                    .rgb(false)
                    .pixelSizeMicrons(pixelSize, pixelSize)
                    .preferredTileSize(256, 256)
                    .levelsFromDownsamples(1.0)
                    .build();
        }

        @Override
        protected BufferedImage readTile(TileRequest t) {
            int w = t.getTileWidth();
            int h = t.getTileHeight();
            int c = refs[0].length;
            short[][] banks = new short[c][w * h];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    double[] ab = BANDS[Math.min(2, (t.getImageX() + x) / 200)];
                    for (int ch = 0; ch < c; ch++) {
                        banks[ch][y * w + x] = (short) Math.round(ab[0] * refs[0][ch] + ab[1] * refs[1][ch]);
                    }
                }
            }
            WritableRaster raster = Raster.createWritableRaster(
                    new BandedSampleModel(DataBuffer.TYPE_USHORT, w, h, c), new DataBufferUShort(banks, w * h), null);
            return new BufferedImage(
                    ColorModelFactory.createColorModel(PixelType.UINT16, metadata.getChannels()), raster, false, null);
        }

        @Override
        protected ServerBuilder<BufferedImage> createServerBuilder() {
            return null;
        }

        @Override
        protected String createID() {
            return "bands-test-" + refs[0].length + "-" + metadata.getWidth() + "x" + metadata.getHeight();
        }

        @Override
        public Collection<URI> getURIs() {
            return List.of();
        }

        @Override
        public String getServerType() {
            return "test";
        }

        @Override
        public ImageServerMetadata getOriginalMetadata() {
            return metadata;
        }
    }
}
