/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.spectra;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DetectorSpecTest {

    @Test
    void parsesOneWavelengthPerChannelName() {
        assertArrayEquals(
                new double[] {415, 423.5, 1050},
                DetectorSpec.parseChannelNames(List.of("415 nm", "ChS1-423.5nm", "IR 1050 NM")));
        assertNull(DetectorSpec.parseChannelNames(List.of("500 nm", "DAPI")), "one name without a wavelength");
        assertNull(DetectorSpec.parseChannelNames(List.of("500-550 nm band 600 nm")), "two wavelengths in one name");
        assertNull(DetectorSpec.parseChannelNames(List.of("Channel 1", "Channel 2")));
        assertNull(DetectorSpec.parseChannelNames(List.of()));
    }

    @Test
    void namesThatMarkExcitationGiveNoWavelengths() {
        assertNull(
                DetectorSpec.parseChannelNames(List.of("355 nm ex", "405 nm ex", "488 nm ex")),
                "excitation-multiplexed channels named after the laser");
        assertNull(DetectorSpec.parseChannelNames(List.of("Ex 488 nm", "Ex 561 nm")));
        assertNull(DetectorSpec.parseChannelNames(List.of("Exc488nm", "Exc561nm")));
        assertNull(DetectorSpec.parseChannelNames(List.of("Excitation 488 nm", "Excitation 561 nm")));
        assertNull(DetectorSpec.parseChannelNames(List.of("Laser 405 nm", "Laser 488 nm")));
        assertNull(DetectorSpec.parseChannelNames(List.of("500 nm", "488 nm ex")), "one excitation name is enough");
        assertArrayEquals(
                new double[] {488, 520},
                DetectorSpec.parseChannelNames(List.of("Alexa 488 nm", "Texas 520 nm")),
                "ex inside a word is not a marker");
        assertArrayEquals(
                new double[] {450, 520},
                DetectorSpec.parseChannelNames(List.of("Em 450 nm", "emission 520nm")),
                "emission markers are fine");
    }

    @Test
    void provenanceMatchesTheReferenceSetSchema() {
        assertEquals(
                Map.of("kind", "profile", "name", "980_32ch"),
                DetectorSpec.profile("980_32ch").toProvenance());
        assertEquals(
                Map.of("kind", "centers", "centers_nm", List.of(500.0, 520.0), "source", "ome"),
                DetectorSpec.centers(new double[] {500, 520}, DetectorSpec.SOURCE_OME)
                        .toProvenance());
    }

    @Test
    void rejectsBadCenters() {
        assertThrows(IllegalArgumentException.class, () -> DetectorSpec.centers(new double[] {}, "typed"));
        assertThrows(IllegalArgumentException.class, () -> DetectorSpec.centers(new double[] {500, -1}, "typed"));
        assertThrows(IllegalArgumentException.class, () -> DetectorSpec.profile(" "));
    }

    @Test
    void centersAreCopied() {
        double[] c = {500, 520};
        DetectorSpec d = DetectorSpec.centers(c, "typed");
        c[0] = 1;
        d.centersNm()[1] = 2;
        assertArrayEquals(new double[] {500, 520}, d.centersNm());
        assertEquals(d, DetectorSpec.centers(new double[] {500, 520}, "typed"));
    }
}
