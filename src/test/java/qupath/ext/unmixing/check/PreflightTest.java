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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import qupath.ext.unmixing.check.PreflightReport.Severity;
import qupath.ext.unmixing.run.UnmixingPaths;
import qupath.ext.unmixing.spectra.ReferenceSet;

/** One test per data-check rule (02c section 7), on synthetic image facts. */
class PreflightTest {

    private static final Gson GSON = new GsonBuilder().serializeNulls().create();
    private static final long GB = 1024L * 1024 * 1024;

    @TempDir
    Path tmp;

    // ---------- builders ----------

    private static List<String> nmNames(double... nm) {
        List<String> out = new ArrayList<>();
        for (double v : nm) {
            out.add(String.format(java.util.Locale.ROOT, "%.0f nm", v));
        }
        return out;
    }

    private static final double[] WL4 = {500, 520, 540, 560};

    /** A readable 4-channel UINT16 image, 1000 x 1000, 0.2 um, one plane, no saturation. */
    private static Facts image(String name) {
        return new Facts(name);
    }

    private static final class Facts {
        String name;
        int width = 1000;
        int height = 1000;
        List<String> names = nmNames(WL4);
        double[] wl = WL4.clone();
        String type = "UINT16";
        int bits = 16;
        Double px = 0.2;
        int z = 1;
        int t = 1;
        boolean rgb = false;
        Double sat = 0.0;
        List<String> satChannels = List.of();
        double[] satPerChannel = null;
        String sample = null;
        String error = null;
        String unmixedBy = null;

        Facts(String name) {
            this.name = name;
        }

        Facts channels(List<String> names, double[] wl) {
            this.names = names;
            this.wl = wl;
            return this;
        }

        ImageFacts build() {
            return new ImageFacts(
                    name,
                    "id-" + name,
                    width,
                    height,
                    names.size(),
                    names,
                    wl,
                    wl == null ? null : "channel_names",
                    type,
                    bits,
                    px,
                    z,
                    t,
                    rgb,
                    sat,
                    satChannels,
                    error,
                    sample,
                    unmixedBy,
                    satPerChannel);
        }
    }

    private ReferenceSet refs(String file, double[][] values, double[] wl, double[][] bands, Map<String, Object> image)
            throws IOException {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("format", "lumic-spectrum-collection");
        root.put("version", 1);
        root.put("values", Map.of("dtype", "<f8", "data", values));
        root.put("wavelengths_nm", wl == null ? null : Map.of("dtype", "<f8", "data", wl));
        root.put("detection_bands_nm", bands == null ? null : Map.of("dtype", "<f8", "data", bands));
        List<Map<String, Object>> comps = new ArrayList<>();
        for (int i = 0; i < values.length; i++) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("name", "C" + (i + 1));
            c.put("provenance", Map.of());
            comps.add(c);
        }
        root.put("components", comps);
        root.put("provenance", image == null ? Map.of() : Map.of("image", image));
        Path p = tmp.resolve(file);
        Files.writeString(p, GSON.toJson(root), StandardCharsets.UTF_8);
        return ReferenceSet.read(p);
    }

    /** Two components on the 4 channels of {@link #image}, wavelengths known, no bands. */
    private ReferenceSet refs4() throws IOException {
        return refs("refs4.json", new double[][] {{1, 2, 3, 4}, {4, 3, 2, 1}}, WL4, null, null);
    }

    private static PreflightReport check(ReferenceSet refs, Facts... images) {
        return check(refs, Preflight.Options.defaults(), images);
    }

    private static PreflightReport check(ReferenceSet refs, Preflight.Options opts, Facts... images) {
        List<ImageFacts> list = new ArrayList<>();
        for (Facts f : images) {
            list.add(f.build());
        }
        return Preflight.check(list, refs, opts);
    }

    private static Set<String> codes(PreflightReport r) {
        return r.rows().stream().map(PreflightReport.Row::code).collect(Collectors.toSet());
    }

    private static PreflightReport.Row only(PreflightReport r, String code) {
        List<PreflightReport.Row> rows = r.rows(code);
        assertEquals(1, rows.size(), () -> code + " rows in:\n" + r.toText());
        return rows.get(0);
    }

    // ---------- clean ----------

    @Test
    void matchingImagesPassEveryCheck() throws IOException {
        PreflightReport r = check(refs4(), image("a"), image("b"));
        assertEquals(List.of(), r.rows(), r.toText());
        assertEquals(List.of("a", "b"), r.imagesToRun());
        assertEquals("[OK] 2 images pass every check.", r.toText());
    }

    // ---------- errors ----------

    @Test
    void e7AlreadyUnmixedImagesAreRefusedAndLeaveTheMajorities() throws IOException {
        Facts component = image("component_data.tif");
        component.unmixedBy = "PerkinElmer inForm component data (IsUnmixedComponent=True in the TIFF description)";
        component.px = 0.5;

        PreflightReport r = check(refs4(), image("a"), component, image("b"));

        assertEquals(List.of("component_data.tif"), r.refusedImages(), r.toText());
        assertEquals("E7", r.rows("E7").get(0).code());
        assertTrue(r.rows("E7").get(0).message().contains("IsUnmixedComponent=True"), r.toText());
        assertTrue(r.rows("E7").get(0).message().endsWith("unmix the original acquisition instead."), r.toText());
        assertEquals(1, r.rows().size(), r.toText());
    }

    @Test
    void w7FloatWithoutWavelengthsAndI4FewChannelsWithoutWavelengths() throws IOException {
        Facts floats = image("floats");
        floats.type = "FLOAT32";
        floats.bits = 32;
        floats.channels(List.of("PDL1 (Opal 520)", "CD8 (Opal 540)", "DAPI", "Autofluorescence"), null);
        Facts cubes = image("cubes");
        cubes.channels(List.of("DAPI", "FITC", "CY3", "CY5"), null);

        PreflightReport r = check(refs4(), floats, cubes);

        assertEquals(
                List.of("floats"),
                r.rows("W7").stream().map(PreflightReport.Row::image).toList(),
                r.toText());
        assertEquals(
                List.of("cubes"),
                r.rows("I4").stream().map(PreflightReport.Row::image).toList(),
                r.toText());
        assertTrue(only(r, "I4").message().startsWith("cubes: 4 channels without wavelengths. If these are filter"));
        assertTrue(r.refusedImages().isEmpty(), r.toText());
    }

    @Test
    void e1RgbImageIsRefused() throws IOException {
        Facts rgb = image("photo");
        rgb.rgb = true;
        rgb.names = List.of("Red", "Green", "Blue");
        rgb.wl = null;
        PreflightReport r = check(refs4(), rgb, image("ok"));
        PreflightReport.Row row = only(r, "E1");
        assertEquals(Severity.ERROR, row.severity());
        assertEquals("photo: RGB image. Unmixing needs one channel per detector band.", row.message());
        assertEquals(List.of("ok"), r.imagesToRun());
    }

    @Test
    void e2SingleChannelIsRefused() throws IOException {
        Facts one = image("mono").channels(List.of("DAPI"), null);
        PreflightReport r = check(refs4(), one);
        assertEquals(Severity.ERROR, only(r, "E2").severity());
        assertTrue(
                only(r, "E2").message().startsWith("mono: 1 channel."),
                only(r, "E2").message());
        assertTrue(r.isRefused("mono"));
    }

    @Test
    void e2SaysWhenTheSlicesMayBeTheChannels() throws IOException {
        Facts stack = image("guo").channels(List.of("Channel 1"), null);
        stack.z = 4;
        PreflightReport r = check(refs4(), stack);
        String msg = only(r, "E2").message();
        assertTrue(msg.startsWith("guo: 1 channel and 4 z-slices, the number of channels in the reference set."), msg);
        assertTrue(msg.contains("Channels stored as z-slices"), msg);
        assertTrue(r.isRefused("guo"));

        Facts series = image("ts").channels(List.of("Channel 1"), null);
        series.t = 4;
        String tMsg = only(check(refs4(), series), "E2").message();
        assertTrue(
                tMsg.startsWith("ts: 1 channel and 4 time points, the number of channels in the reference set."), tMsg);

        Facts other = image("deep").channels(List.of("Channel 1"), null);
        other.z = 7;
        assertEquals(
                "deep: 1 channel. Unmixing needs at least two channels.",
                only(check(refs4(), other), "E2").message(),
                "a z count that does not match the set says nothing about slices");
    }

    @Test
    void e3ChannelCountMismatchRefusesOnlyThatImage() throws IOException {
        Facts three = image("img7").channels(nmNames(500, 520, 540), new double[] {500, 520, 540});
        PreflightReport r = check(refs4(), image("a"), three, image("b"));
        PreflightReport.Row row = only(r, "E3");
        assertEquals("img7", row.image());
        assertEquals(
                "img7: the image has 3 channels but the reference set has 4. References must have the same "
                        + "channels, in the same order, as the image. Try: build references on this image "
                        + "(Reference Spectra), or use a set made with the same detector setup.",
                row.message());
        assertEquals(List.of("a", "b"), r.imagesToRun());
        assertEquals(List.of("img7"), r.refusedImages());
    }

    @Test
    void e4UnreadableReferencesRefuseEveryImage() {
        PreflightReport r = Preflight.checkUnreadableReferences(
                List.of(image("a").build(), image("b").build()),
                "bad.json",
                "expected a complete LUMIC spectrum collection JSON object",
                Preflight.Options.defaults());
        PreflightReport.Row row = only(r, "E4");
        assertEquals(null, row.image());
        assertEquals(
                "Could not read the reference set bad.json: expected a complete LUMIC spectrum collection JSON "
                        + "object. Is it a LUMIC reference file?",
                row.message());
        assertEquals(List.of(), r.imagesToRun());
    }

    @Test
    void e4AllZeroComponentRefusesEveryImage() throws IOException {
        ReferenceSet z = refs("z.json", new double[][] {{1, 2, 3, 4}, {0, 0, 0, 0}}, WL4, null, null);
        PreflightReport r = check(z, image("a"));
        assertEquals(
                "Component C2 is all zeros. Remove it or measure it again.",
                only(r, "E4").message());
        assertTrue(r.isRefused("a"));
    }

    @Test
    void w8MoreComponentsThanChannelsWarnsAndRuns() throws IOException {
        ReferenceSet k5 = refs(
                "k5.json",
                new double[][] {{1, 0, 0, 0}, {0, 1, 0, 0}, {0, 0, 1, 0}, {0, 0, 0, 1}, {1, 1, 1, 1}},
                WL4,
                null,
                null);
        PreflightReport r = check(k5, image("a"));
        assertTrue(r.rows("E4").isEmpty(), r.toText());
        assertEquals(
                "The reference set has 5 components and 4 channels. With more components than channels, many "
                        + "sets of abundances can fit a pixel equally well, so the answer is not unique in general; "
                        + "nonnegative abundances still separate a component that no mix of the others reproduces. "
                        + "Distance of each component from the nearest mix of the others (0 = reproduced exactly, 1 = "
                        + "nothing in common): C1 0.866, C2 0.866, C3 0.866, C4 0.866, C5 0.000. The normalization "
                        + "changes which component gets the light, not only the scale: run Preview with each "
                        + "normalization and prefer the one with the highest mean re-mix score, or try the "
                        + "Richardson-Lucy solver, which depends much less on the normalization. For a unique "
                        + "answer, record more channels than components (a lambda stack).",
                only(r, "W8").message());
        assertTrue(r.rows("I20").isEmpty(), "no solver note for the default solver");
        assertEquals(Severity.WARNING, only(r, "W8").severity());
        assertFalse(r.isRefused("a"), r.toText());
        assertEquals(List.of("a"), r.imagesToRun());
        assertTrue(r.hasWarnings());
    }

    @Test
    void w8WithRichardsonLucySaysHowMuchLessTheNormalizationMatters() throws IOException {
        ReferenceSet k5 = refs(
                "k5.json",
                new double[][] {{1, 0, 0, 0}, {0, 1, 0, 0}, {0, 0, 1, 0}, {0, 0, 0, 1}, {1, 1, 1, 1}},
                WL4,
                null,
                null);
        PreflightReport r = check(k5, new Preflight.Options("all", -1, null).withSolver("rl"), image("a"));
        String w8 = only(r, "W8").message();
        assertTrue(
                w8.contains("C5 0.000. The Richardson-Lucy solver depends much less on the normalization than "
                        + "NNLS does (measured on a " + Preflight.RL_W8_EVIDENCE
                        + "), but its answer is still one of many"),
                w8);
        assertFalse(w8.contains("run Preview with each normalization"), w8);
        assertEquals(Severity.WARNING, only(r, "W8").severity());
        assertFalse(r.isRefused("a"));
    }

    @Test
    void i20NamesTheRichardsonLucySolverAndWhatItNeeds() throws IOException {
        PreflightReport r = check(refs4(), new Preflight.Options("all", -1, null).withSolver("rl"), image("a"));
        PreflightReport.Row row = only(r, "I20");
        assertEquals(Severity.INFO, row.severity());
        assertTrue(row.message().startsWith("Solver: Richardson-Lucy (Poisson maximum likelihood"), row.message());
        assertTrue(row.message().contains("offset or background already subtracted"), row.message());
        assertTrue(check(refs4(), image("a")).rows("I20").isEmpty());
    }

    @Test
    void w9ComponentThatMatchesAMixIsAWarningNotARefusal() throws IOException {
        ReferenceSet k5 = refs(
                "k5.json",
                new double[][] {{1, 0, 0, 0}, {0, 1, 0, 0}, {0, 0, 1, 0}, {0, 0, 0, 1}, {1, 1, 1, 1}},
                WL4,
                null,
                null);
        PreflightReport r = check(k5, image("a"));
        assertEquals(
                "C5: in these 4 channels the pixel values alone cannot tell its light from 0.50 C1 + 0.50 C2 + "
                        + "0.50 C3 + 0.50 C4 (each reference scaled to length 1; distance 0.000). The solver still "
                        + "gives an answer, preferring the fewest components: right where these stains do not "
                        + "overlap, wrong where they do. Its channel is flagged in the run record. To measure it, "
                        + "record more channels (a lambda stack) or image that stain on its own slide; the re-mix "
                        + "score in Preview shows how often it is confused.",
                only(r, "W9").message());
        assertFalse(r.hasErrors(), r.toText());
    }

    @Test
    void w8AndW9OnTheLucaSignatures() throws IOException {
        double[][] s = IdentifiabilityTest.LUCA_S;
        Facts scan = image("scan");
        scan.channels(List.of("DAPI", "FITC", "CY3", "Texas Red", "CY5"), null);
        PreflightReport r = check(refs("luca8.json", s, null, null, null), scan);
        assertTrue(
                only(r, "W8")
                        .message()
                        .contains("C1 0.773, C2 0.489, C3 0.205, C4 0.574, C5 0.088, C6 0.404, C7 0.771, C8 0.000"),
                r.toText());
        List<String> w9 =
                r.rows("W9").stream().map(PreflightReport.Row::message).toList();
        assertEquals(3, w9.size(), r.toText());
        assertTrue(
                w9.get(0).startsWith("C3 is close to 0.73 C2 + 0.54 C4 in these 5 channels (distance 0.205;"),
                w9.get(0));
        assertTrue(
                w9.get(1).startsWith("C5 is close to 0.76 C6 + 0.43 C4 in these 5 channels (distance 0.088;"),
                w9.get(1));
        assertTrue(
                w9.get(2)
                        .startsWith(
                                "C8: in these 5 channels the pixel values alone cannot tell its light from 0.61 "
                                        + "C7 + 0.59 C1 + 0.30 C3 + 0.21 C4 (each reference scaled to length 1; distance 0.000)."),
                w9.get(2));
        assertEquals(List.of("scan"), r.imagesToRun(), r.toText());
    }

    @Test
    void w9NearIdenticalPairWithFewerComponentsThanChannels() throws IOException {
        ReferenceSet pair = refs("pair.json", new double[][] {{1, 2, 3, 4}, {1, 2, 3, 4.4}}, WL4, null, null);
        PreflightReport r = check(pair, image("a"));
        assertTrue(r.rows("W8").isEmpty(), r.toText());
        assertEquals(2, r.rows("W9").size(), r.toText());
        assertTrue(
                r.rows("W9").get(0).message().startsWith("C1 is close to 1.00 C2 in these 4 channels (distance 0.0"),
                r.toText());
        assertFalse(r.isRefused("a"));
    }

    @Test
    void i4FiresForFilterChannelsThatCarryWavelengths() throws IOException {
        Facts filters = image("filters");
        // gaps 59, 50, 100 nm: median 59
        filters.channels(List.of("DAPI", "FITC", "CY3", "CY5"), new double[] {461, 520, 570, 670});
        ReferenceSet set = refs("f.json", new double[][] {{1, 2, 3, 4}, {4, 3, 2, 1}}, null, null, null);
        PreflightReport r = check(set, filters, image("lambda"));
        assertEquals(
                "filters: 4 channels about 59 nm apart. If these are filter channels rather than a lambda stack, "
                        + "unmixing corrects crosstalk between them. Every dye on the slide, autofluorescence "
                        + "included, needs a reference, and with more than 4 components the result depends on how "
                        + "different their signatures are (W8). Measure references on single-stain control slides "
                        + "scanned with the same filters; emission curves need detector bands.",
                only(r, "I4").message());
        assertEquals("filters", only(r, "I4").image());
    }

    @Test
    void e5UnreadableImageIsRefused() throws IOException {
        Facts gone = image("gone");
        gone.error = "File not found";
        PreflightReport r = check(refs4(), gone, image("a"));
        assertEquals(
                "gone: the image could not be read (File not found).",
                only(r, "E5").message());
        assertEquals(List.of("a"), r.imagesToRun());
    }

    @Test
    void e5NotEnoughDiskCountsEarlierOutputs() throws IOException {
        // 1000 x 1000 x (2+1) float32, levels 1 and 2: 15 MB of file at most, kept, plus one
        // 512 x 512 staged tile (3.1 MB) while it is written: 18.1 MB per image
        long free = 30L * 1000 * 1000;
        PreflightReport r = check(refs4(), new Preflight.Options("all", free, null), image("a"), image("b"));
        PreflightReport.Row row = only(r, "E5");
        assertEquals("b", row.image());
        assertTrue(
                row.message()
                        .startsWith(
                                "Not enough disk space for b: needs about 0.02 GB (up to 0.01 GB for the "
                                        + "new image, uncompressed, and 0.00 GB of working files while it is written), 0.01 GB free"),
                row.message());
        assertEquals(List.of("a"), r.imagesToRun());
    }

    @Test
    void e5AsksForTheStagedLevelsAndTheFileNotTwiceTheImage() throws IOException {
        // Needs 18.1 MB (see above); the old rule asked for 2 x 12 MB.
        long free = 20L * 1000 * 1000;
        PreflightReport r = check(refs4(), new Preflight.Options("all", free, null), image("a"));
        assertEquals(List.of(), r.rows("E5"), r.toText());
    }

    @Test
    void e5DiskCountsEveryPlane() throws IOException {
        Facts stack = image("stack");
        stack.z = 10;
        long free = 100L * 1000 * 1000; // 10 planes need 181 MB
        assertEquals(
                1,
                check(refs4(), new Preflight.Options("all", free, null), stack)
                        .rows("E5")
                        .size());
        assertEquals(
                0,
                check(refs4(), new Preflight.Options("current", free, null), stack)
                        .rows("E5")
                        .size());
    }

    @Test
    void e6OutputPathTooLong() throws IOException {
        UnmixingPaths deep = UnmixingPaths.forProjectFolder(tmp.resolve("p".repeat(200)));
        PreflightReport r = check(refs4(), new Preflight.Options("all", -1, deep), image("a"));
        PreflightReport.Row row = only(r, "E6");
        assertTrue(row.message().startsWith("a: the output file path would be "), row.message());
        assertTrue(row.message().contains("helps only while it is under 60 characters"), row.message());
        PreflightReport ok =
                check(refs4(), new Preflight.Options("all", -1, UnmixingPaths.forProjectFolder(tmp)), image("a"));
        assertEquals(0, ok.rows("E6").size());
    }

    // ---------- warnings ----------

    @Test
    void w1WavelengthOffByMoreThanFiveNmWithoutBands() throws IOException {
        Facts shifted = image("shifted").channels(nmNames(500, 520, 560, 580), new double[] {500, 520, 560, 580});
        PreflightReport r = check(refs4(), shifted);
        PreflightReport.Row row = only(r, "W1");
        assertEquals(
                "shifted: channel 3 (560 nm) is centered at 560 nm; the reference expects 540 nm. "
                        + "2 channels differ.",
                row.message());
        Facts close = image("close").channels(nmNames(500, 520, 544, 560), new double[] {500, 520, 544, 560});
        assertEquals(0, check(refs4(), close).rows("W1").size());
    }

    @Test
    void w1UsesHalfTheDetectionBand() throws IOException {
        double[][] bands = {{490, 510}, {510, 530}, {530, 550}, {550, 570}}; // half band 10 nm
        ReferenceSet banded = refs("banded.json", new double[][] {{1, 2, 3, 4}, {4, 3, 2, 1}}, WL4, bands, null);
        Facts eight = image("eight").channels(nmNames(500, 520, 548, 560), new double[] {500, 520, 548, 560});
        assertEquals(0, check(banded, eight).rows("W1").size());
        Facts twelve = image("twelve").channels(nmNames(500, 520, 552, 560), new double[] {500, 520, 552, 560});
        assertEquals(1, check(banded, twelve).rows("W1").size());
    }

    @Test
    void w2ChannelNamesDifferFromThoseRecordedInTheReferences() throws IOException {
        ReferenceSet recorded = refs(
                "rec.json",
                new double[][] {{1, 2, 3, 4}, {4, 3, 2, 1}},
                WL4,
                null,
                Map.of("channel_names", List.of("A", "B", "C", "D")));
        PreflightReport r = check(recorded, image("x"));
        PreflightReport.Row row = only(r, "W2");
        assertEquals(Severity.WARNING, row.severity());
        assertEquals(
                "x: channel names differ from the image the reference set was measured on "
                        + "(channel 1: 500 nm here, A there).",
                row.message());
        assertFalse(r.isRefused("x"));
    }

    @Test
    void w3NamesOrOrderDifferFromMostImages() throws IOException {
        Facts swapped = image("swapped").channels(nmNames(500, 520, 540, 560), WL4.clone());
        swapped.names = List.of("500 nm", "540 nm", "520 nm", "560 nm");
        PreflightReport r = check(refs4(), image("a"), swapped, image("b"));
        PreflightReport.Row row = only(r, "W3");
        assertEquals("swapped", row.image());
        assertEquals(
                "swapped: channel names or order differ from most images (channel 2: 540 nm here, 520 nm in most).",
                row.message());
    }

    @Test
    void w4MissingPixelSize() throws IOException {
        Facts none = image("nopx");
        none.px = null;
        assertEquals("nopx: no pixel size.", only(check(refs4(), none), "W4").message());
    }

    @Test
    void w4PixelSizeDiffersFromMostImages() throws IOException {
        Facts big = image("big");
        big.px = 0.21; // 5 %
        Facts near = image("near");
        near.px = 0.203; // 1.5 %
        PreflightReport r = check(refs4(), image("a"), big, near, image("b"));
        PreflightReport.Row row = only(r, "W4");
        assertEquals(
                "big: pixel size 0.21 um differs from most images (0.2 um). Unmixing is per pixel; "
                        + "this matters later for cell sizes.",
                row.message());
    }

    @Test
    void w5BitDepthDiffersFromMostImages() throws IOException {
        Facts eight = image("eight");
        eight.type = "UINT8";
        eight.bits = 8;
        PreflightReport r = check(refs4(), image("a"), eight, image("b"));
        assertEquals("eight: 8 bit; most images are 16 bit.", only(r, "W5").message());
    }

    @Test
    void w6NamesAtMostSixChannelsAndCountsTheRest() throws IOException {
        Facts hot = image("hot");
        hot.sat = 0.01;
        hot.satChannels = List.of("ch1", "ch2", "ch3", "ch4", "ch5", "ch6", "ch7", "ch8");
        String message = only(check(refs4(), hot), "W6").message();
        assertTrue(message.contains("per channel ch1, ch2, ch3, ch4, ch5, ch6 and 2 more."), message);
    }

    @Test
    void w5PixelTypeDiffersFromTheReferenceSource() throws IOException {
        ReferenceSet recorded = refs(
                "rec8.json", new double[][] {{1, 2, 3, 4}, {4, 3, 2, 1}}, WL4, null, Map.of("pixel_type", "UINT8"));
        PreflightReport r = check(recorded, image("a"));
        assertEquals(
                "a: UINT16 pixels; the reference set was measured on UINT8 pixels.",
                only(r, "W5").message());
    }

    @Test
    void w6SaturationAboveOneInAThousand() throws IOException {
        Facts hot = image("hot");
        hot.sat = 0.0025;
        hot.satChannels = List.of("520 nm", "540 nm");
        hot.satPerChannel = new double[] {0, 0.002, 0.0005, 0};
        hot.sample = "level 0 (full resolution), 1000 x 1000 pixels";
        PreflightReport.Row row = only(check(refs4(), hot), "W6");
        assertEquals(
                "hot: an estimate from a sample (level 0 (full resolution), 1000 x 1000 pixels): 0.25 % of the"
                        + " sampled pixels are at the maximum value in at least one channel; per channel 520 nm 0.2 %,"
                        + " 540 nm 0.05 %. Saturated pixels do not follow the linear model, so their abundances are"
                        + " wrong; the run counts every pixel it processes and reports the exact numbers. Try: acquire"
                        + " again with lower laser power or gain, or unmix a region without them.",
                row.message());
        Facts warm = image("warm");
        warm.sat = 0.0009;
        warm.satChannels = List.of("520 nm");
        assertEquals(0, check(refs4(), warm).rows("W6").size());
    }

    // ---------- notes ----------

    @Test
    void i1WavelengthsUnknownForTheImage() throws IOException {
        Facts plain = image("plain").channels(List.of("C1", "C2", "C3", "C4"), null);
        PreflightReport r = check(refs4(), plain);
        PreflightReport.Row row = only(r, "I1");
        assertEquals(Severity.INFO, row.severity());
        assertEquals("Wavelengths unknown for plain; only the channel count was checked.", row.message());
        assertEquals(0, r.rows("W1").size());
    }

    @Test
    void i1WavelengthsUnknownForTheReferences() throws IOException {
        ReferenceSet noWl = refs("nowl.json", new double[][] {{1, 2, 3, 4}, {4, 3, 2, 1}}, null, null, null);
        PreflightReport r = check(noWl, image("a"), image("b"));
        PreflightReport.Row row = only(r, "I1");
        assertEquals(null, row.image());
        assertEquals("Wavelengths unknown for the reference set; only the channel count was checked.", row.message());
        assertEquals(List.of("a", "b"), r.imagesToRun());
    }

    @Test
    void i2SeveralPlanes() throws IOException {
        Facts stack = image("stack");
        stack.z = 5;
        stack.t = 2;
        assertEquals(
                "stack has 5 z-slices and 2 time points; every plane is unmixed.",
                only(check(refs4(), stack), "I2").message());
        assertEquals(
                "stack has 5 z-slices and 2 time points; only the current plane is unmixed.",
                only(check(refs4(), new Preflight.Options("current", -1, null), stack), "I2")
                        .message());
    }

    @Test
    void i3MoreThanSixComponents() throws IOException {
        double[] wl8 = {500, 510, 520, 530, 540, 550, 560, 570};
        double[][] eye7 = new double[7][8];
        for (int i = 0; i < 7; i++) {
            eye7[i][i] = 1;
        }
        ReferenceSet k7 = refs("k7.json", eye7, wl8, null, null);
        Facts f = image("eight").channels(nmNames(wl8), wl8.clone());
        PreflightReport r = check(k7, f);
        PreflightReport.Row row = only(r, "I3");
        assertEquals(
                "7 components: more than six components are fit pixel by pixel (LUMIC's nnls method), several "
                        + "times slower than up to six. More Python processes help, and so does the optional GPU "
                        + "solver (NVIDIA cards).",
                row.message());
        assertEquals(List.of("eight"), r.imagesToRun());
    }

    // ---------- report ----------

    @Test
    void recordRowsUseLowercaseSeverity() throws IOException {
        Facts three = image("img7").channels(nmNames(500, 520, 540), new double[] {500, 520, 540});
        List<Map<String, Object>> rec = check(refs4(), three).toRecord();
        assertEquals("error", rec.get(0).get("severity"));
        assertEquals("E3", rec.get(0).get("code"));
        assertEquals("img7", rec.get(0).get("image"));
    }
}
