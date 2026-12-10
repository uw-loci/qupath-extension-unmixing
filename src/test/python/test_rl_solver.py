"""Tests for the optional Richardson-Lucy solver in scripts/init_unmixing.py and the
task scripts that call it (unmix_tile.py, remix_score.py, unmix_region.py).

The GPU kernel tests need the GPU environment (CuPy) and an NVIDIA card; they are
skipped without them, unless UNMIXING_REQUIRE_GPU=1 is set. Everything else runs
wherever LUMIC is installed.

Needs LUMIC (Python 3.12); skipped when it is not importable.
"""

import json
import os
import pathlib

import numpy as np
import pytest

lumic = pytest.importorskip("lumic")

from test_remix_score import run as run_remix  # noqa: E402
from test_unmix_tile import harness_image, run_tile  # noqa: E402

SCRIPTS = (
    pathlib.Path(__file__).resolve().parents[2]
    / "main/resources/qupath/ext/unmixing/scripts"
)
INIT = (SCRIPTS / "init_unmixing.py").read_text(encoding="utf-8")
CONTRACT = (
    pathlib.Path(__file__).resolve().parents[1]
    / "resources/qupath/ext/unmixing/rl_tile_contract.json"
)


def fresh_init():
    scope = {"__name__": "__appose_init__"}
    exec(compile("import numpy\n" + INIT, "init_unmixing.py", "exec"), scope)
    assert scope["init_error"] is None, scope["init_error"]
    return scope


@pytest.fixture
def init():
    return fresh_init()


def smooth_references(k, channels, seed):
    """(k, channels) Gaussian emission-like spectra, L1-normalized as the tiles use them."""
    rng = np.random.default_rng(seed)
    x = np.arange(channels)
    centers = np.sort(rng.uniform(2, channels - 3, size=k))
    widths = rng.uniform(1.5, 5.0, size=k)
    refs = np.exp(-0.5 * ((x[None, :] - centers[:, None]) / widths[:, None]) ** 2)
    refs += rng.uniform(0, 0.02, size=refs.shape)
    return lumic.normalize_components(refs, do_norm="L1")


def noise_free_pixels(refs, n, seed):
    """n exact mixtures; each component is absent from about 30 % of them."""
    rng = np.random.default_rng(seed)
    k = refs.shape[0]
    abundance = rng.uniform(1.0, 100.0, size=(n, k))
    abundance[rng.random((n, k)) < 0.3] = 0.0
    return abundance @ refs, abundance


# --- The update, by hand --------------------------------------------------------
#
# References r1 = (0.75, 0.25), r2 = (0.25, 0.75) (row sums 1), pixel y = (3, 1),
# start x = (1, 1):
#   iteration 1: model (1, 1), ratio (3, 1), x = (3*.75 + 1*.25, 3*.25 + 1*.75)
#                = (2.5, 1.5); change |1.5| + |0.5| = 2 of a sum of 4 (0.5)
#   iteration 2: model (2.25, 1.75), ratio (4/3, 4/7),
#                x = (2.5 * (1 + 1/7), 1.5 * (1/3 + 3/7)) = (20/7, 8/7);
#                change 5/14 + 5/14 = 5/7 of a sum of 4 (0.178...)
# With tolerance 0.2 the pixel stops after iteration 2. The exact fit is (4, 0).
HAND_REFS = np.array([[0.75, 0.25], [0.25, 0.75]])
HAND_PIXEL = np.array([[3.0, 1.0]])


def test_two_iterations_by_hand(init):
    x, iterations = init["rl_solve_cpu"](HAND_PIXEL, HAND_REFS, 2, 0.0)
    np.testing.assert_allclose(x, [[20 / 7, 8 / 7]], rtol=1e-15)
    assert iterations.tolist() == [2]


def test_the_tolerance_stops_after_the_first_small_enough_change(init):
    x, iterations = init["rl_solve_cpu"](HAND_PIXEL, HAND_REFS, 50, 0.2)
    np.testing.assert_allclose(x, [[20 / 7, 8 / 7]], rtol=1e-15)
    assert iterations.tolist() == [2]
    x, iterations = init["rl_solve_cpu"](HAND_PIXEL, HAND_REFS, 50, 0.5)
    np.testing.assert_allclose(x, [[2.5, 1.5]], rtol=1e-15)
    assert iterations.tolist() == [1]


def test_the_iteration_limit_holds_and_is_counted(init):
    pixels = np.repeat(HAND_PIXEL, 5, axis=0)
    _, _, info = init["solve_rl"](pixels, HAND_REFS, 7, 1e-12)
    assert info["iterations_max"] == 7
    assert info["iterations_sum"] == 35
    assert info["at_cap"] == 5
    _, _, info = init["solve_rl"](pixels, HAND_REFS, 50, 0.2)
    assert (info["iterations_max"], info["at_cap"]) == (2, 0)


def test_references_are_divided_by_their_sums(init):
    # r1 = (1.5, 0.5) (sum 2), r2 = (0.25, 0.75) (sum 1), y = (3, 1), x = (1, 1):
    # model (1.75, 1.25), ratio (12/7, 4/5),
    # x = ((1.5 * 12/7 + 0.5 * 4/5) / 2, 0.25 * 12/7 + 0.75 * 4/5) = (52/35, 36/35)
    refs = np.array([[1.5, 0.5], [0.25, 0.75]])
    x, _ = init["rl_solve_cpu"](HAND_PIXEL, refs, 1, 0.0)
    np.testing.assert_allclose(x, [[52 / 35, 36 / 35]], rtol=1e-15)


# --- Agreement with NNLS where both have one answer ----------------------------


# Measured (06p_rl.md), as fractions of the largest abundance: the defaults stop
# on a small change per iteration, not at the optimum, so pixels whose exact
# answer has a 0 keep a little of the light there. The slower the references
# converge (the more they overlap), the further the defaults stay from NNLS;
# long runs meet it.
#   k, C, seed, condition | defaults (1000, 1e-4) | 50000 iterations, 1e-9
#   2, 12, 0,  1.8        | 3.1e-3                | 9.7e-6
#   4, 16, 1, 29.1        | 2.2e-1                | 5.4e-3
#   6, 32, 2, 10.1        | 5.4e-2                | 4.3e-4
@pytest.mark.parametrize(
    "k, channels, seed, at_defaults, converged",
    [(2, 12, 0, 5e-3, 2e-5), (4, 16, 1, 0.3, 1e-2), (6, 32, 2, 0.08, 1e-3)],
)
def test_noise_free_data_with_fewer_components_than_channels_agree_with_nnls(
    init, k, channels, seed, at_defaults, converged
):
    refs = smooth_references(k, channels, seed)
    pixels, truth = noise_free_pixels(refs, 1500, seed)
    nnls, _, _ = init["solve_abundances_cpu"](pixels, refs)
    np.testing.assert_allclose(nnls, truth, atol=1e-9 * truth.max())
    top = np.abs(nnls).max()
    x, _ = init["rl_solve_cpu"](
        pixels, refs, init["RL_DEFAULT_ITERATIONS"], init["RL_DEFAULT_TOLERANCE"]
    )
    assert (x >= 0).all()
    assert np.abs(x - nnls).max() <= at_defaults * top
    x, _ = init["rl_solve_cpu"](pixels[:300], refs, 50000, 1e-9)
    assert np.abs(x - nnls[:300]).max() <= converged * top


def test_well_separated_detector_references_agree_with_nnls_at_the_defaults(init):
    image, refs, truth = harness_image()
    pixels = image.reshape(32, -1).T.astype(np.float64)
    pixels = pixels[(pixels != 0).any(axis=1)]
    nnls, _, _ = init["solve_abundances_cpu"](pixels, refs)
    x, _ = init["rl_solve_cpu"](
        pixels, refs, init["RL_DEFAULT_ITERATIONS"], init["RL_DEFAULT_TOLERANCE"]
    )
    # EGFP and mCherry in 32 channels: measured 1.3e-3 of the largest abundance.
    assert np.abs(x - nnls).max() <= 3e-3 * np.abs(nnls).max()


# --- Non-negativity ---------------------------------------------------------------


def test_abundances_are_never_negative_and_clipped_values_are_counted(init):
    rng = np.random.default_rng(5)
    refs = smooth_references(4, 10, 5)
    refs[0, 0] = -0.01  # a slightly negative reference value
    pixels = rng.normal(20.0, 30.0, size=(3000, 10))  # many values below 0
    expected_clipped = int((pixels < 0).sum())
    abundance, solver, info = init["solve_rl"](pixels, refs, 200, 1e-4)
    assert (abundance >= 0).all()
    assert np.isfinite(abundance).all()
    assert info["clipped_values"] == expected_clipped > 0
    assert info["clipped_reference_values"] == 1
    assert info["pixels"] == 3000
    assert solver == init["SOLVER_RL"]


def test_a_pixel_with_nothing_above_zero_gets_zero(init):
    refs = smooth_references(3, 8, 6)
    pixels = np.array([[-1.0] * 8, [0.0] * 8, [5.0] + [0.0] * 7])
    abundance, _, info = init["solve_rl"](pixels, refs, 100, 1e-4)
    assert (abundance[:2] == 0).all()
    assert (abundance[2] >= 0).all() and abundance[2].sum() > 0
    assert info["clipped_values"] == 8


def test_a_reference_with_no_positive_value_is_refused(init):
    refs = np.array([[1.0, 2.0], [-1.0, 0.0]])
    with pytest.raises(ValueError, match="no positive value"):
        init["solve_rl"](np.ones((3, 2)), refs, 10, 1e-4)


# --- Each pixel on its own ---------------------------------------------------------


def test_a_pixels_result_does_not_depend_on_the_other_pixels(init):
    refs = smooth_references(5, 20, 7)
    rng = np.random.default_rng(7)
    pixels = rng.poisson(rng.uniform(0, 50, size=(5000, 5)) @ refs * 20).astype(float)
    whole, it_whole = init["rl_solve_cpu"](pixels, refs, 20000, 1e-3)
    # Pixels stop at different iterations, none at the limit: the case where a
    # shared stop would show.
    assert it_whole.max() < 20000 and it_whole.min() < it_whole.max() / 2
    order = rng.permutation(5000)
    parts = [
        init["rl_solve_cpu"](pixels[order[i::3]], refs, 20000, 1e-3)
        for i in range(3)
    ]
    for i, (x, it) in enumerate(parts):
        np.testing.assert_allclose(x, whole[order[i::3]], rtol=1e-12, atol=1e-12)
        assert (it == it_whole[order[i::3]]).all()


def test_solver_options_defaults_and_errors(init):
    assert init["solver_options"]({}) == {
        "method": "nnls",
        "iterations": init["RL_DEFAULT_ITERATIONS"],
        "tolerance": init["RL_DEFAULT_TOLERANCE"],
    }
    o = init["solver_options"](
        {"solver_method": "rl", "rl_iterations": 50, "rl_tolerance": 0.0}
    )
    assert o == {"method": "rl", "iterations": 50, "tolerance": 0.0}
    with pytest.raises(ValueError):
        init["solver_options"]({"solver_method": "lsq"})
    with pytest.raises(ValueError):
        init["solver_options"]({"solver_method": "rl", "rl_iterations": -1})


# --- Task scripts -------------------------------------------------------------------

RL = {"solver_method": "rl", "rl_iterations": 1000, "rl_tolerance": 1e-4}


def test_unmix_tile_with_richardson_lucy_recovers_the_harness_bands():
    image, refs, truth = harness_image()
    out, stats, _ = run_tile(image, refs, normalization="none", solver=RL)
    k = refs.shape[0]
    assert stats["solver"].startswith("Richardson-Lucy")
    assert stats["gpu"] is None
    rl = stats["rl"]
    assert rl["pixels"] == stats["solved_pixels"]
    assert rl["clipped_values"] == 0
    assert 1 <= rl["iterations_max"] <= 1000
    assert (out[:k] >= 0).all()
    # Within 0.5 % of the largest abundance of the noise-free test image.
    assert np.abs(out[:k] - truth.transpose(2, 0, 1)).max() <= 5e-3 * truth.max()


def test_unmix_tile_without_solver_inputs_is_nnls_as_before():
    image, refs, _ = harness_image()
    _, stats, _ = run_tile(image, refs)
    assert stats["rl"] is None
    assert stats["solver"].startswith("LUMIC")


def test_unmix_tile_residual_is_against_the_values_as_given():
    # A pixel with a negative channel: RL fits the clipped pixel, the residual
    # still compares the fit with the value the image holds.
    refs = np.array([[1.0, 0.0, 1.0], [0.0, 1.0, 1.0]])
    image = np.array([[[4.0]], [[-2.0]], [[4.0]]], dtype=np.float32)  # (3, 1, 1)
    out, stats, _ = run_tile(image, refs, residual="rms", solver=RL)
    assert stats["rl"]["clipped_values"] == 1
    a = out[:2, 0, 0].astype(np.float64)
    fit = a @ refs
    expected = np.sqrt(np.mean((np.array([4.0, -2.0, 4.0]) - fit) ** 2))
    assert out[2, 0, 0] == pytest.approx(expected, rel=1e-5)


def test_remix_score_runs_with_the_runs_solver():
    refs = smooth_references(4, 16, 9)
    rng = np.random.default_rng(9)
    pixels = rng.poisson(
        rng.gamma(1.0, 30.0, size=(2000, 4)) * (rng.random((2000, 4)) > 0.5) @ refs * 10
    ).astype(float)
    result = run_remix(pixels, refs, normalization="L1", solver=RL)
    assert "error" not in result, result
    assert result["solver"].startswith("Richardson-Lucy")
    nnls = run_remix(pixels, refs, normalization="L1")
    assert nnls["solver"].startswith("LUMIC")
    # Same ranking job with either solver; measured differences up to 0.044.
    for rl_score, nnls_score in zip(result["scores"], nnls["scores"]):
        assert abs(rl_score - nnls_score) < 0.1


def test_unmix_region_with_richardson_lucy(tmp_path):
    import test_unmix_region as region

    refs = region.reference_collection()
    path = tmp_path / "refs.json"
    refs.save_json(path)
    values = np.asarray(refs.values, dtype=np.float64)
    image = region.mixed_image(values, np.full((2, 3, 2), [30.0, 10.0]))
    mask = np.ones(image.shape[1:], dtype=np.uint8)
    result = region.run_script(image, mask, str(path), solver=RL)
    assert "error" not in result, result
    assert result["solver"].startswith("Richardson-Lucy")
    assert result["rl"]["pixels"] == result["n_pixels"]
    np.testing.assert_allclose(result["mean_abundance"], [30.0, 10.0], rtol=5e-3)


# --- The Java <-> Python contract ----------------------------------------------------


def test_unmix_tile_output_matches_the_java_contract_fixture():
    """PoolTileUnmixerTest parses the same file and checks the inputs Java sends."""
    contract = json.loads(CONTRACT.read_text(encoding="utf-8"))
    image = np.asarray(contract["image"], dtype=np.float32)
    refs = np.asarray(contract["basis"], dtype=np.float64)
    _, stats, _ = run_tile(
        image,
        refs,
        normalization=contract["inputs"]["normalization"],
        residual=contract["inputs"]["residual"],
        nan_policy=contract["inputs"]["nan_policy"],
        solver={
            k: v
            for k, v in contract["inputs"].items()
            if k in ("solver_method", "rl_iterations", "rl_tolerance")
        },
    )
    expected = contract["stats"]
    assert set(stats) == set(expected)
    for key in (
        "solved_pixels",
        "zero_pixels",
        "nan_pixels",
        "bvls_fallback",
        "solver",
    ):
        assert stats[key] == expected[key], key
    assert stats["rl"] == expected["rl"]
    assert stats["gpu"] is None


# --- GPU dispatch (stand-in) and kernel (CuPy) ----------------------------------------


def test_gpu_result_within_the_limit_is_kept(init):
    refs = smooth_references(3, 12, 11)
    pixels, _ = noise_free_pixels(refs, 700, 11)
    init["gpu_state"]["enabled"] = True
    calls = []

    def fake(p, c, it, tol):
        calls.append(len(p))
        return init["rl_solve_cpu"](p, c, it, tol)

    init["rl_solve_gpu"] = fake
    abundance, solver, info = init["solve_rl"](pixels, refs, 300, 1e-4)
    assert solver == init["SOLVER_RL_GPU"]
    assert info["gpu"]["fell_back"] is False
    assert info["gpu"]["checked"] == 256
    assert info["gpu"]["max_rel_diff"] == 0.0
    assert calls == [700]


def test_gpu_result_beyond_the_limit_is_replaced_by_the_cpu(init):
    refs = smooth_references(3, 12, 12)
    pixels, _ = noise_free_pixels(refs, 700, 12)
    expected, _ = init["rl_solve_cpu"](pixels, refs, 300, 1e-4)
    init["gpu_state"]["enabled"] = True

    def fake(p, c, it, tol):
        x, i = init["rl_solve_cpu"](p, c, it, tol)
        return x * 1.01, i

    init["rl_solve_gpu"] = fake
    abundance, solver, info = init["solve_rl"](pixels, refs, 300, 1e-4)
    assert solver == init["SOLVER_RL"]
    assert info["gpu"]["fell_back"] is True
    assert "differs from the CPU" in info["gpu"]["note"]
    np.testing.assert_array_equal(abundance, expected)


def test_a_gpu_that_declines_leaves_the_cpu_result(init):
    refs = smooth_references(3, 12, 13)
    pixels, _ = noise_free_pixels(refs, 100, 13)
    init["gpu_state"]["enabled"] = True
    init["rl_solve_gpu"] = lambda *a: "the GPU gave a value that is not finite"
    _, solver, info = init["solve_rl"](pixels, refs, 100, 1e-4)
    assert solver == init["SOLVER_RL"]
    assert info["gpu"] == {
        "checked": 0,
        "max_rel_diff": None,
        "fell_back": True,
        "note": "the GPU gave a value that is not finite",
    }


def cupy_or_skip():
    try:
        import cupy

        if cupy.cuda.runtime.getDeviceCount() < 1:
            raise RuntimeError("no CUDA device")
        return cupy
    except Exception as e:
        if os.environ.get("UNMIXING_REQUIRE_GPU") == "1":
            raise
        pytest.skip("no CuPy or no NVIDIA card: %s" % e)


@pytest.mark.parametrize("k, channels", [(2, 5), (4, 5), (8, 5), (8, 32), (12, 40)])
def test_the_kernel_matches_the_cpu(init, k, channels):
    cupy_or_skip()
    refs = smooth_references(k, channels, k + channels)
    rng = np.random.default_rng(k)
    pixels = rng.poisson(rng.gamma(1.0, 40.0, size=(5000, k)) @ refs * 10).astype(float)
    cpu, it_cpu = init["rl_solve_cpu"](pixels, refs, 1000, 1e-4)
    gpu, it_gpu = init["rl_solve_gpu"](pixels, refs, 1000, 1e-4)
    assert np.abs(gpu - cpu).max() <= 1e-12 * np.abs(cpu).max()
    assert (it_gpu == it_cpu).mean() > 0.999


def test_the_kernel_hand_case_and_chunks(init):
    cupy_or_skip()
    x, iterations = init["rl_solve_gpu"](HAND_PIXEL, HAND_REFS, 50, 0.2)
    np.testing.assert_allclose(x, [[20 / 7, 8 / 7]], rtol=1e-15)
    assert iterations.tolist() == [2]
    refs = smooth_references(3, 8, 14)
    pixels = np.tile(np.arange(1, 9, dtype=float), (init["GPU_CHUNK"] + 17, 1))
    gpu, _ = init["rl_solve_gpu"](pixels, refs, 200, 1e-4)
    cpu, _ = init["rl_solve_cpu"](pixels[:1], refs, 200, 1e-4)
    np.testing.assert_allclose(gpu, np.repeat(cpu, len(pixels), axis=0), rtol=1e-13)
