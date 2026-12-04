"""
Appose worker initialization for the Spectral Unmixing extension.

Runs once, via pythonService.init(), when the Python subprocess starts. The
globals it sets stay available to every later task.

The unmixing is done by LUMIC (Linear Unmixing for Microscopy), by Rafael
Camacho, Ketan Gupta, Raffaele Vitale and contributors, Centre for Cellular
Imaging, University of Gothenburg. MIT license.
https://github.com/CCI-GU-Sweden/lumic  https://doi.org/10.5281/zenodo.24505172

All output goes to sys.stderr: Appose uses stdout for its JSON protocol.
"""

import logging
import os
import re
import sys
import threading
import time
import warnings

import numpy as np

logging.basicConfig(
    level=logging.INFO,
    stream=sys.stderr,
    format="%(asctime)s - %(name)s - %(levelname)s - %(message)s",
)
logger = logging.getLogger("unmixing.appose")

# scikit-learn warns about joblib's delayed() from inside LUMIC's SVD; it is noise here.
warnings.filterwarnings("ignore", message=".*sklearn.utils.parallel.delayed.*")

# --- Limits and the LUMIC lock ------------------------------------------------

# Every task holds this around every LUMIC call. One task per process is the
# norm; the lock covers stray overlap, such as the start-up check.
unmix_lock = threading.Lock()

# Candidate search: projections above 8 dimensions make the convex hull explode.
MAX_NPC = 8
# Candidate search: pixels sampled per run (1M pixels peaked near 1 GB).
MAX_CANDIDATE_PIXELS = 200000


def solver_for(k):
    """LUMIC solver for k components: "auto" up to 6, else "nnls".

    Both give identical results. Above 6 components "auto" falls back to the
    same per-pixel solver after a tqdm.write() to stdout, which would corrupt
    the protocol.
    """
    return "auto" if k <= 6 else "nnls"


# --- Abundance solver for image tiles ------------------------------------------

BVLS_FALLBACK_PATTERN = re.compile(r"BVLS fallback was used for (\d+)")

SOLVER_LUMIC_AUTO = "LUMIC positive_least_squares (solver auto)"
SOLVER_LUMIC_NNLS = "LUMIC positive_least_squares (solver nnls)"
SOLVER_DIRECT_NNLS = (
    "LUMIC nnls path without scikit-learn: SciPy nnls per pixel in LUMIC's batches of 1000,"
    " LUMIC's BVLS retry (same result as LUMIC's solver nnls)"
)


def solve_abundances(pixels, components):
    """Nonnegative abundances of pixels for references already normalized.

    LUMIC on the CPU (solve_abundances_cpu), or the GPU solver when this
    process turned it on (enable_gpu_solver) and it agrees with LUMIC on a
    sample of the pixels; see solve_abundances_checked.

    pixels: (N, C) float64; components: (K, C) float64.
    Returns (abundance (N, K), bvls_fallback count, solver description).
    """
    abundance, fallback, solver, _ = solve_abundances_checked(pixels, components)
    return abundance, fallback, solver


def solve_abundances_cpu(pixels, components):
    """Nonnegative abundances by LUMIC on the CPU, for references already normalized.

    Up to 6 components this is LUMIC positive_least_squares(solver="auto").
    Above 6 it makes the calls LUMIC's solver="nnls" makes (scipy.optimize.nnls
    per pixel, batches of 1000, LUMIC's own BVLS retry for a batch that nnls
    rejects) without scikit-learn's LinearRegression and joblib around each
    call, which cost three quarters of the time. The result is bit-identical
    (test_solver.py compares it with LUMIC). If LUMIC no longer has its BVLS
    helper, LUMIC's own solver="nnls" runs instead.

    pixels: (N, C) float64; components: (K, C) float64.
    Returns (abundance (N, K), bvls_fallback count, solver description); rows
    still unresolved after the retry are NaN.
    """
    k = components.shape[0]
    if k > 6:
        try:
            from lumic.unmixing import _solve_batch_with_bvls
        except ImportError:
            _solve_batch_with_bvls = None
        if _solve_batch_with_bvls is not None:
            abundance, fallback = nnls_direct(
                pixels, components, _solve_batch_with_bvls
            )
            return abundance, fallback, SOLVER_DIRECT_NNLS
    from lumic import positive_least_squares

    with warnings.catch_warnings(record=True) as caught:
        warnings.simplefilter("always", RuntimeWarning)
        abundance = positive_least_squares(
            pixels, components, do_norm=False, solver=solver_for(k)
        )
    fallback = 0
    for warning in caught:
        found = BVLS_FALLBACK_PATTERN.search(str(warning.message))
        if found:
            fallback += int(found.group(1))
    return abundance, fallback, SOLVER_LUMIC_AUTO if k <= 6 else SOLVER_LUMIC_NNLS


def nnls_direct(mixed, components, bvls_retry, batch_size=1000):
    """LUMIC positive_least_squares(solver="nnls", do_norm=False) without scikit-learn.

    Returns (abundance (N, K), observations refit by bvls_retry).
    """
    from scipy import optimize

    x = components.T
    n = mixed.shape[0]
    abundance = np.ndarray((n, components.shape[0]), dtype=float)
    fallback = 0
    for start in range(0, n, batch_size):
        stop = min(start + batch_size, n)
        y = mixed[start:stop, :].T
        try:
            abundance[start:stop, :] = np.vstack(
                [optimize.nnls(x, y[:, j])[0] for j in range(y.shape[1])]
            )
        except RuntimeError:
            abundance[start:stop, :], _ = bvls_retry(
                components, mixed[start:stop, :], start
            )
            fallback += stop - start
    return abundance, fallback


# --- Optional GPU solver (NVIDIA, CuPy) -----------------------------------------
#
# Not LUMIC's code: an exact NNLS solver for a few components that runs on an
# NVIDIA GPU. It is LUMIC's own fast path for up to six components
# (lumic/_nnls.py: solve every set of nonzero components, keep the feasible one
# with the smallest residual) ported to one CUDA thread per pixel, in float64,
# with the same subset order, scaling, residual comparison and preference for
# simpler exact fits. It only exists in the optional GPU environment, which adds
# CuPy; every call is checked against LUMIC on a sample of its pixels and
# replaced by LUMIC's own result beyond GPU_TOLERANCE.

# 2^K - 1 subsets per pixel: above this many components the GPU is no faster
# than LUMIC's per-pixel solver on the CPU (06i_gpu.md).
GPU_MAX_COMPONENTS = 10
# Pixels of every call solved by LUMIC too, to check the GPU's answer.
GPU_CHECK_PIXELS = 256
# Largest accepted |GPU - LUMIC| over the checked pixels, as a fraction of the
# largest abundance LUMIC gives them. Measured (06i_gpu.md): at most 3e-15 on
# real tiles and 2e-14 on synthetic ones up to 13 components; float32 sums in
# the kernel gave 1e-7 to 1e-2.
GPU_TOLERANCE = 1e-8
# Pixels per kernel launch, which bounds GPU memory (C + K doubles per pixel).
GPU_CHUNK = 65536
# Largest page-locked host buffer for one chunk of float64 pixels.
GPU_BUFFER_BYTES = 32 * 1024 * 1024

SOLVER_GPU = (
    "own GPU solver (exact NNLS by enumerating active sets, the method of LUMIC's"
    " solver auto, CuPy float64)"
)

# Appose strips underscore-prefixed globals, so the shared state has none.
gpu_state = {"enabled": False, "reason": "not requested", "device": None}
gpu_prepared = {}
gpu_buffers = {}
# Reasons the GPU declined that were logged already (once per process each).
gpu_notes_logged = set()

GPU_KERNEL = r"""
#define NC %(channels)d
#define NK %(components)d
typedef %(input)s input_t;
// One thread per pixel. The subset loop is the same for every thread, so the
// branches on its bit mask do not diverge and every array index is a constant.
extern "C" __global__ void enum_nnls(
        const input_t* __restrict__ x, const int n, const int nsub,
        const int* __restrict__ masks, const int* __restrict__ starts,
        const double* __restrict__ pinv, const double* __restrict__ basis,
        const double* __restrict__ scales, double* __restrict__ out) {
    const int p = blockIdx.x * blockDim.x + threadIdx.x;
    if (p >= n) return;
    double t[NC];
    double scale = 0.0;
#pragma unroll
    for (int c = 0; c < NC; c++) {
        t[c] = (double) x[(size_t) p * NC + c];
        scale = fmax(scale, fabs(t[c]));
    }
    if (scale == 0.0) scale = 1.0;
    double best_err = 0.0;
#pragma unroll
    for (int c = 0; c < NC; c++) {
        t[c] = t[c] / scale;
        best_err += t[c] * t[c];
    }
    const double eps100 = 100.0 * 2.220446049250313e-16;
    const double floor_err = eps100 * eps100 * best_err;
    double best[NK];
    double coef[NK];
#pragma unroll
    for (int k = 0; k < NK; k++) best[k] = 0.0;
    for (int s = 0; s < nsub; s++) {
        const int mask = masks[s];
        int row = starts[s];
        bool feasible = true;
#pragma unroll
        for (int k = 0; k < NK; k++) {
            coef[k] = 0.0;
            if (mask & (1 << k)) {
                const double* pr = pinv + (size_t) row * NC;
                double a = 0.0;
#pragma unroll
                for (int c = 0; c < NC; c++) a += pr[c] * t[c];
                coef[k] = a;
                feasible = feasible && (a >= 0.0);
                row++;
            }
        }
        if (!feasible) continue;
        double err = 0.0;
#pragma unroll
        for (int c = 0; c < NC; c++) {
            double r = t[c];
#pragma unroll
            for (int k = 0; k < NK; k++) {
                if (mask & (1 << k)) r -= basis[c * NK + k] * coef[k];
            }
            err += r * r;
        }
        if (err < best_err && best_err > floor_err) {
#pragma unroll
            for (int k = 0; k < NK; k++) best[k] = coef[k];
            best_err = err;
        }
    }
#pragma unroll
    for (int k = 0; k < NK; k++) out[(size_t) p * NK + k] = best[k] * scale / scales[k];
}
"""


def enable_gpu_solver():
    """Turns the GPU solver on in this process, after a small solve checked against LUMIC.

    Returns a copy of gpu_state: "enabled", and "device" (name, compute
    capability, CuPy and CUDA versions) or "reason" it stays off.
    """
    try:
        import cupy

        props = cupy.cuda.runtime.getDeviceProperties(0)
        name = props["name"]
        name = name.decode("ascii", "replace") if isinstance(name, bytes) else str(name)
        gpu_state["device"] = (
            "%s (compute %d.%d), CuPy %s, CUDA runtime %d, driver %d"
            % (
                name,
                props["major"],
                props["minor"],
                cupy.__version__,
                cupy.cuda.runtime.runtimeGetVersion(),
                cupy.cuda.runtime.driverGetVersion(),
            )
        )
        gpu_state["enabled"] = True
        rng = np.random.default_rng(0)
        refs = rng.uniform(0.0, 1.0, size=(4, 8))
        refs /= refs.sum(axis=1, keepdims=True)
        pixels = rng.uniform(0.0, 100.0, size=(GPU_CHECK_PIXELS, 4)) @ refs
        _, _, solver, check = solve_abundances_checked(pixels, refs)
        if solver != SOLVER_GPU:
            gpu_state["enabled"] = False
            gpu_state["reason"] = "start-up check failed: %s" % (check or {}).get(
                "note"
            )
        else:
            gpu_state["reason"] = None
    except Exception as e:
        gpu_state["enabled"] = False
        gpu_state["reason"] = "%s: %s" % (type(e).__name__, e)
    if gpu_state["enabled"]:
        logger.info("GPU solver on: %s", gpu_state["device"])
    else:
        logger.warning("GPU solver off: %s", gpu_state["reason"])
    return dict(gpu_state)


def gpu_prepare(components):
    """Subset decompositions for fixed references, as lumic._nnls.prepare_small_batch makes them.

    Returns a dict of device arrays, or a str saying why the GPU declines.
    """
    key = (components.shape, components.tobytes())
    if key in gpu_prepared:
        return gpu_prepared[key]
    import cupy
    from itertools import combinations

    k, c = components.shape
    scales = np.max(np.abs(components), axis=1)
    if not np.isfinite(components).all() or (scales <= 0).any():
        return "a reference is zero or not finite"
    basis = (components / scales[:, None]).T  # (C, K)
    sv = np.linalg.svd(basis, compute_uv=False)
    if len(sv) < k or sv[-1] <= sv[0] * 1e-8:
        return "the references are linearly dependent in these channels"
    masks, starts, rows = [], [], []
    count = 0
    for size in range(1, k + 1):
        for subset in combinations(range(k), size):
            masks.append(sum(1 << j for j in subset))
            starts.append(count)
            count += size
            rows.append(
                np.linalg.pinv(basis[:, np.asarray(subset)])
            )  # (size, C), as LUMIC
    kernels = {
        dtype: cupy.RawKernel(
            GPU_KERNEL % {"channels": c, "components": k, "input": name}, "enum_nnls"
        )
        for dtype, name in ((np.float32, "float"), (np.float64, "double"))
    }
    prepared = {
        "kernels": kernels,
        "nsub": len(masks),
        "masks": cupy.asarray(np.asarray(masks, dtype=np.int32)),
        "starts": cupy.asarray(np.asarray(starts, dtype=np.int32)),
        "pinv": cupy.asarray(np.ascontiguousarray(np.vstack(rows), dtype=np.float64)),
        "basis": cupy.asarray(np.ascontiguousarray(basis, dtype=np.float64)),
        "scales": cupy.asarray(scales.astype(np.float64)),
    }
    gpu_prepared.clear()  # one reference set at a time
    gpu_prepared[key] = prepared
    return prepared


def gpu_buffer(name, shape, dtype):
    """A reused page-locked host array (copies from pageable memory are slow, under WSL 0.3-0.6 GB/s)."""
    import cupy

    dtype = np.dtype(dtype)
    size = int(np.prod(shape))
    held = gpu_buffers.get(name)
    if held is None or held.size < size or held.dtype != dtype:
        memory = cupy.cuda.alloc_pinned_memory(size * dtype.itemsize)
        held = np.frombuffer(memory, dtype=dtype, count=size)
        gpu_buffers[name] = held
    return held[:size].reshape(shape)


def gpu_solve(pixels, components):
    """Abundances from the GPU kernel, or a str saying why it declined.

    Pixel values that are float32 numbers (image tiles) go to the GPU as
    float32, half the bytes; they become the same float64 values there.
    """
    import cupy

    prepared = gpu_prepare(components)
    if isinstance(prepared, str):
        return prepared
    n, c = pixels.shape
    k = components.shape[0]
    out = np.empty((n, k), dtype=np.float64)
    chunk = max(1024, min(GPU_CHUNK, GPU_BUFFER_BYTES // (8 * c)))
    threads = 128
    for start in range(0, n, chunk):
        stop = min(start + chunk, n)
        m = stop - start
        part = pixels[start:stop]
        host = gpu_buffer("in32", (m, c), np.float32)
        np.copyto(host, part, casting="unsafe")
        if not np.array_equal(host, part):
            host = gpu_buffer("in64", (m, c), np.float64)
            np.copyto(host, part)
        x = cupy.asarray(host)
        y = cupy.empty((m, k), dtype=cupy.float64)
        prepared["kernels"][host.dtype.type](
            ((m + threads - 1) // threads,),
            (threads,),
            (
                x,
                np.int32(m),
                np.int32(prepared["nsub"]),
                prepared["masks"],
                prepared["starts"],
                prepared["pinv"],
                prepared["basis"],
                prepared["scales"],
                y,
            ),
        )
        result = gpu_buffer("out", (m, k), np.float64)
        y.get(out=result)
        out[start:stop] = result
        del x, y
    if not np.isfinite(out).all():
        return "the GPU gave a value that is not finite"
    return out


def check_rows(n, count=GPU_CHECK_PIXELS):
    """Indices of up to count rows spread evenly over n."""
    if n <= count:
        return np.arange(n)
    return np.unique(np.linspace(0, n - 1, count).round().astype(np.int64))


def relative_difference(gpu, lumic):
    """max |gpu - lumic| over the rows LUMIC resolved, over LUMIC's largest |abundance| there."""
    ok = np.isfinite(lumic).all(axis=1)
    if not ok.any():
        return 0.0
    diff = float(np.max(np.abs(gpu[ok] - lumic[ok])))
    if diff == 0.0:
        return 0.0
    top = float(np.max(np.abs(lumic[ok])))
    return diff / top if top > 0 else float("inf")


def solve_abundances_checked(pixels, components):
    """solve_abundances with the GPU check's outcome.

    With the GPU solver on, the GPU solves every pixel and LUMIC (the CPU path)
    solves GPU_CHECK_PIXELS of them; within GPU_TOLERANCE the GPU's result is
    kept, else LUMIC solves every pixel and the GPU result is dropped.

    Returns (abundance, bvls_fallback, solver, gpu) with gpu None when the GPU
    solver is off, else a dict: "checked" pixels, "max_rel_diff", "fell_back"
    (LUMIC's result was used), "note" (why, or None).
    """
    if not gpu_state["enabled"]:
        abundance, fallback, solver = solve_abundances_cpu(pixels, components)
        return abundance, fallback, solver, None
    k = components.shape[0]
    note = None
    if k > GPU_MAX_COMPONENTS:
        note = "%d components, above the GPU solver's limit of %d" % (
            k,
            GPU_MAX_COMPONENTS,
        )
    else:
        try:
            gpu = gpu_solve(pixels, components)
        except Exception as e:
            gpu = "GPU error: %s: %s" % (type(e).__name__, e)
        if isinstance(gpu, str):
            note = gpu
        else:
            rows = check_rows(pixels.shape[0])
            lumic, _, _ = solve_abundances_cpu(pixels[rows], components)
            diff = relative_difference(gpu[rows], lumic)
            if diff <= GPU_TOLERANCE:
                info = {
                    "checked": int(len(rows)),
                    "max_rel_diff": diff,
                    "fell_back": False,
                    "note": None,
                }
                return gpu, 0, SOLVER_GPU, info
            note = (
                "GPU differs from LUMIC by %.3g of the largest abundance (limit %g)"
                % (
                    diff,
                    GPU_TOLERANCE,
                )
            )
            logger.warning("%s on %d pixels; LUMIC solves this tile", note, len(rows))
            abundance, fallback, solver = solve_abundances_cpu(pixels, components)
            info = {
                "checked": int(len(rows)),
                "max_rel_diff": diff,
                "fell_back": True,
                "note": note,
            }
            return abundance, fallback, solver, info
    if note not in gpu_notes_logged:
        gpu_notes_logged.add(note)
        logger.warning("GPU solver not used: %s; LUMIC solves on the CPU", note)
    abundance, fallback, solver = solve_abundances_cpu(pixels, components)
    return (
        abundance,
        fallback,
        solver,
        {
            "checked": 0,
            "max_rel_diff": None,
            "fell_back": True,
            "note": note,
        },
    )


# --- stdout guard ---------------------------------------------------------------


def stderr_print(*args, **kwargs):
    """print() that always writes to stderr, whatever file= it is given."""
    kwargs.pop("file", None)
    print(*args, file=sys.stderr, **kwargs)


# LUMIC modules that call print(). Shadowing print in each module keeps their
# output on stderr. contextlib.redirect_stdout is never used: it swaps
# sys.stdout for the whole process, including Appose's own protocol writes.
STDOUT_GUARDED_MODULES = ("lumic.uniqueness", "lumic.utils", "lumic.io", "lumic.data")


def install_stdout_guard():
    import importlib

    for name in STDOUT_GUARDED_MODULES:
        try:
            module = importlib.import_module(name)
        except Exception as e:
            logger.warning("stdout guard: could not import %s: %s", name, e)
            continue
        module.print = stderr_print


try:
    import numpy
    from importlib.metadata import version as _dist_version

    import lumic  # noqa: F401  (import check; failures land in init_error)

    lumic_version = _dist_version("lumic")
    install_stdout_guard()
    logger.info("LUMIC %s loaded (numpy %s)", lumic_version, numpy.__version__)
    init_error = None
except Exception as e:
    logger.error("Failed to import LUMIC: %s", e, exc_info=True)
    lumic_version = "unknown"
    init_error = str(e)


# --- Parent process watcher (exits if QuPath dies) -------------------------


def parent_alive(pid):
    """True while the process with this PID exists.

    On Windows this uses OpenProcess: os.kill(pid, 0) sends CTRL_C_EVENT there
    and can kill the process.
    """
    if sys.platform == "win32":
        import ctypes

        kernel32 = ctypes.windll.kernel32
        handle = kernel32.OpenProcess(0x1000, False, pid)
        if handle:
            kernel32.CloseHandle(handle)
            return True
        return False
    try:
        os.kill(pid, 0)
        return True
    except PermissionError:
        return True
    except OSError:
        return False


def watch_parent():
    """Exit when the parent (QuPath) process goes away."""
    ppid = os.getppid()
    if ppid <= 1:
        return
    while True:
        time.sleep(3)
        try:
            if os.getppid() != ppid or not parent_alive(ppid):
                logger.warning("Parent process %d is gone, exiting", ppid)
                os._exit(1)
        except Exception as e:
            logger.debug("Parent watcher check error: %s", e)


# Appose strips underscore-prefixed globals from init exports, so the names the
# watcher thread uses carry no underscore.
parent_watcher = threading.Thread(target=watch_parent, daemon=True)
parent_watcher.start()
