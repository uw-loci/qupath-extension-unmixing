/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.inputs;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class OffsetSpecTest {

    @Test
    void theHistogramMedianMatchesNumPysMedian() {
        long[] odd = new long[10];
        odd[2] = 1; // values 2, 5, 5 -> 5
        odd[5] = 2;
        assertEquals(5.0, OffsetSpec.histMedian(odd, 3));
        long[] even = new long[10];
        even[2] = 1; // values 2, 3, 7, 9 -> (3 + 7) / 2
        even[3] = 1;
        even[7] = 1;
        even[9] = 1;
        assertEquals(5.0, OffsetSpec.histMedian(even, 4));
        long[] split = new long[10];
        split[4] = 2; // values 4, 4, 8, 8 -> 6
        split[8] = 2;
        assertEquals(6.0, OffsetSpec.histMedian(split, 4));
    }

    @Test
    void optionsParse() {
        assertTrue(OffsetSpec.of(null, null).none());
        assertTrue(OffsetSpec.of("", "").none());
        assertTrue(OffsetSpec.of(List.of(0, 0), null).none(), "all zeros is no offset");
        assertArrayEquals(
                new double[] {100, 101}, OffsetSpec.of("100, 101", null).values());
        assertEquals("Background", OffsetSpec.of(null, " Background ").backgroundClass());
        assertThrows(IllegalArgumentException.class, () -> OffsetSpec.of(List.of(1, 2), "Background"));
    }
}
