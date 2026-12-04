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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** The cone test, checked against the LuCa signature matrix and against scipy.optimize.nnls. */
class IdentifiabilityTest {

    /** LuCa 5-filter scan: signature of each inForm component in the 5 scan channels (d_separability.txt). */
    static final List<String> LUCA_NAMES =
            List.of("PD-L1", "CD8", "FoxP3", "CD68", "PD-1", "CK", "DAPI", "Autofluorescence");

    /** Rows = components, columns = DAPI, FITC, CY3, Texas Red, CY5. */
    static final double[][] LUCA_S = {
        {0.14, 4.49, 0.00, 0.05, 0.00},
        {0.87, 2.40, 6.51, 0.00, 0.15},
        {0.29, 1.10, 12.05, 7.38, 0.00},
        {0.49, 0.00, 6.01, 32.45, 0.82},
        {0.08, 0.19, 0.30, 3.71, 3.90},
        {0.16, 0.06, 0.29, 1.21, 3.39},
        {7.42, 0.00, 0.00, 0.00, 0.00},
        {2.21, 2.12, 1.02, 1.28, 0.04},
    };

    @Test
    void lucaConeDistancesMatchScipy() {
        // scipy.optimize.nnls on the same L2-normalized rows (scratch cone.py): 0.773 0.489 0.205
        // 0.574 0.088 0.404 0.771 0.000.
        double[] expected = {0.773, 0.489, 0.205, 0.574, 0.088, 0.404, 0.771, 0.000};
        List<Identifiability.ComponentDistance> d = Identifiability.coneTest(LUCA_S, LUCA_NAMES);
        double[] got = d.stream()
                .mapToDouble(Identifiability.ComponentDistance::distance)
                .toArray();
        assertArrayEquals(expected, got, 0.0015);
        assertEquals("0.000", d.get(7).distanceText());
    }

    @Test
    void lucaAutofluorescenceMatchesAMixOfDapiPdl1FoxP3() {
        Identifiability.ComponentDistance af =
                Identifiability.coneTest(LUCA_S, LUCA_NAMES).get(7);
        assertTrue(af.matchesMix());
        assertEquals("matches a mix of the others", af.verdict());
        assertEquals("0.61 DAPI + 0.59 PD-L1 + 0.30 FoxP3 + 0.21 CD68", af.mixText());
    }

    @Test
    void lucaVerdicts() {
        List<Identifiability.ComponentDistance> d = Identifiability.coneTest(LUCA_S, LUCA_NAMES);
        assertEquals(
                List.of(
                        "separable",
                        "separable",
                        "close to a mix of the others",
                        "separable",
                        "close to a mix of the others",
                        "separable",
                        "separable",
                        "matches a mix of the others"),
                d.stream().map(Identifiability.ComponentDistance::verdict).toList());
        assertEquals("0.73 CD8 + 0.54 CD68", d.get(2).mixText());
    }

    @Test
    void orthogonalReferencesAreAtDistanceOne() {
        double[][] eye = {{1, 0, 0}, {0, 2, 0}, {0, 0, 3}};
        for (Identifiability.ComponentDistance c : Identifiability.coneTest(eye, List.of("A", "B", "C"))) {
            assertEquals(1.0, c.distance(), 1e-12);
            assertEquals("nothing", c.mixText());
            assertFalse(c.closeToMix());
        }
    }

    @Test
    void nearIdenticalPairIsCloseEvenWithFewerComponentsThanChannels() {
        // cos = 0.995 -> distance sqrt(1 - 0.995^2) = 0.0999
        double a = Math.acos(0.995);
        double[][] two = {{1, 0, 0, 0}, {Math.cos(a), Math.sin(a), 0, 0}};
        List<Identifiability.ComponentDistance> d = Identifiability.coneTest(two, List.of("A", "B"));
        assertEquals(Math.sqrt(1 - 0.995 * 0.995), d.get(0).distance(), 1e-9);
        assertTrue(d.get(1).closeToMix());
        assertFalse(d.get(1).matchesMix());
    }

    @Test
    void sumOfOthersMatchesExactly() {
        double[][] k5 = {{1, 0, 0, 0}, {0, 1, 0, 0}, {0, 0, 1, 0}, {0, 0, 0, 1}, {1, 1, 1, 1}};
        List<Identifiability.ComponentDistance> d = Identifiability.coneTest(k5, List.of("A", "B", "C", "D", "E"));
        assertEquals(0.0, d.get(4).distance(), 1e-9);
        assertEquals("0.50 A + 0.50 B + 0.50 C + 0.50 D", d.get(4).mixText());
        // scipy: A is nearest to 0.5 E, at distance 0.866.
        assertEquals(0.866, d.get(0).distance(), 0.0005);
        assertEquals("0.50 E", d.get(0).mixText());
    }

    @Test
    void allZeroRowOrSingleComponentGivesNoTest() {
        assertTrue(Identifiability.coneTest(new double[][] {{1, 2}, {0, 0}}, List.of("A", "B"))
                .isEmpty());
        assertTrue(Identifiability.coneTest(new double[][] {{1, 2}}, List.of("A"))
                .isEmpty());
    }

    @Test
    void nnlsMatchesScipyOnASmallProblem() {
        // scipy.optimize.nnls(A, b), A = these three columns, b = (1, 2, 3, 4):
        // x = [0.62048193, 1.68674699, 0.13253012], residual 0.23284516.
        double[][] cols = {{1, 0, 2, 1}, {0, 1, 1, 2}, {3, 1, 0, 1}};
        double[] x = Identifiability.nnls(cols, new double[] {1, 2, 3, 4});
        assertArrayEquals(new double[] {0.62048193, 1.68674699, 0.13253012}, x, 1e-7);
    }
}
