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

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** How many Python processes a job gets: the preference, or automatic, capped by free memory. */
public final class WorkerSizing {

    /** Memory budget per process: about 280 MB measured plus tile buffers. */
    public static final long BYTES_PER_WORKER = 450L * 1024 * 1024;
    /** Upper limit of the automatic choice. */
    public static final int AUTO_MAX = 4;

    /**
     * @param requested what was asked for (0 = automatic)
     * @param wanted the automatic or requested count before the memory cap
     * @param count what the job gets
     * @param memoryCapped true when free memory lowered the count
     * @param availableBytes free physical memory used for the cap, or -1 when unknown
     */
    public record Count(int requested, int wanted, int count, boolean memoryCapped, long availableBytes) {
        /** @return one line for the log or a status label */
        public String describe() {
            String base = requested <= 0
                    ? String.format(Locale.ROOT, "%d Python process(es) (automatic)", count)
                    : String.format(Locale.ROOT, "%d Python process(es)", count);
            if (!memoryCapped) {
                return base;
            }
            return base
                    + String.format(
                            Locale.ROOT,
                            ", lowered from %d because only %.1f GB of memory is free",
                            wanted,
                            availableBytes / (1024.0 * 1024 * 1024));
        }
    }

    private WorkerSizing() {}

    /** @return the automatic count: half the cores, at least 1, at most {@link #AUTO_MAX} */
    public static int autoCount(int cores) {
        return Math.max(1, Math.min(AUTO_MAX, cores / 2));
    }

    /**
     * @param preference requested count, 0 or less for automatic
     * @param cores available processors
     * @param availableBytes free physical memory, or a negative value when unknown
     * @return the count to use, at least 1
     */
    public static Count resolve(int preference, int cores, long availableBytes) {
        int wanted = preference <= 0 ? autoCount(cores) : Math.min(preference, Math.max(1, cores));
        int count = wanted;
        boolean capped = false;
        if (availableBytes >= 0) {
            int byMemory = (int) Math.max(1, Math.min(Integer.MAX_VALUE, availableBytes / BYTES_PER_WORKER));
            if (byMemory < wanted) {
                count = byMemory;
                capped = true;
            }
        }
        return new Count(Math.max(0, preference), wanted, count, capped, availableBytes);
    }

    /** {@link #resolve(int, int, long)} for this machine. */
    public static Count resolve(int preference) {
        return resolve(preference, Runtime.getRuntime().availableProcessors(), availableMemoryBytes());
    }

    /**
     * Physical memory available to new processes: {@code MemAvailable} from {@code /proc/meminfo}
     * on Linux (free memory alone ignores reclaimable cache), else the OS free-memory figure.
     *
     * @return bytes, or -1 when unknown
     */
    public static long availableMemoryBytes() {
        Path meminfo = Path.of("/proc/meminfo");
        if (Files.isReadable(meminfo)) {
            try {
                long kb = parseMemAvailableKb(Files.readString(meminfo, StandardCharsets.US_ASCII));
                if (kb >= 0) {
                    return kb * 1024;
                }
            } catch (IOException | RuntimeException e) {
                // fall through to the MXBean
            }
        }
        try {
            var os = ManagementFactory.getOperatingSystemMXBean();
            if (os instanceof com.sun.management.OperatingSystemMXBean sun) {
                return sun.getFreeMemorySize();
            }
        } catch (RuntimeException | LinkageError e) {
            // unknown
        }
        return -1;
    }

    /** @return the {@code MemAvailable} value in kB, or -1 when absent */
    static long parseMemAvailableKb(String meminfo) {
        for (String line : meminfo.split("\n")) {
            if (line.startsWith("MemAvailable:")) {
                String[] parts = line.substring("MemAvailable:".length()).trim().split("\\s+");
                return Long.parseLong(parts[0]);
            }
        }
        return -1;
    }
}
