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

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import qupath.ext.unmixing.check.PreflightReport.Row;
import qupath.ext.unmixing.check.PreflightReport.Severity;
import qupath.ext.unmixing.inputs.ImageExposures;
import qupath.ext.unmixing.run.OutputPyramid;
import qupath.ext.unmixing.run.UnmixingPaths;
import qupath.ext.unmixing.spectra.ReferenceSet;

/**
 * The data check run before every unmixing, in the dialog, in {@code check(...)} and at the top of
 * generated scripts. Rules (02c section 7):
 *
 * <ul>
 *   <li>Refused: E1 RGB, E2 fewer than 2 channels, E3 channel count differs from the references,
 *       E4 reference set unusable (unreadable, all-zero component; refuses every image), E5 image
 *       unreadable or not enough disk, E6 output path too long, E7 already unmixed (inForm's
 *       IsUnmixedComponent flag, or this extension's output).
 *   <li>Warning: W1 wavelengths off, W2 channel names differ from the references' source image,
 *       W3 names or order differ from most images, W4 pixel size missing or off by more than 2 %,
 *       W5 bit depth differs from most images or pixel type from the references' source, W6 more
 *       than 0.1 % of sampled pixels saturated, W7 floating-point pixels without wavelengths
 *       (perhaps unmixed by another program), W8 more components than channels (lists every
 *       component's cone distance, see {@link Identifiability}), W9 a component matches or is
 *       close to a nonnegative mix of the others (cone distance below 0.25; below 0.02 the pixel
 *       values alone cannot tell them apart), I10 (a note) the references are rescaled to the image's
 *       exposures, W11 exposures unknown on one side while the channels used separate exposures
 *       (see {@link ExposureCheck}; only when the options carry the images' exposures).
 *   <li>Note: I1 wavelengths unknown, I2 several planes, I3 more than six components, I4 at most
 *       eight channels that are not a lambda stack by their wavelengths (none, or more than 20 nm
 *       apart): perhaps filter channels.
 * </ul>
 */
public final class Preflight {

    /**
     * @param planes "all" or "current"
     * @param freeBytes usable bytes where outputs go, or -1 when unknown
     * @param paths where outputs go, or null to skip the path-length rule
     * @param exposures each image's exposures by image name, for I10 and W11; an image not in the
     *     map gets no exposure rows
     * @param solver "nnls" or "rl" ({@code UnmixingSettings.solver()}); null = "nnls"
     */
    public record Options(
            String planes, long freeBytes, UnmixingPaths paths, Map<String, ImageExposures> exposures, String solver) {

        public Options {
            exposures = exposures == null ? Map.of() : Map.copyOf(exposures);
            solver = solver == null ? SOLVER_NNLS : solver;
        }

        /** Options with exposures, NNLS. */
        public Options(String planes, long freeBytes, UnmixingPaths paths, Map<String, ImageExposures> exposures) {
            this(planes, freeBytes, paths, exposures, SOLVER_NNLS);
        }

        /** Options without exposures (no I10 or W11 rows), NNLS. */
        public Options(String planes, long freeBytes, UnmixingPaths paths) {
            this(planes, freeBytes, paths, Map.of(), SOLVER_NNLS);
        }

        /** @return these options with another solver ("nnls" or "rl") */
        public Options withSolver(String newSolver) {
            return new Options(planes, freeBytes, paths, exposures, newSolver);
        }

        /** @return every plane, unknown free space, no paths, NNLS */
        public static Options defaults() {
            return new Options("all", -1, null);
        }

        /** @return true for the Richardson-Lucy solver */
        public boolean richardsonLucy() {
            return SOLVER_RL.equals(solver);
        }
    }

    /** Same values as {@code UnmixingSettings.SOLVER_NNLS} and {@code SOLVER_RL}. */
    static final String SOLVER_NNLS = "nnls";

    static final String SOLVER_RL = "rl";

    /** Wavelength tolerance when the references have no detection bands. */
    static final double DEFAULT_WAVELENGTH_TOLERANCE_NM = 5.0;
    /** Pixel sizes further apart than this fraction warn. */
    static final double PIXEL_SIZE_TOLERANCE = 0.02;
    /** Saturated-pixel fraction above which W6 warns. */
    static final double SATURATION_LIMIT = 0.001;
    /** Above this many components the per-pixel nnls solver runs (init_unmixing.solve_abundances). */
    static final int FAST_SOLVER_MAX_COMPONENTS = 6;
    /** The measurement behind W8's Richardson-Lucy sentence (06p_rl.md, through the extension). */
    static final String RL_W8_EVIDENCE = "5-channel scan unmixed into 8 stains: the correlation of each stain with a "
            + "reference unmixing changed by at most 0.03 between L1 and L2 normalization, against up to 0.37 with "
            + "NNLS";
    /** I4 considers at most this many channels as possible filter channels. */
    static final int FILTER_MAX_CHANNELS = 8;
    /** Channels whose wavelengths are further apart than this (median gap) count as filters. */
    static final double FILTER_GAP_NM = 20.0;

    /** Same length as a real run ID, for the path-length rule. */
    private static final String SAMPLE_RUN_ID = "20260101-000000-000000";

    private static final double GB = 1024.0 * 1024 * 1024;

    private Preflight() {}

    /** Checks images against a readable reference set. */
    public static PreflightReport check(List<ImageFacts> images, ReferenceSet refs, Options options) {
        return run(images, Objects.requireNonNull(refs, "refs"), null, null, options);
    }

    /** Checks images when the reference set could not be read: E4 refuses every image. */
    public static PreflightReport checkUnreadableReferences(
            List<ImageFacts> images, String referencesLabel, String error, Options options) {
        return run(images, null, referencesLabel, error, options);
    }

    private static PreflightReport run(
            List<ImageFacts> images, ReferenceSet refs, String refsLabel, String refsError, Options options) {
        Options opts = options == null ? Options.defaults() : options;
        List<Row> rows = new ArrayList<>();

        // Reference set: concerns every image.
        if (refs == null) {
            rows.add(global(
                    Severity.ERROR,
                    "E4",
                    "Could not read the reference set %s: %s. Is it a LUMIC reference file?",
                    refsLabel,
                    stripPeriod(refsError)));
        } else {
            for (int i : refs.allZeroComponents()) {
                rows.add(global(
                        Severity.ERROR,
                        "E4",
                        "Component %s is all zeros. Remove it or measure it again.",
                        refs.displayName(i)));
            }
            int k = refs.nComponents();
            int c = refs.nChannels();
            List<Identifiability.ComponentDistance> cone = Identifiability.coneTest(refs);
            if (k > c && opts.richardsonLucy()) {
                rows.add(global(
                        Severity.WARNING,
                        "W8",
                        "The reference set has %d components and %d channels. With more components than "
                                + "channels, many sets of abundances can fit a pixel equally well, so the answer is "
                                + "not unique in general; nonnegative abundances still separate a component that no "
                                + "mix of the others reproduces. Distance of each component from the nearest mix of "
                                + "the others (0 = reproduced exactly, 1 = nothing in common): %s. The Richardson-Lucy "
                                + "solver depends much less on the normalization than NNLS does (measured on a "
                                + RL_W8_EVIDENCE
                                + "), but its answer is still one of many: check the re-mix scores in Preview. For a "
                                + "unique answer, record more channels than components (a lambda stack).",
                        k,
                        c,
                        distances(cone)));
            } else if (k > c) {
                rows.add(global(
                        Severity.WARNING,
                        "W8",
                        "The reference set has %d components and %d channels. With more components than "
                                + "channels, many sets of abundances can fit a pixel equally well, so the answer is "
                                + "not unique in general; nonnegative abundances still separate a component that no "
                                + "mix of the others reproduces. Distance of each component from the nearest mix of "
                                + "the others (0 = reproduced exactly, 1 = nothing in common): %s. The normalization "
                                + "changes which component gets the light, not only the scale: run Preview with each "
                                + "normalization and prefer the one with the highest mean re-mix score, or try the "
                                + "Richardson-Lucy solver, which depends much less on the normalization. For a unique "
                                + "answer, record more channels than components (a lambda stack).",
                        k,
                        c,
                        distances(cone)));
            }
            for (Identifiability.ComponentDistance d : cone) {
                if (d.matchesMix()) {
                    rows.add(global(
                            Severity.WARNING,
                            "W9",
                            "%s: in these %d channels the pixel values alone cannot tell its light from %s "
                                    + "(each reference scaled to length 1; distance %s). The solver still gives an "
                                    + "answer, preferring the fewest components: right where these stains do not "
                                    + "overlap, wrong where they do. Its channel is flagged in the run record. To "
                                    + "measure it, record more channels (a lambda stack) or image that stain on its "
                                    + "own slide; the re-mix score in Preview shows how often it is confused.",
                            d.name(),
                            c,
                            d.mixText(),
                            d.distanceText()));
                } else if (d.closeToMix()) {
                    rows.add(global(
                            Severity.WARNING,
                            "W9",
                            "%s is close to %s in these %d channels (distance %s; 0 = reproduced exactly, 1 = "
                                    + "nothing in common). It trades light with those components, so its abundance "
                                    + "is noisier and can take some of their signal; the re-mix score in Preview shows "
                                    + "how much.",
                            d.name(),
                            d.mixText(),
                            c,
                            d.distanceText()));
                }
            }
            if (refs.wavelengthsNm() == null) {
                rows.add(global(
                        Severity.INFO,
                        "I1",
                        "Wavelengths unknown for the reference set; only the channel count was checked."));
            }
            if (opts.richardsonLucy()) {
                rows.add(global(
                        Severity.INFO,
                        "I20",
                        "Solver: Richardson-Lucy (Poisson maximum likelihood; the extension's own implementation of "
                                + "Kumar et al. 2025), not LUMIC's least squares. It expects pixel values with any "
                                + "camera offset or background already subtracted; values below 0 are set to 0 and "
                                + "counted in the run record. On the CPU it is slower than NNLS, most of all with "
                                + "many channels; the optional GPU solver (NVIDIA cards) runs it too."));
            } else if (k > FAST_SOLVER_MAX_COMPONENTS) {
                rows.add(global(
                        Severity.INFO,
                        "I3",
                        "%d components: more than six components are fit pixel by pixel (LUMIC's nnls method), "
                                + "several times slower than up to six. More Python processes help, and so does "
                                + "the optional GPU solver (NVIDIA cards).",
                        k));
            }
        }

        // Majorities over the images that can run: readable, multichannel, the references' channel count.
        List<ImageFacts> usable = images.stream()
                .filter(f -> f.readable() && !f.rgb() && f.nChannels() >= 2 && f.unmixedBy() == null)
                .filter(f -> refs == null || f.nChannels() == refs.nChannels())
                .toList();
        List<String> majorityNames = usable.size() >= 2 ? mode(usable, ImageFacts::channelNames) : null;
        Double majorityPixel =
                mode(usable.stream().filter(f -> f.pixelSizeUm() != null).toList(), ImageFacts::pixelSizeUm);
        Integer majorityBits = usable.size() >= 2 ? mode(usable, ImageFacts::bitDepth) : null;

        long keptBytes = 0;
        for (ImageFacts f : images) {
            String n = f.name();
            if (!f.readable()) {
                rows.add(row(
                        n,
                        Severity.ERROR,
                        "E5",
                        "%s: the image could not be read (%s).",
                        n,
                        stripPeriod(f.readError())));
                continue;
            }
            if (f.rgb()) {
                rows.add(row(
                        n, Severity.ERROR, "E1", "%s: RGB image. Unmixing needs one channel per detector band.", n));
                continue;
            }
            if (f.nChannels() < 2) {
                String planes = planesThatMayBeChannels(f, refs);
                if (planes != null) {
                    rows.add(row(
                            n,
                            Severity.ERROR,
                            "E2",
                            "%s: 1 channel and %s, the number of channels in the reference set. If those are the "
                                    + "channels (ImageJ TIFF stacks often store them this way), add the image to the "
                                    + "project with its planes as channels: see \"Channels stored as z-slices\" in the "
                                    + "user guide. Unmixing needs at least two channels.",
                            n,
                            planes));
                    continue;
                }
                rows.add(row(
                        n,
                        Severity.ERROR,
                        "E2",
                        "%s: %d channel%s. Unmixing needs at least two channels.",
                        n,
                        f.nChannels(),
                        f.nChannels() == 1 ? "" : "s"));
                continue;
            }
            if (f.unmixedBy() != null) {
                rows.add(row(
                        n,
                        Severity.ERROR,
                        "E7",
                        "%s: already unmixed: %s. Its channels are abundances, not detector bands; unmix the "
                                + "original acquisition instead.",
                        n,
                        f.unmixedBy()));
                continue;
            }
            boolean refused = false;
            boolean channelsMatch = refs != null && f.nChannels() == refs.nChannels();
            if (refs != null && !channelsMatch) {
                rows.add(row(
                        n,
                        Severity.ERROR,
                        "E3",
                        "%s: the image has %d channels but the reference set has %d. References must have the "
                                + "same channels, in the same order, as the image. Try: build references on this image "
                                + "(Reference Spectra), or use a set made with the same detector setup.",
                        n,
                        f.nChannels(),
                        refs.nChannels()));
                refused = true;
            }
            if (!refused && refs != null && opts.paths() != null) {
                int length = opts.paths()
                        .outputImage(n, refs.name(), SAMPLE_RUN_ID)
                        .toString()
                        .length();
                if (length > UnmixingPaths.MAX_PATH) {
                    rows.add(row(
                            n,
                            Severity.ERROR,
                            "E6",
                            "%s: the output file path would be %d characters long (limit %d). Move the project to "
                                    + "a shorter folder. Shortening the image name helps only while it is under %d "
                                    + "characters: image and set names in the file name are cut to %d and %d.",
                            n,
                            length,
                            UnmixingPaths.MAX_PATH,
                            UnmixingPaths.MAX_SOURCE_PART,
                            UnmixingPaths.MAX_SOURCE_PART,
                            UnmixingPaths.MAX_REFS_PART));
                    refused = true;
                }
            }
            if (!refused && refs != null && opts.freeBytes() >= 0) {
                OutputPyramid.DiskNeed need =
                        OutputPyramid.diskNeed(f.width(), f.height(), refs.nComponents() + 1, f.planes(opts.planes()));
                long free = opts.freeBytes() - keptBytes;
                if (free < need.total()) {
                    rows.add(row(
                            n,
                            Severity.ERROR,
                            "E5",
                            "Not enough disk space for %s: needs about %s GB (up to %s GB for the new image, "
                                    + "uncompressed, and %s GB of working files while it is written), %s GB free "
                                    + "in %s.",
                            n,
                            gb(need.total()),
                            gb(need.output()),
                            gb(need.staging()),
                            gb(Math.max(0, free)),
                            opts.paths() == null
                                    ? "the output folder"
                                    : opts.paths().baseDir().toString()));
                    refused = true;
                } else {
                    keptBytes += need.output();
                }
            }
            if (refused) {
                continue;
            }

            if (channelsMatch) {
                checkWavelengths(rows, f, refs);
                List<String> recorded = refs.recordedChannelNames();
                if (recorded != null && !recorded.equals(f.channelNames())) {
                    rows.add(row(
                            n,
                            Severity.WARNING,
                            "W2",
                            "%s: channel names differ from the image the reference set was measured on (%s).",
                            n,
                            firstDifference(f.channelNames(), recorded, "there")));
                }
            }
            if (majorityNames != null && !majorityNames.equals(f.channelNames())) {
                rows.add(row(
                        n,
                        Severity.WARNING,
                        "W3",
                        "%s: channel names or order differ from most images (%s).",
                        n,
                        firstDifference(f.channelNames(), majorityNames, "in most")));
            }
            if (f.pixelSizeUm() == null) {
                rows.add(row(n, Severity.WARNING, "W4", "%s: no pixel size.", n));
            } else if (majorityPixel != null
                    && Math.abs(f.pixelSizeUm() - majorityPixel) > PIXEL_SIZE_TOLERANCE * majorityPixel) {
                rows.add(row(
                        n,
                        Severity.WARNING,
                        "W4",
                        "%s: pixel size %s um differs from most images (%s um). Unmixing is per pixel; this "
                                + "matters later for cell sizes.",
                        n,
                        num(f.pixelSizeUm(), 4),
                        num(majorityPixel, 4)));
            }
            if (majorityBits != null && f.bitDepth() != majorityBits) {
                rows.add(row(
                        n,
                        Severity.WARNING,
                        "W5",
                        "%s: %d bit; most images are %d bit.",
                        n,
                        f.bitDepth(),
                        majorityBits));
            }
            String refType = refs == null ? null : refs.recordedPixelType();
            if (refType != null && !refType.equals(f.pixelType())) {
                rows.add(row(
                        n,
                        Severity.WARNING,
                        "W5",
                        "%s: %s pixels; the reference set was measured on %s pixels.",
                        n,
                        f.pixelType(),
                        refType));
            }
            if (f.saturatedFraction() != null && f.saturatedFraction() > SATURATION_LIMIT) {
                rows.add(row(
                        n,
                        Severity.WARNING,
                        "W6",
                        "%s: an estimate from a sample%s: %s %% of the sampled pixels are at the maximum value in"
                                + " at least one channel; per channel %s. Saturated pixels do not follow the linear"
                                + " model, so their abundances are wrong; the run counts every pixel it processes and"
                                + " reports the exact numbers. Try: acquire again with lower laser power or gain, or"
                                + " unmix a region without them.",
                        n,
                        f.saturationSample() == null ? "" : " (" + f.saturationSample() + ")",
                        percentText(f.saturatedFraction() * 100),
                        perChannelSaturation(f, 6)));
            }
            boolean floating = "FLOAT32".equals(f.pixelType()) || "FLOAT64".equals(f.pixelType());
            if (floating && f.wavelengthsNm() == null) {
                rows.add(row(
                        n,
                        Severity.WARNING,
                        "W7",
                        "%s: %s pixels and no channel wavelengths. This may be an image another program already "
                                + "unmixed (abundances, not detector bands); unmix the raw detector channels.",
                        n,
                        f.pixelType()));
            } else if (!floating && f.nChannels() <= FILTER_MAX_CHANNELS && looksLikeFilters(f.wavelengthsNm())) {
                String what = f.wavelengthsNm() == null
                        ? String.format(Locale.ROOT, "%d channels without wavelengths", f.nChannels())
                        : String.format(
                                Locale.ROOT,
                                "%d channels about %s nm apart",
                                f.nChannels(),
                                num(medianGap(f.wavelengthsNm()), 0));
                rows.add(row(
                        n,
                        Severity.INFO,
                        "I4",
                        "%s: %s. If these are filter channels rather than a lambda stack, unmixing corrects "
                                + "crosstalk between them. Every dye on the slide, autofluorescence included, needs a "
                                + "reference, and with more than %d components the result depends on how different "
                                + "their signatures are (W8). Measure references on single-stain control slides "
                                + "scanned with the same filters; emission curves need detector bands.",
                        n,
                        what,
                        f.nChannels()));
            }
            if (f.sizeZ() > 1 || f.sizeT() > 1) {
                rows.add(row(
                        n,
                        Severity.INFO,
                        "I2",
                        "%s has %d z-slices and %d time points; %s.",
                        n,
                        f.sizeZ(),
                        f.sizeT(),
                        "current".equals(opts.planes())
                                ? "only the current plane is unmixed"
                                : "every plane is unmixed"));
            }
        }
        if (refs != null) {
            for (ImageFacts f : images) {
                if (f.readable() && f.nChannels() == refs.nChannels()) {
                    rows.addAll(ExposureCheck.rows(f.name(), opts.exposures().get(f.name()), refs));
                }
            }
        }
        return new PreflightReport(rows, images.stream().map(ImageFacts::name).toList());
    }

    /** @return true when the wavelengths are unknown or their median gap is above {@link #FILTER_GAP_NM} */
    static boolean looksLikeFilters(double[] nm) {
        return nm == null || medianGap(nm) > FILTER_GAP_NM;
    }

    /** @return the median gap between neighboring wavelengths, sorted; 0 for fewer than two */
    static double medianGap(double[] nm) {
        if (nm == null || nm.length < 2) {
            return 0;
        }
        double[] sorted = nm.clone();
        java.util.Arrays.sort(sorted);
        double[] gaps = new double[sorted.length - 1];
        for (int i = 0; i < gaps.length; i++) {
            gaps[i] = sorted[i + 1] - sorted[i];
        }
        java.util.Arrays.sort(gaps);
        int m = gaps.length;
        return m % 2 == 1 ? gaps[m / 2] : (gaps[m / 2 - 1] + gaps[m / 2]) / 2;
    }

    /** @return "PD-L1 0.773, CD8 0.489, ..." */
    static String distances(List<Identifiability.ComponentDistance> cone) {
        List<String> parts = new ArrayList<>();
        for (Identifiability.ComponentDistance d : cone) {
            parts.add(d.name() + " " + d.distanceText());
        }
        return String.join(", ", parts);
    }

    /** W1, or I1 for this image when its wavelengths are unknown (the set's own I1 is global). */
    private static void checkWavelengths(List<Row> rows, ImageFacts f, ReferenceSet refs) {
        double[] expected = refs.wavelengthsNm();
        if (expected == null) {
            return;
        }
        double[] actual = f.wavelengthsNm();
        if (actual == null) {
            rows.add(row(
                    f.name(),
                    Severity.INFO,
                    "I1",
                    "Wavelengths unknown for %s; only the channel count was checked.",
                    f.name()));
            return;
        }
        double[][] bands = refs.detectionBandsNm();
        int first = -1;
        int count = 0;
        for (int c = 0; c < expected.length; c++) {
            double tol = bands == null ? DEFAULT_WAVELENGTH_TOLERANCE_NM : (bands[c][1] - bands[c][0]) / 2;
            if (Math.abs(actual[c] - expected[c]) > tol) {
                count++;
                if (first < 0) {
                    first = c;
                }
            }
        }
        if (first >= 0) {
            String msg = String.format(
                    Locale.ROOT,
                    "%s: channel %d (%s) is centered at %s nm; the reference expects %s nm.",
                    f.name(),
                    first + 1,
                    channelLabel(f, first),
                    num(actual[first], 1),
                    num(expected[first], 1));
            if (count > 1) {
                msg += String.format(Locale.ROOT, " %d channels differ.", count);
            }
            rows.add(new Row(f.name(), Severity.WARNING, "W1", msg));
        }
    }

    private static String channelLabel(ImageFacts f, int c) {
        List<String> names = f.channelNames();
        return c < names.size() && names.get(c) != null ? names.get(c) : "channel " + (c + 1);
    }

    private static String firstDifference(List<String> here, List<String> there, String whereThere) {
        if (here.size() != there.size()) {
            return String.format(Locale.ROOT, "%d channels here, %d %s", here.size(), there.size(), whereThere);
        }
        for (int i = 0; i < here.size(); i++) {
            if (!Objects.equals(here.get(i), there.get(i))) {
                return String.format(
                        Locale.ROOT, "channel %d: %s here, %s %s", i + 1, here.get(i), there.get(i), whereThere);
            }
        }
        return "";
    }

    /** Most common value, ties going to the earliest; null for an empty list. */
    private static <T> T mode(List<ImageFacts> facts, Function<ImageFacts, T> key) {
        Map<T, Integer> counts = new LinkedHashMap<>();
        for (ImageFacts f : facts) {
            counts.merge(key.apply(f), 1, Integer::sum);
        }
        T best = null;
        int bestCount = 0;
        for (Map.Entry<T, Integer> e : counts.entrySet()) {
            if (e.getValue() > bestCount) {
                best = e.getKey();
                bestCount = e.getValue();
            }
        }
        return best;
    }

    private static Row global(Severity s, String code, String fmt, Object... args) {
        return new Row(null, s, code, String.format(Locale.ROOT, fmt, args));
    }

    private static Row row(String image, Severity s, String code, String fmt, Object... args) {
        return new Row(image, s, code, String.format(Locale.ROOT, fmt, args));
    }

    /** {@code v} rounded to {@code decimals} places, trailing zeros dropped. */
    static String num(double v, int decimals) {
        return BigDecimal.valueOf(v)
                .setScale(decimals, RoundingMode.HALF_UP)
                .stripTrailingZeros()
                .toPlainString();
    }

    private static String gb(long bytes) {
        return String.format(Locale.ROOT, "%.2f", bytes / GB);
    }

    /**
     * @return "8 z-slices" or "8 time points" when a one-channel image has as many planes as the
     *     reference set has channels, else null
     */
    private static String planesThatMayBeChannels(ImageFacts f, ReferenceSet refs) {
        if (refs == null || f.nChannels() != 1 || refs.nChannels() < 2) {
            return null;
        }
        if (f.sizeZ() == refs.nChannels()) {
            return f.sizeZ() + " z-slices";
        }
        if (f.sizeT() == refs.nChannels()) {
            return f.sizeT() + " time points";
        }
        return null;
    }

    private static String stripPeriod(String s) {
        if (s == null) {
            return "unknown error";
        }
        String t = s.strip();
        return t.endsWith(".") ? t.substring(0, t.length() - 1) : t;
    }

    /** @return "Texas Red 0.029 %, CY5 0.01 %" for the channels with sampled saturated pixels */
    static String perChannelSaturation(ImageFacts f, int max) {
        double[] fr = f.saturatedChannelFractions();
        if (fr == null) {
            return firstNames(f.saturatedChannels(), max);
        }
        List<String> parts = new ArrayList<>();
        for (int c = 0; c < fr.length; c++) {
            if (fr[c] > 0) {
                String name = c < f.channelNames().size() ? f.channelNames().get(c) : "channel " + (c + 1);
                parts.add(name + " " + percentText(fr[c] * 100) + " %");
            }
        }
        if (parts.size() > max) {
            int more = parts.size() - max;
            return String.join(", ", parts.subList(0, max)) + " and " + more + " more";
        }
        return String.join(", ", parts);
    }

    /** @return a percentage with two significant digits below 10, never in E notation */
    public static String percentText(double p) {
        if (p == 0) {
            return "0";
        }
        if (p >= 10) {
            return String.format(Locale.ROOT, "%.1f", p);
        }
        return new BigDecimal(p)
                .round(new java.math.MathContext(2))
                .stripTrailingZeros()
                .toPlainString();
    }

    /** Up to {@code max} names, then "and N more". */
    static String firstNames(List<String> names, int max) {
        if (names.size() <= max) {
            return String.join(", ", names);
        }
        return String.join(", ", names.subList(0, max)) + " and " + (names.size() - max) + " more";
    }
}
