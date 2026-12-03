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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.apposed.appose.Service.Task;
import org.slf4j.Logger;

/**
 * A set of Python processes that run tasks side by side, one task per process.
 *
 * <p>Slot 0 is started by {@link #startCore()} and kept between jobs; {@link #grow(int)} adds
 * slots for a job and {@link #shrinkToCore()} stops them afterwards. {@link #run} takes an idle
 * slot, runs the task through the shared {@link ApposeTaskRunner} with the slot as its {@link
 * ApposeTaskRunner.WorkerSource}, and returns the slot. {@link #restartBusy()} is how a job is
 * canceled: LUMIC's loops cannot be interrupted, so each busy process is replaced.
 */
public final class WorkerPool {

    /** Grace period for a process being restarted on cancel. */
    static final long RESTART_GRACE_MS = 3000;
    /** Grace period at shutdown. */
    static final long SHUTDOWN_GRACE_MS = 5000;

    private final String label;
    private final WorkerSlot.Launcher launcher;
    private final Logger logger;

    private final List<WorkerSlot> slots = new ArrayList<>(); // guarded by this
    private final BlockingQueue<WorkerSlot> idle = new LinkedBlockingQueue<>();
    private final Object growLock = new Object();
    private volatile boolean closed;

    /**
     * @param label extension name for log lines
     * @param launcher starts and checks one process
     * @param logger where pool events are logged
     */
    public WorkerPool(String label, WorkerSlot.Launcher launcher, Logger logger) {
        this.label = label;
        this.launcher = launcher;
        this.logger = logger;
    }

    /** Starts slot 0 if it is not running yet. */
    public void startCore() throws IOException {
        synchronized (growLock) {
            ensureOpen();
            synchronized (this) {
                if (!slots.isEmpty()) {
                    return;
                }
            }
            WorkerSlot core = new WorkerSlot(0, launcher, logger);
            core.start();
            synchronized (this) {
                slots.add(core);
                idle.offer(core);
            }
        }
    }

    /**
     * Grows the pool to {@code n} processes, starting the missing ones in parallel. A process that
     * fails to start is logged and left out; the job runs on fewer.
     *
     * @param n wanted number of processes, including slot 0
     * @return the number of processes now in the pool
     */
    public int grow(int n) throws IOException {
        synchronized (growLock) {
            ensureOpen();
            List<Integer> missing = new ArrayList<>();
            synchronized (this) {
                int active = 0;
                for (WorkerSlot s : slots) {
                    if (s.retire && active < n) {
                        s.retire = false; // still running from the last job: keep it
                    }
                    if (!s.retire) {
                        active++;
                    }
                }
                TreeSet<Integer> used = new TreeSet<>();
                slots.forEach(s -> used.add(s.index()));
                for (int i = 0; missing.size() < n - active; i++) {
                    if (!used.contains(i)) {
                        missing.add(i);
                    }
                }
            }
            if (missing.isEmpty()) {
                return size();
            }
            long t0 = System.nanoTime();
            List<Thread> threads = new ArrayList<>();
            for (int index : missing) {
                Thread t = new Thread(
                        () -> {
                            WorkerSlot slot = new WorkerSlot(index, launcher, logger);
                            try {
                                slot.start();
                            } catch (IOException | RuntimeException e) {
                                logger.warn(
                                        "{}: Python process w{} failed to start; continuing with fewer: {}",
                                        label,
                                        index,
                                        e.getMessage());
                                slot.stop(1000);
                                return;
                            }
                            boolean keep;
                            synchronized (this) {
                                keep = !closed;
                                if (keep) {
                                    slots.add(slot);
                                    idle.offer(slot);
                                }
                            }
                            if (!keep) {
                                slot.stop(1000);
                            }
                        },
                        "unmixing-start-w" + index);
                t.setDaemon(true);
                t.start();
                threads.add(t);
            }
            for (Thread t : threads) {
                try {
                    t.join();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException(label + ": interrupted while starting Python processes", e);
                }
            }
            int size = size();
            logger.info(
                    "{}: {} Python processes running (wanted {}); start-up took {} ms",
                    label,
                    size,
                    n,
                    ApposeSupport.elapsedMs(t0));
            return size;
        }
    }

    /**
     * Runs a task on the next idle process, waiting for one if all are busy.
     *
     * @param taskName short name for log lines
     * @param script the Python to run
     * @param inputs task inputs; may be null
     * @param options runner options; null for the defaults
     * @return the finished task
     * @throws IOException if the task failed, the pool is shut down, or the thread was interrupted
     */
    public Task run(String taskName, String script, Map<String, Object> inputs, ApposeTaskRunner.Options options)
            throws IOException {
        WorkerSlot slot = take();
        try {
            return ApposeTaskRunner.run(label, slot, taskName, script, inputs, options);
        } finally {
            release(slot);
        }
    }

    private WorkerSlot take() throws IOException {
        try {
            while (true) {
                ensureOpen();
                synchronized (this) {
                    if (slots.isEmpty()) {
                        throw new IOException(label + ": no Python process is running");
                    }
                }
                WorkerSlot slot = idle.poll(250, TimeUnit.MILLISECONDS);
                if (slot == null) {
                    continue;
                }
                synchronized (this) {
                    if (!slots.contains(slot) || slot.retire) {
                        continue; // removed while queued
                    }
                    slot.busy = true;
                    slot.owner = Thread.currentThread();
                }
                return slot;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(label + ": interrupted while waiting for a Python process", e);
        }
    }

    private void release(WorkerSlot slot) {
        synchronized (this) {
            slot.busy = false;
            slot.owner = null;
            if (slot.restarting) {
                return; // the restart thread returns it once the new process is ready
            }
        }
        rejoin(slot);
    }

    /** Puts a slot back in the idle queue, or stops it when it is retired or the pool is closed. */
    private void rejoin(WorkerSlot slot) {
        boolean stop;
        synchronized (this) {
            stop = closed || slot.retire || !slots.contains(slot);
            if (stop) {
                slots.remove(slot);
            } else {
                idle.offer(slot);
            }
        }
        if (stop) {
            slot.stop(RESTART_GRACE_MS);
        }
    }

    /**
     * Replaces every process that is running a task, each on its own background thread. The task
     * fails at once; the slot rejoins the idle queue when its new process is ready.
     *
     * @return the number of processes being restarted
     */
    public int restartBusy() {
        return restartWhere(null);
    }

    /**
     * Replaces only the process running a task for {@code owner} (the thread that called {@link
     * #run}), so canceling one search leaves other tasks running.
     *
     * @return the number of processes being restarted (0 or 1)
     */
    public int restartBusyFor(Thread owner) {
        return owner == null ? 0 : restartWhere(owner);
    }

    private int restartWhere(Thread owner) {
        List<WorkerSlot> busy = new ArrayList<>();
        synchronized (this) {
            for (WorkerSlot s : slots) {
                if (s.busy && !s.restarting && (owner == null || s.owner == owner)) {
                    s.restarting = true;
                    busy.add(s);
                }
            }
        }
        for (WorkerSlot slot : busy) {
            Thread t = new Thread(
                    () -> {
                        try {
                            slot.restart(RESTART_GRACE_MS);
                        } catch (IOException | RuntimeException e) {
                            // The slot rejoins without a process; its next task starts one.
                            logger.error(
                                    "{}: could not restart Python process w{}: {}",
                                    label,
                                    slot.index(),
                                    e.getMessage());
                        }
                        boolean back;
                        synchronized (this) {
                            slot.restarting = false;
                            back = !slot.busy;
                        }
                        if (back) {
                            rejoin(slot);
                        }
                    },
                    "unmixing-restart-w" + slot.index());
            t.setDaemon(true);
            t.start();
        }
        if (!busy.isEmpty()) {
            logger.info("{}: restarting {} busy Python process(es)", label, busy.size());
        }
        return busy.size();
    }

    /** Stops every process except slot 0. Busy ones stop when their task ends. */
    public void shrinkToCore() {
        List<WorkerSlot> toStop = new ArrayList<>();
        synchronized (this) {
            for (WorkerSlot s : new ArrayList<>(slots)) {
                if (s.index() == 0) {
                    continue;
                }
                s.retire = true;
                if (!s.busy && !s.restarting) {
                    idle.remove(s);
                    slots.remove(s);
                    toStop.add(s);
                }
            }
        }
        for (WorkerSlot s : toStop) {
            s.stop(RESTART_GRACE_MS);
        }
        if (!toStop.isEmpty()) {
            logger.info("{}: stopped {} extra Python process(es)", label, toStop.size());
        }
    }

    /** Restarts slot 0, e.g. after its process died. */
    public void restartCore() throws IOException {
        WorkerSlot core;
        synchronized (this) {
            core = slots.stream().filter(s -> s.index() == 0).findFirst().orElse(null);
        }
        if (core == null) {
            startCore();
        } else {
            core.restart(RESTART_GRACE_MS);
        }
    }

    /** Stops every process in parallel and refuses further tasks. */
    public void shutdown() {
        List<WorkerSlot> all;
        synchronized (this) {
            closed = true;
            all = new ArrayList<>(slots);
            slots.clear();
            idle.clear();
        }
        List<Thread> threads = new ArrayList<>();
        for (WorkerSlot s : all) {
            Thread t = new Thread(() -> s.stop(SHUTDOWN_GRACE_MS), "unmixing-stop-w" + s.index());
            t.setDaemon(true);
            t.start();
            threads.add(t);
        }
        for (Thread t : threads) {
            try {
                t.join(SHUTDOWN_GRACE_MS + 2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (!all.isEmpty()) {
            logger.info("{}: stopped {} Python process(es)", label, all.size());
        }
    }

    /** @return true once {@link #shutdown()} has been called */
    public boolean isClosed() {
        return closed;
    }

    /** @return the number of processes in the pool, busy or idle */
    public synchronized int size() {
        return slots.size();
    }

    /** @return the number of processes waiting for a task */
    public int idleCount() {
        return idle.size();
    }

    /** @return true when slot 0 has a running process */
    public synchronized boolean isCoreAlive() {
        return slots.stream().anyMatch(s -> s.index() == 0 && s.isAlive());
    }

    /** @return the slots, in index order, as a snapshot */
    public synchronized List<WorkerSlot> slots() {
        List<WorkerSlot> copy = new ArrayList<>(slots);
        copy.sort((a, b) -> Integer.compare(a.index(), b.index()));
        return copy;
    }

    private void ensureOpen() throws IOException {
        if (closed) {
            throw new IOException(label + ": the Python processes have been shut down");
        }
    }
}
