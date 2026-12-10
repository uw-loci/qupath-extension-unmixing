"""Tests for scripts/unmix_tile.py, run the way Appose runs it.

Needs LUMIC (Python 3.12); skipped when it is not importable.
"""

import gc
import json
import pathlib
import threading
import weakref

import numpy as np
import pytest

pytest.importorskip("lumic")
from lumic.simulation import (  # noqa: E402
    SpectralDetector,
    load_offline_emission_spectrum,
)

SCRIPTS = (
    pathlib.Path(__file__).resolve().parents[2]
    / "main/resources/qupath/ext/unmixing/scripts"
)
SCRIPT = (SCRIPTS / "unmix_tile.py").read_text(encoding="utf-8")
INIT = (SCRIPTS / "init_unmixing.py").read_text(encoding="utf-8")


class FakeNDArray:
    def __init__(self, a):
        self._a = a

    def ndarray(self):
        return self._a


class FakeTask:
    def __init__(self):
        self.outputs = {}
        self.updates = []

    def update(self, message=None, current=None, maximum=None, info=None):
        self.updates.append(message)


def init_scope():
    """The globals init_unmixing.py gives every task, as the service runs it."""
    scope = {"__name__": "__appose_init__"}
    exec(compile("import numpy\n" + INIT, "init_unmixing.py", "exec"), scope)
    assert scope["init_error"] is None, scope["init_error"]
    return scope


INIT_SCOPE = init_scope()


def run_tile(
    image, basis, normalization="none", residual="rms", nan_policy="zero", solver=None
):
    """Runs the script on a (C, H, W) image; returns (out, stats, task).

    solver: extra solver inputs (solver_method, rl_iterations, rl_tolerance), or
    None for NNLS (what Java sends for the default solver).
    """
    scope = run_tile_scope(
        image, basis, normalization, residual, nan_policy, solver=solver
    )
    return (
        scope["out"].ndarray(),
        json.loads(scope["task"].outputs["stats"]),
        scope["task"],
    )


def run_tile_scope(
    image,
    basis,
    normalization="none",
    residual="rms",
    nan_policy="zero",
    cycle=False,
    solver=None,
):
    """Runs the script; returns the scope it ran in. cycle=True puts the scope in a
    reference cycle, as Appose's worker does."""
    image = np.ascontiguousarray(image, dtype=np.float32)
    k = basis.shape[0]
    out = np.full((k + 1,) + image.shape[1:], -1.0, dtype=np.float32)
    task = FakeTask()
    scope = {
        "task": task,
        "image": FakeNDArray(image),
        "out": FakeNDArray(out),
        "basis": FakeNDArray(np.asarray(basis, dtype=np.float64)),
        "normalization": normalization,
        "residual": residual,
        "nan_policy": nan_policy,
        "unmix_lock": threading.Lock(),
        "solver_options": INIT_SCOPE["solver_options"],
        "solve_for_run": INIT_SCOPE["solve_for_run"],
    }
    scope.update(solver or {})
    if cycle:
        task.scope = scope
    exec(compile(SCRIPT, "unmix_tile.py", "exec"), scope)
    return scope


def harness_image():
    """The harness/make_test_image.py image: three bands of known EGFP / mCherry abundance."""
    det = SpectralDetector.from_profile("980_32ch")
    refs = np.stack(
        [det.sample(*load_offline_emission_spectrum(n)) for n in ("EGFP", "mCherry")]
    )
    h, w = 120, 300
    ab = np.zeros((h, w, 2))
    ab[:, 0:100] = (1000, 0)
    ab[:, 100:200] = (0, 2000)
    ab[:, 200:300] = (600, 900)
    img = np.round((ab.reshape(-1, 2) @ refs).T.reshape(32, h, w)).astype(np.uint16)
    return img.astype(np.float32), refs, ab


def test_recovers_the_harness_bands_within_a_tenth_of_a_percent():
    image, refs, truth = harness_image()

    out, stats, _ = run_tile(image, refs, normalization="none")

    for x0, x1 in ((0, 100), (100, 200), (200, 300)):
        band_truth = truth[0, x0]
        scale = band_truth.sum()
        for k in range(2):
            got = out[k, :, x0:x1]
            err = np.abs(got - band_truth[k]).max()
            assert err <= 0.001 * scale, (x0, k, float(err), band_truth[k])
    assert stats["solved_pixels"] == 120 * 300
    assert stats["nan_pixels"] == 0
    assert stats["zero_pixels"] == 0


def test_residual_is_rms_over_channels_in_intensity_units():
    # One component b; pixel x = 2 b + d with d orthogonal to b, so the fit leaves exactly d.
    basis = np.array([[1.0, 1.0, 0.0, 0.0]])
    x = np.array([2.0, 2.0, 3.0, 4.0])
    image = np.tile(x[:, None, None], (1, 2, 3))

    out, stats, _ = run_tile(image, basis)
    np.testing.assert_allclose(out[0], 2.0, rtol=1e-6)
    np.testing.assert_allclose(out[1], 2.5, rtol=1e-6)  # ||d|| / sqrt(C) = 5 / 2

    # Intensity units: ten times brighter data, ten times the residual.
    out10, _, _ = run_tile(image * 10, basis)
    np.testing.assert_allclose(out10[1], 25.0, rtol=1e-6)

    # The region sums let Java compute ||X - A S|| / ||X|| for the record.
    assert stats["sum_sq_res"] == pytest.approx(6 * 25.0, rel=1e-6)
    assert stats["sum_sq_x"] == pytest.approx(6 * float(x @ x), rel=1e-6)


def test_relative_residual_divides_by_the_pixel_norm():
    basis = np.array([[1.0, 1.0, 0.0, 0.0]])
    x = np.array([2.0, 2.0, 3.0, 4.0])
    image = np.tile(x[:, None, None], (1, 1, 2))

    out, _, _ = run_tile(image, basis, residual="relative")

    np.testing.assert_allclose(out[1], 5.0 / np.sqrt(33.0), rtol=1e-6)


def test_l1_abundance_is_the_signal_summed_over_channels():
    basis = np.array([[1.0, 1.0, 0.0, 0.0]])
    x = np.array([2.0, 2.0, 3.0, 4.0])
    image = np.tile(x[:, None, None], (1, 1, 1))

    out, _, _ = run_tile(image, basis, normalization="L1")

    np.testing.assert_allclose(
        out[0], 4.0, rtol=1e-6
    )  # 2 + 2 over the component's channels
    np.testing.assert_allclose(
        out[1], 2.5, rtol=1e-6
    )  # residual does not depend on the scale


def test_all_zero_pixels_are_zero_without_a_solve():
    image, refs, _ = harness_image()
    image[:, :10, :] = 0

    out, stats, _ = run_tile(image, refs)

    assert stats["zero_pixels"] == 10 * 300
    assert stats["solved_pixels"] == 110 * 300
    assert (out[:, :10, :] == 0).all()


def test_nonfinite_input_pixels_follow_the_nan_policy():
    image, refs, _ = harness_image()
    image[3, 5, 7] = np.nan

    out, stats, _ = run_tile(image, refs, nan_policy="zero")
    assert stats["nan_pixels"] == 1
    assert (out[:, 5, 7] == 0).all()
    assert np.isfinite(out).all()

    out, stats, _ = run_tile(image, refs, nan_policy="nan")
    assert stats["nan_pixels"] == 1
    assert np.isnan(out[:, 5, 7]).all()
    assert np.isfinite(np.delete(out.reshape(3, -1), 5 * 300 + 7, axis=1)).all()


def test_eight_components_use_the_solver_that_prints_nothing(capsys):
    rng = np.random.default_rng(1)
    basis = rng.uniform(0.1, 1.0, size=(8, 32))
    ab = rng.uniform(0, 50, size=(8, 6 * 7))
    image = (ab.T @ basis).T.reshape(32, 6, 7)

    out, stats, _ = run_tile(image, basis)

    assert capsys.readouterr().out == ""
    np.testing.assert_allclose(out[:8].reshape(8, -1), ab, rtol=1e-3, atol=1e-2)
    assert stats["solved_pixels"] == 42


def test_reports_that_python_started():
    image, refs, _ = harness_image()

    _, _, task = run_tile(image[:, :4, :4], refs)

    # ApposeTaskRunner retries a failed task only when no UPDATE arrived; a tile killed
    # part-way (cancel) must not be resubmitted.
    assert task.updates, "unmix_tile must call task.update() before solving"


def test_channel_mismatch_is_an_error():
    image = np.ones((16, 2, 2), dtype=np.float32)
    with pytest.raises(ValueError, match="16 channels"):
        run_tile(image, np.ones((2, 32)))


def test_the_next_tile_frees_the_previous_tiles_arrays():
    # With the cycle collector off, a scope in a reference cycle is freed only by an
    # explicit collection; each tile must not leave the previous one's arrays alive.
    image, refs, _ = harness_image()
    gc.collect()
    gc.disable()
    try:
        first = run_tile_scope(image, refs, cycle=True)
        pixels = weakref.ref(first["pixels"])
        del first
        run_tile_scope(image, refs, cycle=True)
        assert pixels() is None, "the previous tile's arrays are still in memory"
    finally:
        gc.enable()
        gc.collect()
