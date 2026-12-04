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
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.List;
import org.junit.jupiter.api.Test;
import qupath.lib.common.ColorTools;
import qupath.lib.images.servers.ImageChannel;

/** Output channel colors, so an unmixed image can be told from its source at a glance. */
class UnmixedImageServerChannelsTest {

    private static final List<ImageChannel> SCAN = List.of(
            ImageChannel.getInstance("DAPI", ColorTools.packRGB(0, 0, 255)),
            ImageChannel.getInstance("FITC", ColorTools.packRGB(0, 255, 0)),
            ImageChannel.getInstance("CY3", ColorTools.packRGB(255, 255, 0)),
            ImageChannel.getInstance("Texas Red", ColorTools.packRGB(255, 0, 0)),
            ImageChannel.getInstance("CY5", ColorTools.packRGB(255, 0, 255)));

    @Test
    void residualIsGrayAndComponentsNamedLikeASourceChannelKeepItsColor() {
        List<ImageChannel> out = UnmixedImageServer.outputChannels(List.of("dapi", "CK", "CD68"), true, SCAN);
        assertEquals(
                List.of("dapi", "CK", "CD68", "Residual"),
                out.stream().map(ImageChannel::getName).toList());
        assertEquals(ColorTools.packRGB(0, 0, 255), out.get(0).getColor());
        assertEquals(UnmixedImageServer.RESIDUAL_COLOR, out.get(3).getColor());
        assertEquals(
                ColorTools.red(UnmixedImageServer.RESIDUAL_COLOR), ColorTools.green(UnmixedImageServer.RESIDUAL_COLOR));
        assertEquals(
                ColorTools.red(UnmixedImageServer.RESIDUAL_COLOR), ColorTools.blue(UnmixedImageServer.RESIDUAL_COLOR));
    }

    @Test
    void componentsWithoutAMatchKeepTheDefaultColors() {
        List<ImageChannel> out = UnmixedImageServer.outputChannels(List.of("EGFP", "mCherry"), false, SCAN);
        assertEquals(2, out.size());
        assertEquals(ImageChannel.getDefaultChannelColor(0), out.get(0).getColor());
        assertEquals(ImageChannel.getDefaultChannelColor(1), out.get(1).getColor());
        assertNotEquals(UnmixedImageServer.RESIDUAL_COLOR, out.get(1).getColor());
    }
}
