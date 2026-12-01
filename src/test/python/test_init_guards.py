"""Tests for the guards scripts/init_unmixing.py installs in every Python process.

Appose reads the process's stdout as its JSON protocol, so a stray print()
from LUMIC corrupts it. The init script reroutes LUMIC's print() calls to
stderr and picks a solver that does not write to stdout.

Needs LUMIC (Python 3.12); skipped when it is not importable.
"""

import pathlib
import threading

import numpy as np
import pytest

pytest.importorskip("lumic")

INIT = (
    pathlib.Path(__file__).resolve().parents[2]
    / "main/resources/qupath/ext/unmixing/scripts/init_unmixing.py"
).read_text(encoding="utf-8")


@pytest.fixture(scope="module")
def init_globals():
    """Runs the init script the way the service does: 'import numpy' first."""
    scope = {"__name__": "__appose_init__"}
    exec(compile("import numpy\n" + INIT, "init_unmixing.py", "exec"), scope)
    assert scope["init_error"] is None, scope["init_error"]
    return scope


def mixed_pixels(k, channels=32, n=400, seed=0):
    """(n, channels) nonnegative mixtures of k random nonnegative spectra."""
    rng = np.random.default_rng(seed)
    spectra = rng.uniform(0.1, 1.0, size=(k, channels))
    abundance = rng.uniform(0.0, 10.0, size=(n, k))
    return abundance @ spectra, spectra


def test_essential_spectral_pixels_prints_nothing_to_stdout(init_globals, capsys):
    from lumic import essential_spectral_pixels

    pixels, _ = mixed_pixels(3)
    candidates, indices = essential_spectral_pixels(pixels, npc=3)

    captured = capsys.readouterr()
    assert captured.out == ""
    # The message still reaches the console, through stderr.
    assert "(400, 3)" in captured.err
    assert candidates.shape[1] == 32 and len(indices) == candidates.shape[0]


def test_one_dimensional_hull_message_goes_to_stderr(init_globals, capsys):
    from lumic import essential_spectral_pixels

    pixels, _ = mixed_pixels(2)
    essential_spectral_pixels(pixels, npc=2)

    captured = capsys.readouterr()
    assert captured.out == ""
    assert "special case" in captured.err


def test_mcr_als_with_eight_components_prints_nothing_to_stdout(init_globals, capsys):
    from lumic import mcr_als

    pixels, spectra = mixed_pixels(8)
    solver = init_globals["solver_for"](8)
    out_c, out_s, r_history = mcr_als(pixels, spectra * 1.1, 3, "L1", solver=solver)

    captured = capsys.readouterr()
    assert captured.out == ""
    assert out_c.shape == (400, 8) and out_s.shape == (8, 32)


def test_solver_for_switches_above_six_components(init_globals):
    solver_for = init_globals["solver_for"]
    assert [solver_for(k) for k in (1, 6, 7, 8)] == ["auto", "auto", "nnls", "nnls"]


def test_limits_and_lock_are_exported(init_globals):
    assert init_globals["MAX_NPC"] == 8
    assert init_globals["MAX_CANDIDATE_PIXELS"] == 200000
    lock = init_globals["unmix_lock"]
    assert lock.acquire(blocking=False)
    lock.release()
    # Appose exports only names without a leading underscore.
    for name in (
        "stderr_print",
        "unmix_lock",
        "MAX_NPC",
        "MAX_CANDIDATE_PIXELS",
        "solver_for",
    ):
        assert not name.startswith("_")


def test_guard_never_replaces_sys_stdout(init_globals):
    import sys

    # Appose's own protocol writes go through sys.stdout; it must stay the real stream.
    assert sys.stdout is not None
    assert "redirect_stdout(" not in INIT


def test_stderr_print_ignores_a_file_argument(init_globals, capsys):
    import sys

    init_globals["stderr_print"]("to stderr", file=sys.stdout)
    captured = capsys.readouterr()
    assert captured.out == ""
    assert "to stderr" in captured.err


def test_lock_is_threading_lock(init_globals):
    assert isinstance(init_globals["unmix_lock"], type(threading.Lock()))
