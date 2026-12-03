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
import org.apposed.appose.Service;
import org.slf4j.Logger;

/**
 * One Python process of a {@link WorkerPool}. The slot, not its {@link Service}, is the ownership
 * token: the service is replaced on restart while the slot stays.
 */
public final class WorkerSlot implements ApposeTaskRunner.WorkerSource {

    /** Starts and checks one Python process for slot {@code index}. */
    @FunctionalInterface
    public interface Launcher {
        /**
         * @param index slot number, used in log prefixes
         * @return a started, verified process
         */
        Started launch(int index) throws IOException;
    }

    /**
     * A started process.
     *
     * @param service the Appose service
     * @param pid the Python process ID it reported, or -1 when unknown
     */
    public record Started(Service service, long pid) {}

    private final int index;
    private final Launcher launcher;
    private final Logger logger;

    private volatile Service service;
    /** A process being stopped (restart or stop); the shutdown hook stops it if QuPath exits first. */
    private volatile Service stopping;

    private volatile long pid = -1;
    private Thread shutdownHook;

    // Pool bookkeeping, guarded by the owning pool's monitor.
    boolean busy;
    boolean restarting;
    /** Thread whose task the slot is running; null when idle. */
    Thread owner;

    boolean retire;

    WorkerSlot(int index, Launcher launcher, Logger logger) {
        this.index = index;
        this.launcher = launcher;
        this.logger = logger;
    }

    /** @return the slot number (0 = the process kept warm between jobs) */
    public int index() {
        return index;
    }

    /** @return the Python process ID, or -1 while none is running */
    public long pid() {
        return pid;
    }

    /** @return the current service, or null while none is running */
    Service current() {
        return service;
    }

    /** @return the process to stop when the JVM exits: the current one, else one still being stopped */
    Service toStopAtExit() {
        Service s = service;
        return s != null ? s : stopping;
    }

    /** @return true when a process is running */
    public boolean isAlive() {
        Service s = service;
        return s != null && s.isAlive();
    }

    /** Starts the process; registers this slot's JVM shutdown hook once. */
    synchronized void start() throws IOException {
        long t0 = System.nanoTime();
        Started started = launcher.launch(index);
        if (started == null || started.service() == null) {
            throw new IOException("Python process w" + index + " did not start");
        }
        service = started.service();
        pid = started.pid();
        if (shutdownHook == null) {
            shutdownHook = ApposeSupport.registerShutdownHook("unmixing-worker-" + index, this::toStopAtExit, logger);
        }
        logger.info("Python process w{} started (PID {}) in {} ms", index, pid, ApposeSupport.elapsedMs(t0));
    }

    /** Stops the current process (if any) and starts a new one. */
    synchronized void restart(long graceMs) throws IOException {
        Service old = service;
        long oldPid = pid;
        stopping = old; // before service is cleared, so the shutdown hook always sees one of them
        service = null;
        pid = -1;
        logger.info("Restarting Python process w{} (PID {})", index, oldPid);
        try {
            ApposeSupport.stopWorker(old, graceMs, logger);
        } finally {
            stopping = null;
        }
        start();
    }

    /** Stops the process and removes the shutdown hook. */
    synchronized void stop(long graceMs) {
        Service old = service;
        stopping = old;
        service = null;
        pid = -1;
        try {
            ApposeSupport.stopWorker(old, graceMs, logger);
        } finally {
            stopping = null;
        }
        ApposeSupport.removeShutdownHook(shutdownHook);
        shutdownHook = null;
    }

    @Override
    public Service worker() throws IOException {
        Service s = service;
        if (s != null && s.isAlive()) {
            return s;
        }
        synchronized (this) {
            s = service;
            if (s != null && s.isAlive()) {
                return s;
            }
            if (s != null) {
                logger.warn("Python process w{} is not running; starting a new one", index);
                ApposeSupport.stopWorker(s, 1000, logger);
                service = null;
            }
            start();
            return service;
        }
    }

    @Override
    public synchronized void replaceWorker(Service stale) throws IOException {
        if (service != stale) {
            return;
        }
        restart(3000);
    }

    @Override
    public String toString() {
        return "w" + index + " (PID " + pid + ")";
    }
}
