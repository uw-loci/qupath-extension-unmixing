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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import qupath.ext.unmixing.inputs.ImageExposures;
import qupath.ext.unmixing.inputs.InputCorrection;
import qupath.ext.unmixing.spectra.ReferenceSet;

/**
 * Data-check rows about exposures, one image at a time:
 *
 * <ul>
 *   <li>I10 (a note): the references were measured at other exposures than the image, or are
 *       exposure-free library curves; they are rescaled to the image's exposures (says by how much).
 *   <li>W11: one side's exposures are unknown while the channels were acquired with separate
 *       exposures, so nothing can be rescaled and the result is wrong unless they happen to match.
 * </ul>
 *
 * Equal exposures, or both sides unknown, give no row.
 */
public final class ExposureCheck {

    public static final String CODE_RESCALED = "I10";
    public static final String CODE_UNKNOWN = "W11";

    private ExposureCheck() {}

    /** @return the rows for one image (empty when there is nothing to say) */
    public static List<PreflightReport.Row> rows(String image, ImageExposures exposures, ReferenceSet refs) {
        List<PreflightReport.Row> out = new ArrayList<>();
        if (exposures == null) {
            return out;
        }
        if (exposures.known() && exposures.ms().length != refs.nChannels()) {
            return out; // the channel-count error is the data check's own row
        }
        double[][] refExp = refs.componentExposuresMs();
        List<String> names = names(refs);
        boolean[] free = refs.componentExposureFree();
        InputCorrection corr = InputCorrection.of(refs.values(), refExp, free, names, exposures, null, null);
        if (corr.rescaled()) {
            out.add(new PreflightReport.Row(
                    image,
                    PreflightReport.Severity.INFO,
                    CODE_RESCALED,
                    String.format(
                            Locale.ROOT,
                            "%s: the references were measured at other exposures than this image (its exposures: %s). "
                                    + "Each "
                                    + "reference is rescaled, channel by channel, to this image's exposures before "
                                    + "the fit (image / reference exposure: %s). This assumes the counts are "
                                    + "proportional to exposure once the offset is removed.",
                            image,
                            exposures.source(),
                            corr.factorSummary())));
            return out;
        }
        List<String> unknown = new ArrayList<>();
        for (int j = 0; j < refExp.length; j++) {
            if (refExp[j] == null && !free[j]) {
                unknown.add(names.get(j));
            }
        }
        if (exposures.known() && exposures.separate() && !unknown.isEmpty()) {
            out.add(new PreflightReport.Row(
                    image,
                    PreflightReport.Severity.WARNING,
                    CODE_UNKNOWN,
                    String.format(
                            Locale.ROOT,
                            "%s: its channels were acquired at different exposures (%s ms, %s), but the "
                                    + "references for %s have no recorded exposures, so they cannot be rescaled to "
                                    + "this image. Unless they were measured at exactly these exposures, the unmixed "
                                    + "values are wrong. Record the references' exposures "
                                    + "(UnmixingScripts.setReferenceExposures), or build the references from images "
                                    + "whose exposures are known.",
                            image,
                            range(exposures.ms()),
                            exposures.source(),
                            String.join(", ", unknown))));
        } else if (!exposures.known() && separate(refExp)) {
            out.add(new PreflightReport.Row(
                    image,
                    PreflightReport.Severity.WARNING,
                    CODE_UNKNOWN,
                    String.format(
                            Locale.ROOT,
                            "%s: the references were measured with separate exposures per channel or per "
                                    + "component, but this image's exposures are %s, so the references cannot be "
                                    + "rescaled to it. Unless the image was acquired at the same exposures, the "
                                    + "unmixed values are wrong. Enter the image's exposures (the exposures option, "
                                    + "or the project entry's metadata %s).",
                            image,
                            exposures.source(),
                            ImageExposures.KEY_METADATA)));
        }
        return out;
    }

    /** @return true when the known rows hold more than one distinct value */
    static boolean separate(double[][] refExp) {
        return Arrays.stream(refExp)
                        .filter(java.util.Objects::nonNull)
                        .flatMapToDouble(Arrays::stream)
                        .distinct()
                        .count()
                > 1;
    }

    static List<String> names(ReferenceSet refs) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < refs.nComponents(); i++) {
            names.add(refs.displayName(i));
        }
        return names;
    }

    private static String range(double[] v) {
        double lo = Arrays.stream(v).min().orElse(0);
        double hi = Arrays.stream(v).max().orElse(0);
        return InputCorrection.num(lo, 4) + "-" + InputCorrection.num(hi, 4);
    }
}
