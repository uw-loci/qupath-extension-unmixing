"""Tests for the reference-builder task scripts, run the way Appose runs them.

region_spectrum.py, save_references.py, library_references.py and
candidate_spectra.py. Needs LUMIC (Python 3.12); skipped when it is not
importable.
"""

import hashlib
import json
import pathlib
import threading

import numpy as np
import pytest

pytest.importorskip("lumic")
from lumic import SpectrumCollection  # noqa: E402
from lumic.simulation import (  # noqa: E402
    SpectralDetector,
    load_offline_emission_spectrum,
)

SCRIPTS = (
    pathlib.Path(__file__).resolve().parents[2]
    / "main/resources/qupath/ext/unmixing/scripts"
)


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
        self.updates.append((message, current, maximum))


def run_script(name, **inputs):
    """Runs scripts/<name>.py with the init globals; returns the parsed result_json."""
    task = FakeTask()
    scope = {
        "task": task,
        "unmix_lock": threading.Lock(),
        "MAX_NPC": 8,
        "MAX_CANDIDATE_PIXELS": 200000,
        "solver_for": lambda k: "auto" if k <= 6 else "nnls",
        "lumic_version": "0.1.0",
    }
    scope.update(inputs)
    source = (SCRIPTS / (name + ".py")).read_text(encoding="utf-8")
    exec(compile(source, name + ".py", "exec"), scope)
    return json.loads(task.outputs["result_json"]), task


def harness_refs():
    """EGFP + mCherry on the LSM 980 profile, exactly as harness/make_test_image.py builds them."""
    det = SpectralDetector.from_profile("980_32ch")
    refs = np.stack(
        [det.sample(*load_offline_emission_spectrum(n)) for n in ("EGFP", "mCherry")]
    )
    return det, refs


# --- region_spectrum ---------------------------------------------------------


def test_region_mean_std_and_counts_match_numpy():
    rng = np.random.default_rng(1)
    img = rng.uniform(10, 100, size=(4, 20, 30)).astype(np.float32)
    mask = np.zeros((20, 30), dtype=np.uint8)
    mask[5:15, 10:25] = 1
    r, _ = run_script(
        "region_spectrum",
        image=FakeNDArray(img),
        mask=FakeNDArray(mask),
        type_max=65535.0,
        skip_saturated=True,
        brighter_half=False,
    )
    px = img.reshape(4, -1).T[mask.reshape(-1) != 0].astype(float)
    assert r["n"] == 150
    np.testing.assert_allclose(r["mean"], px.mean(axis=0), rtol=1e-12)
    np.testing.assert_allclose(r["std"], px.std(axis=0), rtol=1e-10)
    np.testing.assert_allclose(r["sum"], px.sum(axis=0), rtol=1e-12)
    np.testing.assert_allclose(r["sum_sq"], (px**2).sum(axis=0), rtol=1e-12)
    assert r["saturated"] == 0


def test_saturated_pixels_are_counted_and_left_out_when_asked():
    img = np.full((3, 4, 4), 100, dtype=np.float32)
    img[1, 0, 0] = 255  # one saturated pixel (8-bit maximum in one channel)
    img[2, 0, 1] = 255
    mask = np.ones((4, 4), dtype=np.uint8)
    skip, _ = run_script(
        "region_spectrum",
        image=FakeNDArray(img),
        mask=FakeNDArray(mask),
        type_max=255.0,
        skip_saturated=True,
        brighter_half=False,
    )
    keep, _ = run_script(
        "region_spectrum",
        image=FakeNDArray(img),
        mask=FakeNDArray(mask),
        type_max=255.0,
        skip_saturated=False,
        brighter_half=False,
    )
    assert skip["saturated"] == 2 and keep["saturated"] == 2
    assert skip["n"] == 14 and keep["n"] == 16
    np.testing.assert_allclose(skip["mean"], [100, 100, 100])


def test_brighter_half_keeps_pixels_at_or_above_the_median_total():
    img = np.zeros((2, 1, 4), dtype=np.float32)
    img[:, 0, :] = [[1, 2, 3, 4], [1, 2, 3, 4]]
    mask = np.ones((1, 4), dtype=np.uint8)
    r, _ = run_script(
        "region_spectrum",
        image=FakeNDArray(img),
        mask=FakeNDArray(mask),
        type_max=-1.0,
        skip_saturated=True,
        brighter_half=True,
    )
    assert r["n"] == 2
    np.testing.assert_allclose(r["mean"], [3.5, 3.5])
    assert r["excluded_dim"] == 2


def test_an_empty_region_is_an_error():
    r, _ = run_script(
        "region_spectrum",
        image=FakeNDArray(np.ones((2, 3, 3), dtype=np.float32)),
        mask=FakeNDArray(np.zeros((3, 3), dtype=np.uint8)),
        type_max=-1.0,
        skip_saturated=True,
        brighter_half=False,
    )
    assert "no pixels" in r["error"]


# --- save_references ---------------------------------------------------------


def test_saved_set_loads_in_lumic_with_identical_values(tmp_path):
    det, refs = harness_refs()
    edges = det.bin_edges
    bands = np.column_stack((edges[:-1], edges[1:]))
    target = tmp_path / "refs.json"
    r, _ = run_script(
        "save_references",
        values=FakeNDArray(refs.copy()),
        names=["EGFP", "mCherry"],
        wavelengths_nm=[float(v) for v in det.channel_centers],
        bands_nm=bands.tolist(),
        row_provenance_json=json.dumps(
            [{"source": "lumic_bundled"}, {"source": "lumic_bundled"}]
        ),
        provenance_json=json.dumps({"method": "library", "lumic_version": "0.1.0"}),
        path=str(target),
    )
    assert "error" not in r, r
    back = SpectrumCollection.load_json(target)
    assert np.array_equal(back.values, refs)
    assert np.array_equal(back.wavelengths_nm, det.channel_centers)
    assert np.array_equal(back.detection_bands_nm, bands)
    assert back.names == ("EGFP", "mCherry")
    assert back.provenance["method"] == "library"
    assert back.row_provenance[1]["source"] == "lumic_bundled"
    assert r["sha256"] == hashlib.sha256(target.read_bytes()).hexdigest()
    assert r["path"] == str(target)


def test_saving_a_bad_set_reports_the_error_and_writes_nothing(tmp_path):
    target = tmp_path / "bad.json"
    r, _ = run_script(
        "save_references",
        values=FakeNDArray(np.array([[1.0, np.nan]])),
        names=["A"],
        wavelengths_nm=None,
        bands_nm=None,
        row_provenance_json="[{}]",
        provenance_json="{}",
        path=str(target),
    )
    assert "finite" in r["error"]
    assert not target.exists()


# --- library_references ------------------------------------------------------


def test_bundled_egfp_mcherry_on_the_980_profile_equal_the_harness_references():
    det, refs = harness_refs()
    r, _ = run_script(
        "library_references",
        curves_json=json.dumps(
            [{"key": "egfp", "dir": None}, {"key": "mcherry", "dir": None}]
        ),
        detector_json=json.dumps({"profile": "980_32ch"}),
    )
    assert "error" not in r, r
    assert np.array_equal(np.array(r["values"]), refs)  # exact, not close
    assert np.array_equal(np.array(r["centers"]), det.channel_centers)
    assert np.array_equal(np.array(r["edges"]), det.bin_edges)
    assert r["detector_name"] == "980_32ch"
    assert 0.5 < r["coverage"][0] <= 1.0
    assert (
        r["coverage"][1] < r["coverage"][0]
    )  # the 980 profile cuts mCherry's red tail
    assert r["curve_range_nm"][0] == [463.0, 700.0]


def test_a_cached_curve_is_read_from_its_folder_with_image_centers(tmp_path):
    w = np.arange(500.0, 601.0)
    tmp_path.joinpath("user0123abcd_emission.csv").write_text(
        "wavelength_nm,relative_emission\n"
        + "".join("%r,%r\n" % (float(a), 1.0) for a in w),
        encoding="utf-8",
    )
    centers = [510.0, 530.0, 550.0, 570.0, 590.0]
    r, _ = run_script(
        "library_references",
        curves_json=json.dumps([{"key": "user0123abcd", "dir": str(tmp_path)}]),
        detector_json=json.dumps({"centers": centers}),
    )
    assert "error" not in r, r
    det = SpectralDetector.from_centers(centers)
    assert np.array_equal(np.array(r["values"][0]), det.sample(w, np.ones_like(w)))
    assert r["detector_name"] is None


def test_an_unknown_curve_is_an_error():
    r, _ = run_script(
        "library_references",
        curves_json=json.dumps([{"key": "nosuchdye", "dir": None}]),
        detector_json=json.dumps({"profile": "980_32ch"}),
    )
    assert "nosuchdye" in r["error"]


# --- candidate_spectra -------------------------------------------------------


def synthetic_mixture(seed=3, n=6000):
    """Three bundled proteins on the 980 profile, mixed with some pure pixels and light noise."""
    det = SpectralDetector.from_profile("980_32ch")
    truth = np.stack(
        [
            det.sample(*load_offline_emission_spectrum(n))
            for n in ("EBFP2", "EGFP", "mCherry")
        ]
    )
    rng = np.random.default_rng(seed)
    ab = rng.dirichlet([0.3, 0.3, 0.3], size=n) * rng.uniform(200, 2000, size=(n, 1))
    ab[:300] = 0
    for i in range(3):  # 100 pure pixels of each component
        ab[i * 100 : (i + 1) * 100, i] = rng.uniform(500, 2000, size=100)
    pixels = ab @ truth
    pixels += rng.normal(0, 0.002 * pixels.max(), size=pixels.shape)
    return np.clip(pixels, 0, None).astype(np.float32), truth


def cosine(a, b):
    return float(a @ b / (np.linalg.norm(a) * np.linalg.norm(b)))


def best_cosines(found, truth):
    return [max(cosine(t, f) for f in found) for t in truth]


def test_candidates_then_mcr_als_recover_the_synthetic_spectra():
    pixels, truth = synthetic_mixture()
    found, t1 = run_script(
        "candidate_spectra",
        pixels=FakeNDArray(pixels),
        mode="candidates",
        k=3,
        npc=4,
        f=1.0,
    )
    assert "error" not in found, found
    assert found["candidates_found"] >= 3
    profiles = np.array(found["profiles"])
    assert profiles.shape == (3, 32)
    refined, t2 = run_script(
        "candidate_spectra",
        pixels=FakeNDArray(pixels),
        mode="refine",
        start=FakeNDArray(profiles),
        k=3,
        mcr_iters=50,
        tol_percent=0.1,
        norm="L1",
    )
    assert "error" not in refined, refined
    spectra = np.array(refined["spectra"])
    assert min(best_cosines(spectra, truth)) > 0.99
    assert refined["stop_reason"] in ("converged", "max_iterations")
    assert refined["best_relative_l2"] < 0.05
    assert len(refined["r_history"]) == refined["iterations"] + 1
    assert any(u[1] is not None for u in t2.updates), "MCR-ALS reports its iterations"


def test_nine_search_dimensions_are_refused():
    pixels, _ = synthetic_mixture(n=500)
    r, _ = run_script(
        "candidate_spectra",
        pixels=FakeNDArray(pixels),
        mode="candidates",
        k=3,
        npc=9,
        f=1.0,
    )
    assert "at most 8" in r["error"]


def test_too_many_pixels_are_refused():
    r, _ = run_script(
        "candidate_spectra",
        pixels=FakeNDArray(np.ones((200001, 4), dtype=np.float32)),
        mode="candidates",
        k=2,
        npc=3,
        f=1.0,
    )
    assert "200000" in r["error"]


def test_asking_for_more_components_than_candidates_says_so():
    pixels, _ = synthetic_mixture(n=500)
    r, _ = run_script(
        "candidate_spectra",
        pixels=FakeNDArray(pixels),
        mode="candidates",
        k=30,
        npc=2,
        f=1.0,
    )
    assert "candidate spectra" in r["error"]


def test_a_flat_hull_says_to_lower_the_search_dimensions():
    _, refs = harness_refs()
    ab = np.array([[1000, 0], [0, 2000], [600, 900]] * 200, dtype=float)
    pixels = (ab @ refs).astype(np.float32)  # two spectra, no noise: rank 2
    r, _ = run_script(
        "candidate_spectra",
        pixels=FakeNDArray(pixels),
        mode="candidates",
        k=2,
        npc=4,
        f=1.0,
    )
    assert "Lower the candidate search dimensions" in r["error"]
    assert len(r["error"]) < 400, r["error"]


def test_the_candidate_search_repeats_on_the_same_pixels():
    # LUMIC's hull uses a randomized SVD; without a fixed seed, 6 search
    # dimensions gave different candidates from run to run on these pixels.
    rng = np.random.default_rng(1)
    c, k, n = 32, 4, 50000
    wl = np.linspace(0, 1, c)
    spectra = np.stack([np.exp(-(((wl - m) / 0.12) ** 2)) for m in (0.2, 0.4, 0.55, 0.75)]) + 0.05
    pixels = (rng.poisson(rng.gamma(1.0, 200.0, size=(n, k)) @ spectra) + 5).astype(np.float32)
    runs = []
    for _ in range(12):
        r, _ = run_script(
            "candidate_spectra", pixels=FakeNDArray(pixels), mode="candidates", k=k, npc=6, f=1.0
        )
        assert "error" not in r, r
        runs.append(np.array(r["profiles"]))
    for other in runs[1:]:
        np.testing.assert_array_equal(runs[0], other)
