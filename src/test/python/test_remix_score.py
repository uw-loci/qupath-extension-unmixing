"""Tests for scripts/remix_score.py, run the way Appose runs it.

Needs LUMIC (Python 3.12); skipped when it is not importable.
"""

import json
import pathlib
import threading

import numpy as np
import pytest

pytest.importorskip("lumic")

SCRIPTS = (
    pathlib.Path(__file__).resolve().parents[2]
    / "main/resources/qupath/ext/unmixing/scripts"
)
SCRIPT = (SCRIPTS / "remix_score.py").read_text(encoding="utf-8")
INIT = (SCRIPTS / "init_unmixing.py").read_text(encoding="utf-8")


def init_scope():
    """The globals init_unmixing.py gives every task, as the service runs it."""
    scope = {"__name__": "__appose_init__"}
    exec(compile("import numpy\n" + INIT, "init_unmixing.py", "exec"), scope)
    assert scope["init_error"] is None, scope["init_error"]
    return scope


INIT_SCOPE = init_scope()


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


def run(pixels, basis, normalization="L1", seed=0, solver=None):
    """solver: extra solver inputs (solver_method, rl_iterations, rl_tolerance), or None for NNLS."""
    task = FakeTask()
    scope = {
        "task": task,
        "pixels": FakeNDArray(np.asarray(pixels, dtype=np.float64)),
        "basis": FakeNDArray(np.asarray(basis, dtype=np.float64)),
        "normalization": normalization,
        "seed": seed,
        "unmix_lock": threading.Lock(),
        "solver_options": INIT_SCOPE["solver_options"],
        "solve_for_run": INIT_SCOPE["solve_for_run"],
    }
    scope.update(solver or {})
    exec(compile(SCRIPT, "remix_score.py", "exec"), scope)
    assert task.updates[0] == "remix_score started"
    return json.loads(task.outputs["result_json"])


def sparse_pixels(basis, n=3000, density=0.3, seed=1):
    rng = np.random.default_rng(seed)
    k = basis.shape[0]
    a = rng.gamma(2.0, 50.0, size=(n, k)) * (rng.random((n, k)) < density)
    return a @ basis


# LuCa 5-filter scan signatures (rows = PD-L1, CD8, FoxP3, CD68, PD-1, CK, DAPI, AF).
LUCA_S = np.array(
    [
        [0.14, 4.49, 0.00, 0.05, 0.00],
        [0.87, 2.40, 6.51, 0.00, 0.15],
        [0.29, 1.10, 12.05, 7.38, 0.00],
        [0.49, 0.00, 6.01, 32.45, 0.82],
        [0.08, 0.19, 0.30, 3.71, 3.90],
        [0.16, 0.06, 0.29, 1.21, 3.39],
        [7.42, 0.00, 0.00, 0.00, 0.00],
        [2.21, 2.12, 1.02, 1.28, 0.04],
    ]
)


def test_distinct_references_score_near_one():
    basis = np.eye(4) * np.array([[1.0], [2.0], [3.0], [4.0]])
    r = run(sparse_pixels(basis), basis)
    assert len(r["scores"]) == 4
    assert min(r["scores"]) > 0.99, r
    assert len(r["noise_sd"]) == 4
    assert r["n_pixels"] > 0 and r["seed"] == 0


def test_more_components_than_channels_scores_below_one_and_is_repeatable():
    pixels = sparse_pixels(LUCA_S, n=2000)
    a = run(pixels, LUCA_S, normalization="L1", seed=0)
    b = run(pixels, LUCA_S, normalization="L1", seed=0)
    assert a == {**b, "seconds": a["seconds"]}
    scores = [s for s in a["scores"] if s is not None]
    assert len(a["scores"]) == 8
    assert min(scores) < 0.95, a
    assert "nnls" in a["solver"], a["solver"]


def test_a_component_never_in_the_pixels_has_no_score():
    # Channel 3 is never lit, and only the third reference uses it.
    basis = np.array([[1.0, 0.2, 0.0, 0.0], [0.1, 1.0, 0.3, 0.0], [0.0, 0.0, 0.0, 1.0]])
    pixels = sparse_pixels(basis[:2], n=500)
    r = run(pixels, basis)
    assert r["scores"][2] is None, r
    assert r["nonzero_fraction"][2] == 0.0
    assert r["scores"][0] is not None


def test_near_identical_pair_scores_below_a_distinct_component():
    basis = np.array(
        [
            [1.0, 0.5, 0.1, 0.0, 0.0],
            [1.0, 0.52, 0.1, 0.0, 0.0],
            [0.0, 0.0, 0.1, 1.0, 0.4],
        ]
    )
    # With exact pixels the fit's residual, and so the added noise, is 0 and even the pair is
    # recovered exactly; measured pixels carry noise.
    pixels = sparse_pixels(basis, density=0.5)
    pixels += np.random.default_rng(2).normal(0, 2.0, pixels.shape)
    r = run(pixels, basis, normalization="none")
    assert min(r["noise_sd"]) > 1.0, r
    assert r["scores"][2] > 0.99, r
    assert max(r["scores"][0], r["scores"][1]) < r["scores"][2]


def test_mismatched_channels_report_an_error():
    r = run(np.ones((10, 4)), np.ones((2, 5)))
    assert "error" in r and "5 channels" in r["error"]


def test_empty_sample_reports_an_error():
    r = run(np.zeros((10, 3)), np.eye(3))
    assert "error" in r and "fewer than two pixels" in r["error"]
