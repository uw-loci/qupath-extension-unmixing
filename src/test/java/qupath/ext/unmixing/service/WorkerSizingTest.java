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

    @Test
    void automaticIsHalfTheCoresBetweenOneAndFour() {
        assertEquals(1, WorkerSizing.autoCount(1));
        assertEquals(1, WorkerSizing.autoCount(2));
        assertEquals(3, WorkerSizing.autoCount(6));
        assertEquals(4, WorkerSizing.autoCount(32));
    }

    @Test
    void preferenceWinsWhenMemoryAllows() {
        WorkerSizing.Count c = WorkerSizing.resolve(3, 16, 64 * GB);
        assertEquals(3, c.count());
        assertFalse(c.memoryCapped());
    }

    @Test
    void preferenceIsLimitedToTheCoreCount() {
        assertEquals(4, WorkerSizing.resolve(12, 4, 64 * GB).count());
    }

    @Test
    void freeMemoryCapsTheCount() {
        // 1 GB free fits two 450 MB processes
        WorkerSizing.Count c = WorkerSizing.resolve(0, 16, GB);
        assertEquals(2, c.count());
        assertTrue(c.memoryCapped());
        assertTrue(c.describe().contains("lowered from 4"), c.describe());
    }

    @Test
    void neverBelowOneEvenWithNoFreeMemory() {
        assertEquals(1, WorkerSizing.resolve(4, 8, 0).count());
    }

    @Test
    void unknownMemoryDoesNotCap() {
        WorkerSizing.Count c = WorkerSizing.resolve(0, 8, -1);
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
