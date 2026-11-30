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
import sys
import threading
import time

logging.basicConfig(
    level=logging.INFO,
    stream=sys.stderr,
    format="%(asctime)s - %(name)s - %(levelname)s - %(message)s",
)
logger = logging.getLogger("unmixing.appose")

try:
    import numpy
    from importlib.metadata import version as _dist_version

    import lumic

    lumic_version = _dist_version("lumic")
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
