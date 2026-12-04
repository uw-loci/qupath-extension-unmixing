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

    private static final long MB = 1024L * 1024;

    /*
     * Peak memory of one Python process on 512 x 512 tiles, fitted (rounded up) to whole runs
     * measured on Linux, including about 50 MB for its pixi launcher and multiprocessing helper.
     */
    static final long BASE_BYTES = 220 * MB;
    static final long BYTES_PER_CHANNEL = 25 * MB / 2;
    static final long BYTES_PER_COMPONENT = 4 * MB;
    /*
     * Added per process when it runs the GPU solver (CUDA's host-side memory): whole runs on Linux
     * measured 186 MB (5 channels, 4 components) and 247 MB (32 channels, 8 components) more per
     * process than the same runs on the CPU.
     */
    static final long GPU_EXTRA_BYTES = 256 * MB;
    /** Upper limit of the automatic choice. */
    public static final int AUTO_MAX = 4;

    /**
     * @param requested what was asked for (0 = automatic)
     * @param wanted the automatic or requested count before the memory cap
     * @param count what the job gets
     * @param memoryCapped true when free memory lowered the count
     * @param availableBytes free physical memory used for the cap, or -1 when unknown
     * @param bytesPerWorker memory allowed per process, or -1 when not known (no cap)
     */
    public record Count(
            int requested, int wanted, int count, boolean memoryCapped, long availableBytes, long bytesPerWorker) {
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
                            ", lowered from %d because only %.1f GB of memory is free (about %.2f GB per " + "process)",
                            wanted,
                            availableBytes / (1024.0 * 1024 * 1024),
                            bytesPerWorker / (1024.0 * 1024 * 1024));
        }
    }

    private WorkerSizing() {}

    /** @return the automatic count: half the cores, at least 1, at most {@link #AUTO_MAX} */
    public static int autoCount(int cores) {
        return Math.max(1, Math.min(AUTO_MAX, cores / 2));
    }

    /**
     * Memory one Python process takes while unmixing tiles of an image.
     *
     * @param channels image channels
     * @param components reference components
     * @return bytes, or -1 when the image or references are not known yet (channels or
     *     components 0 or less)
     */
    public static long bytesPerWorker(int channels, int components) {
        return bytesPerWorker(channels, components, false);
    }

    /**
     * Memory one Python process takes while unmixing tiles of an image.
     *
     * @param channels image channels
     * @param components reference components
     * @param gpu true when the process runs the GPU solver
     * @return bytes, or -1 when the image or references are not known yet (channels or
     *     components 0 or less)
     */
    public static long bytesPerWorker(int channels, int components, boolean gpu) {
        if (channels <= 0 || components <= 0) {
            return -1;
        }
        return BASE_BYTES
                + channels * BYTES_PER_CHANNEL
                + components * BYTES_PER_COMPONENT
                + (gpu ? GPU_EXTRA_BYTES : 0);
    }

    /**
     * @param preference requested count, 0 or less for automatic
     * @param cores available processors
     * @param availableBytes free physical memory, or a negative value when unknown
     * @param bytesPerWorker memory per process ({@link #bytesPerWorker}), or a negative value when
     *     unknown; either unknown means no memory cap
     * @return the count to use, at least 1
     */
    public static Count resolve(int preference, int cores, long availableBytes, long bytesPerWorker) {
        int wanted = preference <= 0 ? autoCount(cores) : Math.min(preference, Math.max(1, cores));
        int count = wanted;
        boolean capped = false;
        if (availableBytes >= 0 && bytesPerWorker > 0) {
            int byMemory = (int) Math.max(1, Math.min(Integer.MAX_VALUE, availableBytes / bytesPerWorker));
            if (byMemory < wanted) {
                count = byMemory;
                capped = true;
            }
        }
        return new Count(Math.max(0, preference), wanted, count, capped, availableBytes, bytesPerWorker);
    }

    /**
     * {@link #resolve(int, int, long, long)} for this machine.
     *
     * @param preference requested count, 0 or less for automatic
     * @param channels image channels, or 0 when not known yet (then free memory is not checked)
     * @param components reference components, or 0 when not known yet
     * @return the count to use, at least 1
     */
    public static Count resolve(int preference, int channels, int components) {
        return resolve(preference, channels, components, false);
    }

    /**
     * {@link #resolve(int, int, long, long)} for this machine.
     *
     * @param preference requested count, 0 or less for automatic
     * @param channels image channels, or 0 when not known yet (then free memory is not checked)
     * @param components reference components, or 0 when not known yet
     * @param gpu true when the processes will run the GPU solver
     * @return the count to use, at least 1
     */
    public static Count resolve(int preference, int channels, int components, boolean gpu) {
        return resolve(
                preference,
                Runtime.getRuntime().availableProcessors(),
                availableMemoryBytes(),
                bytesPerWorker(channels, components, gpu));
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
