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
