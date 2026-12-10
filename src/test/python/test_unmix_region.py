"""Tests for scripts/unmix_region.py, run the way Appose runs it.

Needs LUMIC (Python 3.12); skipped when it is not importable. Run with the
extension's own environment, e.g.
    <env>/.pixi/envs/default/bin/python -m pytest src/test/python -q
"""

import json
import pathlib
import threading

import numpy as np
import pytest

lumic = pytest.importorskip("lumic")
from lumic import SpectrumCollection  # noqa: E402
from lumic.simulation import (  # noqa: E402
    SpectralDetector,
    load_offline_emission_spectrum,
)

SCRIPT = (
    pathlib.Path(__file__).resolve().parents[2]
    / "main/resources/qupath/ext/unmixing/scripts/unmix_region.py"
).read_text(encoding="utf-8")

INIT = (
    pathlib.Path(__file__).resolve().parents[2]
    / "main/resources/qupath/ext/unmixing/scripts/init_unmixing.py"
).read_text(encoding="utf-8")
INIT_SCOPE = {"__name__": "__appose_init__"}
exec(compile("import numpy\n" + INIT, "init_unmixing.py", "exec"), INIT_SCOPE)

NAMES = ("EGFP", "mCherry")


class FakeNDArray:
    def __init__(self, a):
        self._a = a

    def ndarray(self):
        return self._a


class FakeTask:
    def __init__(self):
        self.outputs = {}


def reference_collection():
    detector = SpectralDetector.from_profile("980_32ch")
    values = np.stack(
        [detector.sample(*load_offline_emission_spectrum(n)) for n in NAMES]
    )
    return SpectrumCollection(
        values, wavelengths_nm=detector.channel_centers, names=NAMES
    )


def run_script(image, mask, spectra_json, normalization="none", lock=None, solver=None):
    task = FakeTask()
    refs = SpectrumCollection.load_json(spectra_json)
    scope = {
        "task": task,
        "image": FakeNDArray(image),
        "mask": FakeNDArray(mask),
        # Java reads the reference file (ReferenceSet) and passes its rows and names.
        "basis": FakeNDArray(np.asarray(refs.values, dtype=np.float64)),
        "names": list(refs.names),
        "normalization": normalization,
        "lumic_version": "test",
        "unmix_lock": lock if lock is not None else threading.Lock(),
        "solver_options": INIT_SCOPE["solver_options"],
        "solve_rl": INIT_SCOPE["solve_rl"],
    }
    scope.update(solver or {})
    exec(compile(SCRIPT, "unmix_region.py", "exec"), scope)
    return json.loads(task.outputs["result_json"])


def mixed_image(refs, abundances):
    """(C, H, W) image whose every pixel is abundances[y, x] @ refs."""
    h, w, _ = abundances.shape
    pixels = abundances.reshape(-1, abundances.shape[2]) @ refs
    return pixels.T.reshape(refs.shape[1], h, w).astype(np.float32)


def test_recovers_known_abundances(tmp_path):
    refs = reference_collection()
    path = tmp_path / "refs.json"
    refs.save_json(path)
    rng = np.random.default_rng(0)
    ab = rng.uniform(0, 100, size=(8, 9, 2))
    image = mixed_image(np.asarray(refs.values, dtype=float), ab)
    mask = np.full((8, 9), 255, dtype=np.uint8)

    result = run_script(image, mask, path)

    assert "error" not in result, result
    assert result["names"] == list(NAMES)
    assert result["n_pixels"] == 72
    assert result["n_channels"] == 32
    assert result["nan_pixels"] == 0
    # float32 image: recovery to ~1e-5 relative, not exact
    np.testing.assert_allclose(
        result["mean_abundance"], ab.reshape(-1, 2).mean(axis=0), rtol=1e-4
    )
    assert result["relative_residual"] < 1e-5


def test_mask_limits_pixels(tmp_path):
    refs = reference_collection()
    path = tmp_path / "refs.json"
    refs.save_json(path)
    ab = np.zeros((4, 4, 2))
    ab[:2, :, 0] = 10.0  # top half: EGFP only
    ab[2:, :, 1] = 50.0  # bottom half: mCherry only
    image = mixed_image(np.asarray(refs.values, dtype=float), ab)
    mask = np.zeros((4, 4), dtype=np.uint8)
    mask[:2, :] = 1

    result = run_script(image, mask, path)

    assert result["n_pixels"] == 8
    np.testing.assert_allclose(result["mean_abundance"], [10.0, 0.0], atol=1e-3)


def test_channel_count_mismatch_is_reported(tmp_path):
    refs = reference_collection()
    path = tmp_path / "refs.json"
    refs.save_json(path)
    image = np.ones((16, 3, 3), dtype=np.float32)
    mask = np.ones((3, 3), dtype=np.uint8)

    result = run_script(image, mask, path)

    assert "32 channels but the image has 16" in result["error"]


def test_empty_mask_is_reported(tmp_path):
    refs = reference_collection()
    path = tmp_path / "refs.json"
    refs.save_json(path)
    image = np.ones((32, 3, 3), dtype=np.float32)
    mask = np.zeros((3, 3), dtype=np.uint8)

    result = run_script(image, mask, path)

    assert result["error"] == "The region contains no pixels."


def test_waits_for_the_lumic_lock(tmp_path):
    refs = reference_collection()
    path = tmp_path / "refs.json"
    refs.save_json(path)
    image = mixed_image(np.asarray(refs.values, dtype=float), np.ones((3, 3, 2)))
    mask = np.ones((3, 3), dtype=np.uint8)
    lock = threading.Lock()
    results = []

    lock.acquire()
    worker = threading.Thread(
        target=lambda: results.append(run_script(image, mask, path, lock=lock))
    )
    worker.start()
    worker.join(0.5)
    assert worker.is_alive() and not results  # blocked on the lock
    lock.release()
    worker.join(30)

    assert not worker.is_alive()
    assert "error" not in results[0], results[0]


def test_nonfinite_pixels_are_skipped_and_counted(tmp_path):
    """A NaN or Inf pixel is not fit (as in unmix_tile) and is counted in nan_pixels."""
    refs = reference_collection()
    path = tmp_path / "refs.json"
    refs.save_json(path)
    ab = np.zeros((3, 4, 2))
    ab[..., 0] = 10.0
    ab[..., 1] = 30.0
    image = mixed_image(np.asarray(refs.values, dtype=float), ab)
    image[5, 0, 0] = np.nan  # one channel of one pixel
    image[:, 2, 3] = np.inf  # every channel of another
    mask = np.ones((3, 4), dtype=np.uint8)

    result = run_script(image, mask, path)

    assert "error" not in result, result
    assert result["n_pixels"] == 12
    assert result["nan_pixels"] == 2
    np.testing.assert_allclose(result["mean_abundance"], [10.0, 30.0], rtol=1e-4)
    assert np.isfinite(result["relative_residual"])
    assert result["relative_residual"] < 1e-5


def test_region_of_only_nonfinite_pixels(tmp_path):
    refs = reference_collection()
    path = tmp_path / "refs.json"
    refs.save_json(path)
    image = np.full((32, 2, 2), np.nan, dtype=np.float32)
    mask = np.ones((2, 2), dtype=np.uint8)

    result = run_script(image, mask, path)

    assert "error" not in result, result
    assert result["nan_pixels"] == 4
    assert all(np.isnan(v) for v in result["mean_abundance"])
