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

import java.awt.image.BufferedImage;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import qupath.lib.regions.RegionRequest;

class StopOnCancelServerTest {

    @Test
    void readsPassThroughUntilCanceledThenAreZeros() throws Exception {
        double[][] basis = {{1, 2, 3}, {3, 2, 1}};
        AtomicBoolean canceled = new AtomicBoolean();
        try (var source = new UnmixImageJobTest.BandsServer(basis, 3);
                var server = new StopOnCancelServer(source, canceled::get)) {
            RegionRequest rr = RegionRequest.createInstance(server.getPath(), 2.0, 0, 0, 100, 60);

            BufferedImage before = server.readRegion(rr);
            assertEquals(1000.0 * 1 + 0 * 3, before.getRaster().getSampleDouble(0, 0, 0), 1.0);

            canceled.set(true);
            BufferedImage after = server.readRegion(rr);
            assertEquals(50, after.getWidth());
            assertEquals(30, after.getHeight());
            assertEquals(3, after.getRaster().getNumBands());
            assertEquals(0.0, after.getRaster().getSampleDouble(10, 10, 2), 0.0);
        }
    }
}
