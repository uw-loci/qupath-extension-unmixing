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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.apposed.appose.Service;
import org.apposed.appose.Service.ResponseType;
import org.apposed.appose.Service.Task;
import org.apposed.appose.Service.TaskStatus;
import org.apposed.appose.TaskException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Drives {@link WorkerPool} against real Appose {@link Service}s whose process is {@code
 * fake_pool_worker.py} on the system {@code python3}. Skipped when no {@code python3} is on the
 * PATH.
 */
class WorkerPoolTest {

    private static final Logger logger = LoggerFactory.getLogger(WorkerPoolTest.class);
    private static final String WORKER_RESOURCE = "qupath/ext/unmixing/fake_pool_worker.py";

    @TempDir
    Path tmp;

    private Path workerScript;
    private WorkerPool pool;
    private final Set<Integer> failingSlots = ConcurrentHashMap.newKeySet();
    private final List<Service> launched = new ArrayList<>();

    @BeforeAll
    static void requirePython() {
        boolean available = false;
        try {
            Process p = new ProcessBuilder("python3", "--version")
                    .redirectErrorStream(true)
                    .start();
            available = p.waitFor() == 0;
        } catch (IOException | InterruptedException e) {
            // not available
        }
        assumeTrue(available, "python3 is not on the PATH; skipping the fake-worker tests");
    }

    @BeforeEach
    void setUp() throws IOException {
        workerScript = tmp.resolve("fake_pool_worker.py");
        try (InputStream is = getClass().getClassLoader().getResourceAsStream(WORKER_RESOURCE)) {
            if (is == null) {
                throw new IOException("Missing test resource " + WORKER_RESOURCE);
            }
            Files.copy(is, workerScript, StandardCopyOption.REPLACE_EXISTING);
        }
        pool = new WorkerPool("Test", this::launch, logger);
    }

    @AfterEach
    void tearDown() {
        pool.shutdown();
        synchronized (launched) {
            launched.forEach(s -> ApposeSupport.stopWorker(s, 1000, logger));
        }
    }

    /** Starts a fake process and asks it for its PID, as the real start-up check does. */
    private WorkerSlot.Started launch(int index) throws IOException {
        if (failingSlots.contains(index)) {
            throw new IOException("slot " + index + " set to fail");
        }
        Service service = new Service(tmp.toFile(), "python3", "-I", workerScript.toString());
        synchronized (launched) {
            launched.add(service);
        }
        try {
            Task check = service.task("#fake: complete\n");
            check.waitFor();
            return new WorkerSlot.Started(service, ((Number) check.outputs.get("pid")).longValue());
        } catch (InterruptedException | TaskException e) {
            throw new IOException(e);
        }
    }

    private static long pidOf(Task task) {
        return ((Number) task.outputs.get("pid")).longValue();
    }

    @Test
    void twoTasksRunAtTheSameTimeOnTwoProcesses() throws Exception {
        pool.startCore();
        assertEquals(2, pool.grow(2));
        Set<Long> slotPids = new HashSet<>();
        pool.slots().forEach(s -> slotPids.add(s.pid()));
        assertEquals(2, slotPids.size(), "two distinct PIDs");

        Path meet = Files.createDirectory(tmp.resolve("meet"));
        Map<String, Object> results = new ConcurrentHashMap<>();
        List<Thread> threads = new ArrayList<>();
        for (String[] pair : new String[][] {{"a", "b"}, {"b", "a"}}) {
            Thread t = new Thread(() -> {
                try {
                    Task task = pool.run(
                            "rendezvous",
                            "#fake: rendezvous " + meet + " " + pair[0] + " " + pair[1] + "\n",
                            null,
                            null);
                    results.put(pair[0], task);
                } catch (IOException e) {
                    results.put(pair[0], e);
                }
            });
            t.start();
            threads.add(t);
        }
        for (Thread t : threads) {
            t.join(30_000);
        }

        // Each task waits for the other to start, so both finishing proves they overlapped.
        Task a = assertInstanceOf(Task.class, results.get("a"), () -> String.valueOf(results.get("a")));
        Task b = assertInstanceOf(Task.class, results.get("b"), () -> String.valueOf(results.get("b")));
        assertEquals(TaskStatus.COMPLETE, a.status);
        assertEquals(TaskStatus.COMPLETE, b.status);
        assertNotEquals(pidOf(a), pidOf(b));
        assertEquals(slotPids, Set.of(pidOf(a), pidOf(b)));
        assertEquals(2, pool.idleCount(), "both slots back in the idle queue");
    }

    @Test
    void cancelRestartsTheBusyProcessAndItRejoins() throws Exception {
        pool.startCore();
        long oldPid = pool.slots().get(0).pid();
        CountDownLatch started = new CountDownLatch(1);
        AtomicReference<Object> outcome = new AtomicReference<>();
        Thread runner = new Thread(() -> {
            try {
                outcome.set(pool.run("hold", "#fake: hold\n", null, new ApposeTaskRunner.Options().listener(e -> {
                            if (e.responseType == ResponseType.UPDATE) {
                                started.countDown();
                            }
                        })));
            } catch (IOException e) {
                outcome.set(e);
            }
        });
        runner.start();
        assertTrue(started.await(10, TimeUnit.SECONDS), "task started");
        assertEquals(0, pool.idleCount());

        assertEquals(1, pool.restartBusy());
        runner.join(15_000);
        assertFalse(runner.isAlive(), "the canceled task returned");
        assertInstanceOf(IOException.class, outcome.get(), "a canceled task fails");

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (pool.idleCount() == 0 && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertEquals(1, pool.idleCount(), "restarted slot rejoined the idle queue");
        long newPid = pool.slots().get(0).pid();
        assertNotEquals(oldPid, newPid, "a new process");
        assertEquals(newPid, pidOf(pool.run("after", "#fake: complete\n", null, null)));
    }

    @Test
    void restartForOneThreadLeavesTheOtherThreadsTaskRunning() throws Exception {
        pool.startCore();
        pool.grow(2);
        CountDownLatch started = new CountDownLatch(2);
        AtomicReference<Object> outcomeA = new AtomicReference<>();
        AtomicReference<Object> outcomeB = new AtomicReference<>();
        Thread a = holdOn(started, outcomeA);
        Thread b = holdOn(started, outcomeB);
        assertTrue(started.await(10, TimeUnit.SECONDS), "both tasks started");

        assertEquals(1, pool.restartBusyFor(a), "only the process running thread A's task restarts");
        a.join(15_000);
        assertFalse(a.isAlive(), "thread A's task returned");
        assertInstanceOf(IOException.class, outcomeA.get(), "thread A's task failed");
        assertTrue(b.isAlive(), "thread B's task is still running");

        assertEquals(1, pool.restartBusy());
        b.join(15_000);
        assertFalse(b.isAlive());
    }

    private Thread holdOn(CountDownLatch started, AtomicReference<Object> outcome) {
        Thread t = new Thread(() -> {
            try {
                outcome.set(pool.run("hold", "#fake: hold\n", null, new ApposeTaskRunner.Options().listener(e -> {
                            if (e.responseType == ResponseType.UPDATE) {
                                started.countDown();
                            }
                        })));
            } catch (IOException e) {
                outcome.set(e);
            }
        });
        t.start();
        return t;
    }

    @Test
    void aProcessBeingRestartedIsStillStoppedIfQuPathExitsMeanwhile() throws Exception {
        pool.startCore();
        WorkerSlot slot = pool.slots().get(0);
        Service old = slot.current();
        CountDownLatch started = new CountDownLatch(1);
        Thread runner = new Thread(() -> {
            try {
                pool.run("hold", "#fake: hold\n", null, new ApposeTaskRunner.Options().listener(e -> {
                            if (e.responseType == ResponseType.UPDATE) {
                                started.countDown();
                            }
                        }));
            } catch (IOException e) {
                // expected: the restart kills it
            }
        });
        runner.start();
        assertTrue(started.await(10, TimeUnit.SECONDS), "task started");

        assertEquals(1, pool.restartBusy());
        // A busy process ignores the closed stdin, so it lives for the whole stop grace period
        // (as LUMIC does mid-tile). If QuPath exits now, the shutdown hook must still stop it.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (slot.current() == old && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(old.isAlive(), "the old process is still being stopped");
        assertTrue(slot.toStopAtExit() == old, "the shutdown hook would leave the process being stopped running");
        runner.join(15_000);
    }

    @Test
    void shutdownStopsEveryProcessAndRefusesTasks() throws Exception {
        pool.startCore();
        assertEquals(3, pool.grow(3));
        List<Service> services = new ArrayList<>();
        pool.slots().forEach(s -> services.add(s.current()));
        services.forEach(s -> assertTrue(s.isAlive()));

        pool.shutdown();

        services.forEach(s -> assertFalse(s.isAlive(), "stopped"));
        assertEquals(0, pool.size());
        assertThrows(IOException.class, () -> pool.run("late", "#fake: complete\n", null, null));
        assertThrows(IOException.class, () -> pool.grow(2));
    }

    @Test
    void aProcessThatFailsToStartLeavesTheJobOnFewer() throws Exception {
        failingSlots.add(1);
        pool.startCore();
        assertEquals(2, pool.grow(3));
        Set<Integer> indices = new HashSet<>();
        pool.slots().forEach(s -> indices.add(s.index()));
        assertEquals(Set.of(0, 2), indices);
        assertNotNull(pool.run("ok", "#fake: complete\n", null, null));
    }

    @Test
    void shrinkToCoreKeepsOnlySlotZero() throws Exception {
        pool.startCore();
        pool.grow(3);
        Service core = pool.slots().get(0).current();
        List<Service> extras = new ArrayList<>();
        pool.slots().stream().skip(1).forEach(s -> extras.add(s.current()));

        pool.shrinkToCore();

        assertEquals(1, pool.size());
        assertEquals(0, pool.slots().get(0).index());
        assertTrue(core.isAlive());
        extras.forEach(s -> assertFalse(s.isAlive()));
        assertEquals(2, pool.grow(2), "grows again after shrinking");
    }

    @Test
    void replaceWorkerIgnoresAServiceThatIsNoLongerCurrent() throws Exception {
        pool.startCore();
        WorkerSlot slot = pool.slots().get(0);
        Service current = slot.current();
        long pid = slot.pid();
        Service other = new Service(tmp.toFile(), "python3", "-I", workerScript.toString());

        slot.replaceWorker(other);
        assertEquals(pid, slot.pid());
        slot.replaceWorker(current);
        assertNotEquals(pid, slot.pid());
        assertFalse(current.isAlive());
    }
}
