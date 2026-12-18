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

    private static final String PIXI_GPU_TOML_RESOURCE = RESOURCE_BASE + "pixi-gpu.toml";
    private static final String PIXI_GPU_LOCK_RESOURCE = RESOURCE_BASE + "pixi-gpu.lock";
    private static final String GPU_ENV_NAME = "qupath-unmixing-gpu";

    /** What installing the GPU environment downloads and takes on disk (06i_gpu.md, linux-64 and win-64). */
    public static final String GPU_ENV_SIZE =
            "about 210 MB to download (300 MB on Windows) and 1.1 GB on disk, beside the CPU environment";

    /** Turns the GPU solver on in a worker started from the GPU environment (init_unmixing.py). */
    private static final String ENABLE_GPU_SCRIPT = "task.outputs['gpu'] = enable_gpu_solver()\n";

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
    /** The GPU environment the pool's processes run from, or null when they run from the CPU one. */
    private volatile Environment gpuEnvironment;
    /** The GPU solver's state ("on: ..." / "requested but off: ..."), or null when not requested. */
    private volatile String gpuStatus;
    /** True when the GPU solver is on but its environment was missing or stale at start-up. */
    private volatile boolean gpuWaitingForInstall;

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

    /** @return where the optional GPU environment is (or would be) built */
    public static Path gpuEnvironmentPath() {
        return ApposeEnvLocation.resolve(UnmixingPreferences.getEnvBaseDir(), GPU_ENV_NAME);
    }

    /** @return true when the optional GPU environment is built */
    public static boolean isGpuEnvironmentBuilt() {
        return ApposeEnvLocation.isBuilt(gpuEnvironmentPath());
    }

    /**
     * @return why this machine cannot run the GPU solver (macOS, no NVIDIA card), or null when it can
     */
    public static String gpuUnsupportedReason() {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        if (os.contains("mac")) {
            return "the GPU solver needs an NVIDIA card; macOS has none";
        }
        if (ApposeGpu.list().isEmpty()) {
            return "no NVIDIA card found (nvidia-smi lists none)";
        }
        return null;
    }

    /**
     * @return true when the built GPU environment was made from this extension's bundled manifest
     *     and lock; false when it is missing or from another version (then it must be reinstalled,
     *     which is never done without the user)
     */
    public static boolean isGpuEnvironmentCurrent() {
        Path dir = gpuEnvironmentPath();
        if (!ApposeEnvLocation.isBuilt(dir)) {
            return false;
        }
        try {
            return sameText(
                            Files.readString(dir.resolve("pixi.toml")),
                            ApposeSupport.loadResource(PIXI_GPU_TOML_RESOURCE))
                    && sameText(
                            Files.readString(dir.resolve("pixi.lock")),
                            ApposeSupport.loadResource(PIXI_GPU_LOCK_RESOURCE));
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean sameText(String a, String b) {
        return a.replace("\r\n", "\n").strip().equals(b.replace("\r\n", "\n").strip());
    }

    /**
     * @return the GPU solver's state in the running processes ("on: card ..." or "requested but
     *     off: why"), or null when it was not requested
     */
    public String getGpuStatus() {
        return gpuStatus;
    }

    /** @return true when the GPU preference no longer matches what the running processes were started with */
    public boolean solverModeChanged() {
        if (!initialized) {
            return false;
        }
        boolean wanted = UnmixingPreferences.getGpuSolver();
        return wanted != (gpuStatus != null) || (wanted && gpuWaitingForInstall && isGpuEnvironmentCurrent());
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
        if (initialized && solverModeChanged()) {
            logger.info(
                    "GPU solver preference is now {}; restarting the Python processes",
                    UnmixingPreferences.getGpuSolver() ? "on" : "off");
            report(statusCallback, "Restarting Python for the GPU solver setting...");
            shutdown();
        }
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
                    envBuilder.env(ApposeEnvLocation.pixiCacheEnv(configuredDir));
                }
                environment = envBuilder.build();
                logger.info("Appose environment at {}", environment.base());

                installDependencies(environment, statusCallback);
                prepareGpu(statusCallback);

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
        Environment gpuEnv = gpuEnvironment;
        Environment env = gpuEnv != null ? gpuEnv : environment;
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
                logger.info("{}{}", prefix, asciiLogLine(line));
                PythonConsoleWindow.appendMessage(prefix + line);
                RunLog.forwardPython(prefix + asciiLogLine(line));
            });
            service.init(
                    ApposeHostWatcher.withHostWatcher("import numpy\n" + loadScript("init_unmixing.py"), "Unmixing"));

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
            if (gpuEnv != null) {
                enableGpu(service, index);
            }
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
        gpuEnvironment = null;
        gpuStatus = null;
        gpuWaitingForInstall = false;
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

    private void installDependencies(Environment env, Consumer<String> statusCallback) throws IOException {
        Path envBase = Path.of(env.base());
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
                line -> logger.info("[pixi] {}", asciiLogLine(line)),
                "install",
                "--frozen");
        logger.info("pixi install --frozen finished in {} ms", ApposeSupport.elapsedMs(start));
    }

    /**
     * Chooses the environment the processes start from: the GPU one when the preference is on and
     * it is installed, current and usable here; otherwise the CPU one, with the reason in {@link
     * #getGpuStatus()}.
     */
    private void prepareGpu(Consumer<String> statusCallback) {
        gpuEnvironment = null;
        gpuStatus = null;
        gpuWaitingForInstall = false;
        if (!UnmixingPreferences.getGpuSolver()) {
            return;
        }
        String why = gpuUnsupportedReason();
        if (why == null && !isGpuEnvironmentBuilt()) {
            why = "the GPU environment is not installed (Set up Python environment... > Install GPU solver)";
            gpuWaitingForInstall = true;
        } else if (why == null && !isGpuEnvironmentCurrent()) {
            why = "the GPU environment was installed by another version of this extension; "
                    + "install it again (Set up Python environment... > Install GPU solver)";
            gpuWaitingForInstall = true;
        }
        if (why == null) {
            try {
                report(statusCallback, "Starting the GPU environment...");
                gpuEnvironment = buildGpuEnvironment(statusCallback);
                gpuStatus = "requested, not checked yet";
            } catch (Exception e) {
                why = "the GPU environment did not start: " + e.getMessage();
                logger.warn("GPU environment failed to start", e);
            }
        }
        if (why != null) {
            gpuStatus = "requested but off: " + why;
            logger.warn("GPU solver {}; LUMIC solves on the CPU", gpuStatus);
        }
    }

    /** Builds (or reuses) the GPU environment from the bundled manifest and lock. */
    private Environment buildGpuEnvironment(Consumer<String> statusCallback) throws IOException {
        String toml = ApposeSupport.loadResource(PIXI_GPU_TOML_RESOURCE);
        String lock = ApposeSupport.loadResource(PIXI_GPU_LOCK_RESOURCE);
        Path dir = gpuEnvironmentPath();
        ApposeSupport.syncManifest(dir, toml, lock, logger);
        var builder = Appose.pixi()
                .content(toml)
                .scheme("pixi.toml")
                .name(GPU_ENV_NAME)
                .logDebug();
        Path configured = configuredEnvDir(GPU_ENV_NAME);
        if (configured != null) {
            Files.createDirectories(configured);
            builder.base(configured.toFile());
            builder.env(ApposeEnvLocation.pixiCacheEnv(configured));
        }
        Environment env;
        try {
            env = builder.build();
        } catch (Exception e) {
            throw new IOException("Building the GPU environment failed: " + e.getMessage(), e);
        }
        installDependencies(env, statusCallback);
        return env;
    }

    /** Asks a process started from the GPU environment to turn the GPU solver on, and records the outcome. */
    private void enableGpu(Service service, int index) {
        String status;
        try {
            Task task = service.task(ENABLE_GPU_SCRIPT);
            task.waitFor();
            Object out = task.outputs.get("gpu");
            Map<?, ?> m = out instanceof Map<?, ?> map ? map : Map.of();
            if (Boolean.TRUE.equals(m.get("enabled"))) {
                status = "on: " + m.get("device");
            } else {
                status = "requested but off: " + m.get("reason");
            }
        } catch (Exception e) {
            status = "requested but off: the GPU check failed: " + e.getMessage();
        }
        logger.info("Python process w{} GPU solver {}", index, status);
        if (index == 0 || gpuStatus == null || !gpuStatus.startsWith("on")) {
            gpuStatus = status;
        }
    }

    /**
     * Installs the optional GPU environment (an explicit user action), then starts one Python
     * process from it to check the GPU solver on this machine's card. The running processes keep
     * their environment until the next run.
     *
     * @param statusCallback receives progress text; may be null
     * @return the check's outcome ("on: card ..." or "requested but off: why")
     */
    public synchronized String installGpuEnvironment(Consumer<String> statusCallback) throws IOException {
        String why = gpuUnsupportedReason();
        if (why != null) {
            throw new IOException("Cannot install the GPU solver: " + why);
        }
        ClassLoader original = Thread.currentThread().getContextClassLoader();
        Thread.currentThread().setContextClassLoader(ApposeSupport.extensionClassLoader());
        Service service = null;
        try {
            report(statusCallback, "Downloading the GPU environment (" + GPU_ENV_SIZE + ")...");
            Environment env = buildGpuEnvironment(statusCallback);
            report(statusCallback, "Checking the GPU solver on this card...");
            service = ApposeGpu.forWorker(env).python();
            service.debug(msg -> {
                String line = consoleLine(msg);
                if (line != null) {
                    logger.info("[Unmixing GPU check] {}", asciiLogLine(line));
                }
            });
            service.init(
                    ApposeHostWatcher.withHostWatcher("import numpy\n" + loadScript("init_unmixing.py"), "Unmixing"));
            Task task = service.task(ENABLE_GPU_SCRIPT);
            task.waitFor();
            Object out = task.outputs.get("gpu");
            Map<?, ?> m = out instanceof Map<?, ?> map ? map : Map.of();
            String result = Boolean.TRUE.equals(m.get("enabled"))
                    ? "on: " + m.get("device")
                    : "requested but off: " + m.get("reason");
            logger.info("GPU environment installed at {}; check: {}", env.base(), result);
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while installing the GPU environment", e);
        } catch (TaskException e) {
            throw new IOException("The GPU check failed: " + e.getMessage(), e);
        } finally {
            ApposeSupport.stopWorker(service, 1000, logger);
            Thread.currentThread().setContextClassLoader(original);
        }
    }

    /**
     * Deletes the GPU environment. The processes are stopped first when they run from it.
     */
    public synchronized void deleteGpuEnvironment() throws IOException {
        if (gpuEnvironment != null) {
            shutdown();
        }
        Path target = gpuEnvironmentPath();
        if (Files.exists(target)) {
            ApposeSupport.deleteDirectoryRecursively(target);
        }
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

    /** Symbols pixi and Python print, and their ASCII forms for the log. */
    private static final Map<Integer, String> ASCII_FORMS = Map.of(
            0x2714, "[OK]",
            0x2713, "[OK]",
            0x2718, "[FAIL]",
            0x2717, "[FAIL]",
            0x26A0, "[WARN]",
            0x2192, "->",
            0x2190, "<-",
            0x2026, "...",
            0x00B5, "u",
            0x03BC, "u");

    /**
     * A line for QuPath's log, ASCII only: the log can be written in cp1252 on Windows, where other
     * characters fail. Known symbols get ASCII forms, anything else becomes {@code ?}. The Python
     * console keeps the original text.
     */
    static String asciiLogLine(String line) {
        if (line == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(line.length());
        line.codePoints().forEach(cp -> {
            if (cp < 0x80) {
                sb.appendCodePoint(cp);
            } else {
                String form = ASCII_FORMS.get(cp);
                if (form != null) {
                    sb.append(form);
                } else if (cp != 0xFE0F) {
                    sb.append('?');
                }
            }
        });
        return sb.toString();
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
        return configuredEnvDir(ENV_NAME);
    }

    private static Path configuredEnvDir(String envName) {
        String base = UnmixingPreferences.getEnvBaseDir();
        if (base == null || base.isBlank()) {
            return null;
        }
        return ApposeEnvLocation.resolve(base, envName);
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
