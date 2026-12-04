/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class WorkerSizingTest {

    private static final long GB = 1024L * 1024 * 1024;
    private static final long LUCA = WorkerSizing.bytesPerWorker(5, 4);
    private static final long BANDS32 = WorkerSizing.bytesPerWorker(32, 8);

    @Test
    void automaticIsHalfTheCoresBetweenOneAndFour() {
        assertEquals(1, WorkerSizing.autoCount(1));
        assertEquals(1, WorkerSizing.autoCount(2));
        assertEquals(3, WorkerSizing.autoCount(6));
        assertEquals(4, WorkerSizing.autoCount(32));
    }

    @Test
    void preferenceWinsWhenMemoryAllows() {
        WorkerSizing.Count c = WorkerSizing.resolve(3, 16, 64 * GB, LUCA);
        assertEquals(3, c.count());
        assertFalse(c.memoryCapped());
    }

    @Test
    void preferenceIsLimitedToTheCoreCount() {
        assertEquals(4, WorkerSizing.resolve(12, 4, 64 * GB, LUCA).count());
    }

    @Test
    void freeMemoryCapsTheCount() {
        // 1 GB free fits three 5-channel, 4-component processes (0.29 GB each)
        WorkerSizing.Count c = WorkerSizing.resolve(0, 16, GB, LUCA);
        assertEquals(3, c.count());
        assertTrue(c.memoryCapped());
        assertTrue(c.describe().contains("lowered from 4"), c.describe());
    }

    @Test
    void moreChannelsAllowFewerProcessesInTheSameMemory() {
        // Measured peaks: 0.29 GB per process at 5 channels / 4 components, 0.63 GB at 32 / 8.
        assertEquals(4, WorkerSizing.resolve(0, 16, 2 * GB, LUCA).count());
        assertEquals(3, WorkerSizing.resolve(0, 16, 2 * GB, BANDS32).count());
    }

    @Test
    void theEstimateCoversEveryMeasuredRun() {
        // Python peak (VmHWM) + 50 MB launcher and helper, whole runs on Linux.
        assertCovers(240 + 50, 5, 4);
        assertCovers(540 + 50, 32, 2);
        assertCovers(581 + 50, 32, 4);
        assertCovers(582 + 50, 32, 8);
    }

    @Test
    void gpuProcessesAreAllowedTheirMeasuredExtraMemory() {
        // Summed RSS of four processes (with launchers), GPU run minus CPU run, whole runs on Linux.
        long luca = (1817 - 1071) * 1024L * 1024 / 4;
        long bands32 = (2854 - 1862) * 1024L * 1024 / 4;
        assertTrue(WorkerSizing.bytesPerWorker(5, 4, true) - WorkerSizing.bytesPerWorker(5, 4) >= luca);
        assertTrue(WorkerSizing.bytesPerWorker(32, 8, true) - WorkerSizing.bytesPerWorker(32, 8) >= bands32);
        assertEquals(WorkerSizing.bytesPerWorker(5, 4), WorkerSizing.bytesPerWorker(5, 4, false));
    }

    private static void assertCovers(long measuredMb, int channels, int components) {
        long estimate = WorkerSizing.bytesPerWorker(channels, components);
        long measured = measuredMb * 1024 * 1024;
        assertTrue(estimate >= measured, channels + " channels, " + components + " components");
        assertTrue(estimate <= measured * 1.10, "more than 10 % above the measured run: " + estimate);
    }

    @Test
    void neverBelowOneEvenWithNoFreeMemory() {
        assertEquals(1, WorkerSizing.resolve(4, 8, 0, LUCA).count());
    }

    @Test
    void unknownMemoryDoesNotCap() {
        WorkerSizing.Count c = WorkerSizing.resolve(0, 8, -1, LUCA);
        assertEquals(4, c.count());
        assertFalse(c.memoryCapped());
    }

    @Test
    void unknownImageOrReferencesDoNotCap() {
        assertEquals(-1, WorkerSizing.bytesPerWorker(0, 0));
        WorkerSizing.Count c = WorkerSizing.resolve(0, 8, 1, WorkerSizing.bytesPerWorker(0, 4));
        assertEquals(4, c.count());
        assertFalse(c.memoryCapped());
    }

    @Test
    void readsMemAvailableFromProcMeminfo() {
        String meminfo = "MemTotal:       32768000 kB\nMemFree:         1000000 kB\n"
                + "MemAvailable:   20000000 kB\nBuffers:          100 kB\n";
        assertEquals(20000000L, WorkerSizing.parseMemAvailableKb(meminfo));
        assertEquals(-1L, WorkerSizing.parseMemAvailableKb("MemTotal: 1 kB\n"));
    }
}
