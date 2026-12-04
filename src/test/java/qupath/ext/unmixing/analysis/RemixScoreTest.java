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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The re-mix score's summary for comparing normalizations, on the LuCa harness numbers. */
class RemixScoreTest {

    private static final List<String> NAMES =
            List.of("PD-L1", "CD8", "FoxP3", "CD68", "PD-1", "CK", "DAPI", "Autofluorescence");

    private static RemixScore score(String norm, Double... s) {
        return new RemixScore(
                NAMES, Arrays.asList(s), List.of(1., 1., 1., 1., 1., 1., 1., 1.), 20000, new double[5], 0, norm, null);
    }

    /** Harness sample (qupath-work/unmixing-p5b-kc/normalization_choice.txt). */
    static final RemixScore NONE = score("none", 0.999, 0.865, 0.866, 0.979, 0.974, 0.954, 1.000, null);

    static final RemixScore L1 = score("L1", 0.999, 0.880, 0.617, 0.965, 0.851, 0.942, 1.000, null);
    static final RemixScore L2 = score("L2", 0.986, 0.820, 0.817, 0.955, 0.916, 0.935, 0.992, 0.883);

    @Test
    void meanCountsAComponentWithoutAScoreAsZero() {
        assertEquals(0.830, NONE.mean(), 0.0005);
        assertEquals(0.782, L1.mean(), 0.0005);
        assertEquals(0.913, L2.mean(), 0.0005);
    }

    @Test
    void theMeanPicksL2OnLuca() {
        // Truth (mean r against inForm over the 8, lost = 0): none 0.771, L1 0.669, L2 0.857.
        assertTrue(L2.mean() > NONE.mean() && NONE.mean() > L1.mean());
    }

    @Test
    void textGivesTheMeanForComparingNormalizations() {
        assertTrue(
                L1.text()
                        .contains(" Mean over the 8 components 0.78 (n/a counted as 0); compare this mean between "
                                + "normalizations in Preview."),
                L1.text());
        assertEquals(0.782, L1.toRecord().mean, 0.0005);
    }
}
