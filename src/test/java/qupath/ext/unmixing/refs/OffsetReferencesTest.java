/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.refs;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static qupath.ext.unmixing.refs.AnnotationReferencesTest.A;
import static qupath.ext.unmixing.refs.AnnotationReferencesTest.B;
import static qupath.ext.unmixing.refs.AnnotationReferencesTest.rect;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import qupath.ext.unmixing.inputs.ImageExposures;
import qupath.ext.unmixing.inputs.OffsetSpec;
import qupath.ext.unmixing.spectra.ReferenceSet;
import qupath.lib.objects.PathObject;

class OffsetReferencesTest {

    static AnnotationReferences.Options with(OffsetSpec offset) {
        return new AnnotationReferences.Options(AnnotationReferences.GROUP_AUTO, false, true, offset);
    }

    @Test
    void theBackgroundClassMedianIsSubtractedAndTheBackgroundIsNotAComponent() throws Exception {
        var data = AnnotationReferencesTest.image();
        PathObject dye = rect(10, 20, 20, 10, "Dye", null);
        PathObject bg = rect(60, 10, 30, 20, "Background", null);
        PathObject other = rect(70, 32, 10, 5, "Other", null);
        data.getHierarchy().addObjects(List.of(dye, bg, other));
        var runner = new AnnotationReferencesTest.FakeRegionRunner();

        var r = AnnotationReferences.measure(
                runner,
                data,
                "img",
                "7",
                null,
                List.of(dye, bg, other),
                with(new OffsetSpec(null, "Background")),
                null,
                null);

        assertEquals(
                List.of("Dye", "Other"),
                r.components().stream().map(ReferenceDraft.Component::name).toList());
        double[] expected = new double[A.length];
        for (int c = 0; c < A.length; c++) {
            expected[c] = A[c] - B[c];
        }
        assertArrayEquals(expected, r.components().get(0).values(), 1e-9);
        assertArrayEquals(new double[] {0, 0, 0, 0}, r.components().get(1).values(), 1e-9);
        Map<String, Object> p = r.components().get(0).provenance();
        assertEquals(List.of(50.0, 60.0, 70.0, 80.0), p.get(ReferenceSet.KEY_OFFSET));
        assertTrue(
                String.valueOf(p.get("offset_source"))
                        .contains("median of 600 pixels in 1 annotation(s) of class Background"),
                String.valueOf(p.get("offset_source")));
        assertFalse(p.containsKey(ReferenceSet.KEY_EXPOSURES), "no exposures known: none recorded");
    }

    @Test
    void enteredOffsetsAndEnteredExposuresAreRecordedPerComponent() throws Exception {
        var data = AnnotationReferencesTest.image();
        PathObject dye = rect(10, 20, 20, 10, "Dye", null);
        var runner = new AnnotationReferencesTest.FakeRegionRunner();
        var r = AnnotationReferences.measure(
                runner,
                data,
                "img",
                "7",
                Map.of(ImageExposures.KEY_METADATA, "10, 10, 20, 20"),
                List.of(dye),
                with(new OffsetSpec(new double[] {1, 2, 3, 4}, "")),
                null,
                null);
        assertArrayEquals(
                new double[] {99, 198, 297, 396}, r.components().get(0).values(), 1e-9);
        Map<String, Object> p = r.components().get(0).provenance();
        assertEquals(List.of(10.0, 10.0, 20.0, 20.0), p.get(ReferenceSet.KEY_EXPOSURES));
        assertEquals(ImageExposures.SOURCE_METADATA, p.get("exposure_source"));
        assertEquals(List.of(1.0, 2.0, 3.0, 4.0), p.get(ReferenceSet.KEY_OFFSET));
    }

    @Test
    void anImageWithoutTheBackgroundClassIsRefusedWithTheReason() {
        var data = AnnotationReferencesTest.image();
        PathObject dye = rect(10, 20, 20, 10, "Dye", null);
        data.getHierarchy().addObject(dye);
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> AnnotationReferences.measure(
                        new AnnotationReferencesTest.FakeRegionRunner(),
                        data,
                        "img",
                        "7",
                        null,
                        List.of(dye),
                        with(new OffsetSpec(null, "Background")),
                        null,
                        null));
        assertTrue(e.getMessage().contains("img has no area annotation of class Background"), e.getMessage());
    }
}
