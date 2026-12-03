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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.apposed.appose.Appose;
import org.apposed.appose.Environment;
import org.apposed.appose.Service;
import org.apposed.appose.Service.ResponseType;
import org.apposed.appose.Service.Task;
import org.apposed.appose.TaskException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.unmixing.preferences.UnmixingPreferences;
import qupath.ext.unmixing.run.RunLog;
import qupath.ext.unmixing.ui.PythonConsoleWindow;
import qupath.lib.common.GeneralTools;

/**
 * Owns the Appose environment and the {@link WorkerPool} of Python processes that run LUMIC.
 *
 * <p>LUMIC is installed from PyPI by the bundled {@code pixi.toml}, pinned by the bundled
 * {@code pixi.lock} and installed with {@code pixi install --frozen}. Generic plumbing (manifest
 * staging, pixi, worker shutdown, the thread-death retry) is in the shared copies {@link
 * ApposeSupport} and {@link ApposeTaskRunner}.
 */
public class ApposeUnmixingService {

    private static final Logger logger = LoggerFactory.getLogger(ApposeUnmixingService.class);

    private static final String TITLE = "Spectral Unmixing";
    private static final String RESOURCE_BASE = "qupath/ext/unmixing/";
    private static final String PIXI_TOML_RESOURCE = RESOURCE_BASE + "pixi.toml";
    private static final String PIXI_LOCK_RESOURCE = RESOURCE_BASE + "pixi.lock";
    private static final String SCRIPTS_BASE = RESOURCE_BASE + "scripts/";
    private static final String ENV_NAME = "qupath-unmixing";

    private static ApposeUnmixingService instance;

    private static final String VERIFY_SCRIPT = "import os, platform\n"
            + "from importlib.metadata import version as dist_version\n"
            + "task.outputs['lumic_version'] = lumic_version\n"
            + "task.outputs['init_error'] = str(init_error) if init_error else ''\n"
            + "task.outputs['pid'] = os.getpid()\n"
            + "versions = {'python': platform.python_version()}\n"
            + "for name in ('numpy', 'scipy', 'scikit-learn'):\n"
            + "    try:\n"
            + "        versions[name] = dist_version(name)\n"
            + "    except Exception:\n"
            + "        pass\n"
            + "task.outputs['versions'] = versions\n";

    private volatile Environment environment;
    private volatile WorkerPool pool;
    private volatile boolean initialized;
    private volatile String lumicVersion;
    private volatile Map<String, String> pythonVersions = Map.of();
    private volatile String initError;

    private ApposeUnmixingService() {}

    /** @return the single service instance */
    public static synchronized ApposeUnmixingService getInstance() {
        if (instance == null) {
            instance = new ApposeUnmixingService();
        }
        return instance;
    }

    /** @return true when the environment directory holds a built pixi environment */
    public static boolean isEnvironmentBuilt() {
        return ApposeEnvLocation.isBuilt(getEnvironmentPath());
    }

    /** @return the environment in use this session, or the configured one when none is */
    public static Path getEnvironmentPath() {
        ApposeUnmixingService svc = instance;
        if (svc != null && svc.environment != null) {
            return Path.of(svc.environment.base());
        }
        return configuredEnvironmentPath();
    }

    /** @return where the location preference puts the environment */
    public static Path configuredEnvironmentPath() {
        return ApposeEnvLocation.resolve(UnmixingPreferences.getEnvBaseDir(), ENV_NAME);
    }

    /** @return the LUMIC version the Python process reported, or null before setup */
    public String getLumicVersion() {
        return lumicVersion;
    }

    /**
     * @return Python and package versions the last started process reported ("python", "numpy",
     *     "scipy", "scikit-learn"); empty before setup
     */
    public Map<String, String> getPythonVersions() {
        return pythonVersions;
    }

    /** @return true when the service is set up and its first Python process is alive */
    public boolean isAvailable() {
        WorkerPool p = pool;
        return initialized && initError == null && p != null && p.isCoreAlive();
    }

    /**
     * Builds the environment if needed and starts the first Python process. Idempotent; a dead
     * process is replaced without rebuilding the environment.
     *
     * @param statusCallback receives progress text; may be null
     */
    public synchronized void initialize(Consumer<String> statusCallback) throws IOException {
        if (initialized) {
            if (isAvailable()) {
                report(statusCallback, "Already initialized");
                return;
            }
            logger.warn("{} Python process is not alive; recreating it", TITLE);
            report(statusCallback, "The Python process stopped; restarting it...");
            pool.restartCore();
            return;
        }

        long setupStart = System.nanoTime();
        try {
            report(statusCallback, "Loading environment configuration...");
            String pixiToml = ApposeSupport.loadResource(PIXI_TOML_RESOURCE);
            String pixiLock = ApposeSupport.loadResource(PIXI_LOCK_RESOURCE);

            ClassLoader original = Thread.currentThread().getContextClassLoader();
            Thread.currentThread().setContextClassLoader(ApposeSupport.extensionClassLoader());
            try {
                ApposeSupport.syncManifest(getEnvironmentPath(), pixiToml, pixiLock, logger);

                report(statusCallback, "Building pixi environment (this may take several minutes)...");
                // No .flags("--frozen") here: Appose puts flags before the subcommand, where pixi
                // rejects them. installDependencies() runs `pixi install --frozen` itself.
                var envBuilder = Appose.pixi()
                        .content(pixiToml)
                        .scheme("pixi.toml")
                        .name(ENV_NAME)
                        .logDebug();
                Path configuredDir = configuredEnvDir();
                if (configuredDir != null) {
                    Files.createDirectories(configuredDir);
                    envBuilder.base(configuredDir.toFile());
                }
                environment = envBuilder.build();
                logger.info("Appose environment at {}", environment.base());

                installDependencies(statusCallback);

                report(statusCallback, "Starting Python and checking LUMIC...");
                WorkerPool newPool = new WorkerPool(TITLE, this::launchWorker, logger);
                newPool.startCore();
                pool = newPool;
                String version = lumicVersion;

                String extVersion = GeneralTools.getPackageVersion(ApposeUnmixingService.class);
                logger.info(
                        "{} environment ready: extension {}, LUMIC {}, env {}, setup {} ms",
                        TITLE,
                        extVersion != null ? extVersion : "dev",
                        version,
                        getEnvironmentPath(),
                        ApposeSupport.elapsedMs(setupStart));

                initialized = true;
                initError = null;
                offerPreviousEnvCleanup();
                report(statusCallback, "Setup complete (LUMIC " + version + ")");
            } finally {
                Thread.currentThread().setContextClassLoader(original);
            }
        } catch (Exception e) {
            String fullMsg = ApposeSupport.collectCauseMessages(e);
            initError = e.getMessage();
            initialized = false;
            logger.error("Failed to initialize the {} environment: {}", TITLE, e.getMessage(), e);
            if (ApposeSupport.looksLikeWindowsFileLock(fullMsg)) {
                logger.warn(
                        "pixi install hit a Windows file lock\n{}",
                        ApposeSupport.windowsFileLockAdvice(getEnvironmentPath()));
                report(
                        statusCallback,
                        "Environment install failed: a file was locked. See the log for recovery steps.");
            }
            throw e instanceof IOException ? (IOException) e : new IOException(e);
        }
    }

    /**
     * Starts and checks one Python process for pool slot {@code index}. Appose starts the
     * subprocess on the first task, which is the check here. {@code import numpy} must stay the
     * first line of the init script: on Windows anything else first has deadlocked the stdin pump.
     */
    private WorkerSlot.Started launchWorker(int index) throws IOException {
        Environment env = environment;
        if (env == null) {
            throw new IOException(TITLE + " Python environment is not built");
        }
        ClassLoader original = Thread.currentThread().getContextClassLoader();
        Thread.currentThread().setContextClassLoader(ApposeSupport.extensionClassLoader());
        Service service = null;
        try {
            service = ApposeGpu.forWorker(env).python();
            String prefix = "[Unmixing Python w" + index + "] ";
            service.debug(msg -> {
                String line = consoleLine(msg);
                if (line == null) {
                    return;
                }
                logger.info("{}{}", prefix, line);
                PythonConsoleWindow.appendMessage(prefix + line);
                RunLog.forwardPython(prefix + line);
            });
            service.init("import numpy\n" + loadScript("init_unmixing.py"));

            Task verifyTask = service.task(VERIFY_SCRIPT);
            verifyTask.listen(event -> {
                if (event.responseType == ResponseType.FAILURE || event.responseType == ResponseType.CRASH) {
                    logger.error("Python process w{} failed its start-up check: {}", index, verifyTask.error);
                }
            });
            verifyTask.waitFor();
            Object err = verifyTask.outputs.get("init_error");
            if (err != null && !String.valueOf(err).isEmpty()) {
                throw new IOException("Python could not import LUMIC: " + err);
            }
            Object version = verifyTask.outputs.get("lumic_version");
            lumicVersion = version == null ? "unknown" : String.valueOf(version);
            if (verifyTask.outputs.get("versions") instanceof Map<?, ?> m) {
                Map<String, String> v = new LinkedHashMap<>();
                m.forEach((k, val) -> v.put(String.valueOf(k), String.valueOf(val)));
                pythonVersions = Map.copyOf(v);
            }
            Object pid = verifyTask.outputs.get("pid");
            long pidValue = pid instanceof Number n ? n.longValue() : -1;
            return new WorkerSlot.Started(service, pidValue);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            ApposeSupport.stopWorker(service, 1000, logger);
            throw new IOException("Interrupted while starting a " + TITLE + " Python process", e);
        } catch (TaskException e) {
            ApposeSupport.stopWorker(service, 1000, logger);
            throw new IOException("A " + TITLE + " Python process failed to start: " + e.getMessage(), e);
        } catch (IOException | RuntimeException e) {
            ApposeSupport.stopWorker(service, 1000, logger);
            throw e;
        } finally {
            Thread.currentThread().setContextClassLoader(original);
        }
    }

    /**
     * Runs a bundled task script. A stale worker is replaced and the task retried once, only when
     * no Python ran; see {@link ApposeTaskRunner}.
     *
     * @param scriptName script name without {@code .py}
     * @param inputs values the script sees as Python variables
     * @return the completed task
     */
    public Task runTask(String scriptName, Map<String, Object> inputs) throws IOException {
        return runTask(scriptName, inputs, null);
    }

    /**
     * Runs a bundled task script, passing its events (progress updates) to {@code listener}.
     *
     * @param listener receives task events on Appose's reader thread; may be null
     */
    public Task runTask(String scriptName, Map<String, Object> inputs, Consumer<org.apposed.appose.TaskEvent> listener)
            throws IOException {
        String script = loadScript(scriptName + ".py");
        ApposeTaskRunner.Options options = new ApposeTaskRunner.Options().maxAttempts(2);
        if (listener != null) {
            options.listener(listener);
        }
        return ensurePool().run(scriptName, script, inputs, options);
    }

    /**
     * Starts Python processes until {@code n} are running; one that fails to start is logged and
     * the job runs on fewer.
     *
     * @param n wanted number of processes, at least 1
     * @return the number running
     */
    public int ensureWorkers(int n) throws IOException {
        return ensurePool().grow(Math.max(1, n));
    }

    /** Stops the extra Python processes after a job; the first one stays running. */
    public void shrinkToCore() {
        WorkerPool p = pool;
        if (p != null) {
            p.shrinkToCore();
        }
    }

    /**
     * Cancels running tasks by restarting their Python processes (LUMIC cannot be interrupted).
     *
     * @return the number of processes being restarted
     */
    public int restartBusy() {
        WorkerPool p = pool;
        return p == null ? 0 : p.restartBusy();
    }

    /**
     * Cancels the task {@code owner} is running by restarting only its Python process.
     *
     * @return the number of processes being restarted (0 or 1)
     */
    public int restartBusyFor(Thread owner) {
        WorkerPool p = pool;
        return p == null ? 0 : p.restartBusyFor(owner);
    }

    /** @return the pool's slots as a snapshot (index and PID), empty before setup */
    public List<WorkerSlot> workers() {
        WorkerPool p = pool;
        return p == null ? List.of() : p.slots();
    }

    /** Stops every Python process. */
    public synchronized void shutdown() {
        WorkerPool p = pool;
        pool = null;
        if (p != null) {
            p.shutdown();
        }
        initialized = false;
    }

    /** Deletes the environment at the configured location. Call {@link #shutdown()} first. */
    public synchronized void deleteEnvironment() throws IOException {
        if (pool != null) {
            throw new IOException("Cannot delete environment while the Python service is running.");
        }
        Path target = configuredEnvironmentPath();
        if (environment != null) {
            Path running = Path.of(environment.base());
            if (running.toAbsolutePath()
                    .normalize()
                    .equals(target.toAbsolutePath().normalize())) {
                try {
                    environment.delete();
                } catch (Exception e) {
                    logger.warn("environment.delete() failed; deleting the directory: {}", e.getMessage());
                }
            }
            environment = null;
        }
        if (Files.exists(target)) {
            ApposeSupport.deleteDirectoryRecursively(target);
        }
    }

    private void installDependencies(Consumer<String> statusCallback) throws IOException {
        Path envBase = Path.of(environment.base());
        Path pixi = ApposeSupport.findPixiBinary();
        if (pixi == null) {
            throw new IOException("Cannot find the pixi binary. Try Extensions > " + TITLE
                    + " > Set up Python environment... > Rebuild environment.");
        }
        report(statusCallback, "Installing Python dependencies (this may take several minutes on first run)...");
        long start = System.nanoTime();
        ApposeSupport.runPixiCommand(
                pixi,
                envBase,
                envBase.resolve("pixi.toml"),
                line -> logger.info("[pixi] {}", line),
                "install",
                "--frozen");
        logger.info("pixi install --frozen finished in {} ms", ApposeSupport.elapsedMs(start));
    }

    private WorkerPool ensurePool() throws IOException {
        WorkerPool p = pool;
        if (initialized && initError == null && p != null && !p.isClosed()) {
            return p;
        }
        throw new IOException(TITLE + " Python environment is not available"
                + (initError != null ? ": " + initError : ". Run Set up Python environment... first."));
    }

    private static final int MAX_LINE = 2000;

    /**
     * The text of one Appose debug line as the console shows it: Appose's {@code [SERVICE-n]} or
     * {@code [WORKER-n]} tag removed and long lines cut, or null for a protocol message (request
     * and response envelopes carry whole scripts and inputs).
     */
    static String consoleLine(String msg) {
        if (msg == null) {
            return null;
        }
        String body = ApposeSupport.stripDebugTag(msg);
        if (ApposeSupport.isProtocolEnvelope(body)) {
            return null;
        }
        if (body.startsWith("<worker process ")) {
            // Appose's own notices, e.g. "<worker process termination detected>"
            body = "<Python process " + body.substring("<worker process ".length());
        } else if (body.startsWith("<worker ")) {
            body = "<Python process " + body.substring("<worker ".length());
        }
        return body.length() > MAX_LINE ? body.substring(0, MAX_LINE) + "... [truncated]" : body;
    }

    private static String loadScript(String fileName) throws IOException {
        return ApposeSupport.loadResource(SCRIPTS_BASE + fileName);
    }

    private static void report(Consumer<String> callback, String message) {
        if (callback != null) {
            callback.accept(message);
        }
    }

    private static Path configuredEnvDir() {
        String base = UnmixingPreferences.getEnvBaseDir();
        if (base == null || base.isBlank()) {
            return null;
        }
        return ApposeEnvLocation.resolve(base, ENV_NAME);
    }

    /** After a verified build, offers once to remove the environment this one replaced. */
    private void offerPreviousEnvCleanup() {
        final Path current = getEnvironmentPath();
        final String previous = UnmixingPreferences.getEnvLastBuiltDir();
        UnmixingPreferences.setEnvLastBuiltDir(current.toString());
        if (previous == null || previous.isBlank() || previous.equals(current.toString())) {
            return;
        }
        try {
            javafx.application.Platform.runLater(() -> {
                try {
                    ApposeEnvLocation.promptCleanup(Path.of(previous), current);
                } catch (Exception e) {
                    logger.warn("Previous-environment cleanup prompt failed: {}", e.getMessage());
                }
            });
        } catch (IllegalStateException e) {
            logger.info("Previous environment at {} left in place (no UI available)", previous);
        }
    }
}
