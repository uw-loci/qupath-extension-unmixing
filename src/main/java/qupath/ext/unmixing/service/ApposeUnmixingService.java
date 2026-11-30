/*
 * Copyright 2026 Mike Nelson and contributors.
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
import qupath.lib.common.GeneralTools;

/**
 * Owns the Appose environment and Python worker that run LUMIC.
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

    private Environment environment;
    private volatile Service pythonService;
    private volatile boolean initialized;
    private volatile String lumicVersion;
    private volatile String initError;
    private Thread shutdownHook;

    private final ApposeTaskRunner.WorkerSource workerSource = new ApposeTaskRunner.WorkerSource() {
        @Override
        public Service worker() throws IOException {
            ensureInitialized();
            Service service = pythonService;
            if (service == null) {
                throw new IOException(
                        TITLE + " task cannot start: the Python worker is being replaced. Retry the operation.");
            }
            return service;
        }

        @Override
        public void replaceWorker(Service stale) throws IOException {
            restartWorker(stale);
        }
    };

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

    /** @return the LUMIC version the worker reported, or null before setup */
    public String getLumicVersion() {
        return lumicVersion;
    }

    /** @return true when the service is set up and its Python worker is alive */
    public boolean isAvailable() {
        Service svc = pythonService;
        return initialized && initError == null && svc != null && svc.isAlive();
    }

    /**
     * Builds the environment if needed and starts the Python worker. Idempotent; a dead worker
     * is replaced without rebuilding the environment.
     *
     * @param statusCallback receives progress text; may be null
     */
    public synchronized void initialize(Consumer<String> statusCallback) throws IOException {
        if (initialized) {
            if (isAvailable()) {
                report(statusCallback, "Already initialized");
                return;
            }
            logger.warn("{} Python worker is not alive; recreating it", TITLE);
            report(statusCallback, "Python worker died; restarting it...");
            restartWorker();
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

                report(statusCallback, "Starting Python service...");
                spawnWorker();
                report(statusCallback, "Verifying LUMIC...");
                String version = verifyWorker();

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
                registerShutdownHook();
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
     * Creates the worker Service and queues its init script. Appose starts the subprocess on the
     * first task. {@code import numpy} must stay the first line of the init script: on Windows
     * anything else first has deadlocked the worker's stdin pump.
     */
    private void spawnWorker() throws IOException {
        pythonService = ApposeGpu.forWorker(environment).python();
        pythonService.debug(msg -> logger.info("[Unmixing Python] {}", msg));
        pythonService.init("import numpy\n" + loadScript("init_unmixing.py"));
    }

    private String verifyWorker() throws IOException, InterruptedException, TaskException {
        Task verifyTask = pythonService.task("task.outputs['lumic_version'] = lumic_version\n"
                + "task.outputs['init_error'] = str(init_error) if init_error else ''\n");
        verifyTask.listen(event -> {
            if (event.responseType == ResponseType.FAILURE || event.responseType == ResponseType.CRASH) {
                logger.error("Verification task failed: {}", verifyTask.error);
            }
        });
        verifyTask.waitFor();
        Object err = verifyTask.outputs.get("init_error");
        if (err != null && !String.valueOf(err).isEmpty()) {
            throw new IOException("Python could not import LUMIC: " + err);
        }
        Object version = verifyTask.outputs.get("lumic_version");
        lumicVersion = version == null ? "unknown" : String.valueOf(version);
        return lumicVersion;
    }

    /** Replaces only the Python worker subprocess, keeping the environment. */
    public synchronized void restartWorker() throws IOException {
        restartWorker(null);
    }

    /**
     * {@link #restartWorker()}, skipped when another thread already replaced {@code staleWorker}.
     *
     * @param staleWorker the Service the failed task ran on, or null to restart unconditionally
     */
    public synchronized void restartWorker(Service staleWorker) throws IOException {
        if (environment == null) {
            throw new IOException("Cannot restart worker: Appose environment not built");
        }
        if (staleWorker != null && pythonService != staleWorker) {
            return;
        }
        ClassLoader original = Thread.currentThread().getContextClassLoader();
        Thread.currentThread().setContextClassLoader(ApposeSupport.extensionClassLoader());
        try {
            Service stale = pythonService;
            pythonService = null;
            ApposeSupport.stopWorker(stale, 3000, logger);
            spawnWorker();
            verifyWorker();
            initialized = true;
            initError = null;
            registerShutdownHook();
        } catch (IOException e) {
            throw e;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while restarting the " + TITLE + " Python worker", ie);
        } catch (Exception e) {
            throw new IOException("Failed to restart the " + TITLE + " Python worker: " + e.getMessage(), e);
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
        String script = loadScript(scriptName + ".py");
        return ApposeTaskRunner.run(
                TITLE, workerSource, scriptName, script, inputs, new ApposeTaskRunner.Options().maxAttempts(2));
    }

    /** Stops the Python worker. */
    public synchronized void shutdown() {
        Service service = pythonService;
        if (service != null) {
            ApposeSupport.stopWorker(service, 5000, logger);
            pythonService = null;
        }
        initialized = false;
        ApposeSupport.removeShutdownHook(shutdownHook);
        shutdownHook = null;
    }

    /** Deletes the environment at the configured location. Call {@link #shutdown()} first. */
    public synchronized void deleteEnvironment() throws IOException {
        if (pythonService != null) {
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

    private void registerShutdownHook() {
        if (shutdownHook == null) {
            shutdownHook = ApposeSupport.registerShutdownHook("Unmixing-ShutdownHook", () -> pythonService, logger);
        }
    }

    private void ensureInitialized() throws IOException {
        if (isAvailable()) {
            return;
        }
        if (initialized && initError == null && environment != null) {
            restartWorker();
            if (isAvailable()) {
                return;
            }
        }
        throw new IOException(TITLE + " Python environment is not available"
                + (initError != null ? ": " + initError : ". Run Set up Python environment... first."));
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
