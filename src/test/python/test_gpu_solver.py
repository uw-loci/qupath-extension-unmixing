"""Tests for the optional GPU solver in scripts/init_unmixing.py.

The dispatch tests (check against LUMIC, fallback, component limit) replace the
GPU kernel with a stand-in and run anywhere LUMIC is installed. The kernel
tests need the GPU environment (CuPy) and an NVIDIA card; they are skipped
without them, unless UNMIXING_REQUIRE_GPU=1 is set.

Needs LUMIC (Python 3.12); skipped when it is not importable.
"""

import os
import pathlib

import numpy as np
import pytest

lumic = pytest.importorskip("lumic")

INIT = (
    pathlib.Path(__file__).resolve().parents[2]
    / "main/resources/qupath/ext/unmixing/scripts/init_unmixing.py"
).read_text(encoding="utf-8")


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


def mixed_pixels(refs, n, seed, counts=True):
    """n noisy pixels; each component is absent from about a third of them.

    counts=True rounds to whole numbers, as camera tiles are (exact in float32).
    """
    rng = np.random.default_rng(seed)
    k, c = refs.shape
    abundance = rng.gamma(2.0, 400.0, size=(n, k)) * (rng.random((n, k)) > 0.35)
    mixed = np.maximum(0, abundance @ refs + rng.normal(0, 3.0, size=(n, c)))
    return np.round(mixed) if counts else mixed


def assert_bit_identical(expected, actual):
    assert expected.shape == actual.shape
    differ = expected.view(np.uint64) != actual.view(np.uint64)
    assert not differ.any(), "%d of %d values differ" % (differ.sum(), differ.size)


def with_fake_gpu(scope, fake):
    """Turns the GPU solver on with fake(pixels, components) in place of the kernel."""
    scope["gpu_state"]["enabled"] = True
    scope["gpu_solve"] = fake


# --- Dispatch: check against LUMIC, fallback, limits -----------------------------


def test_gpu_off_is_lumic_with_no_check(init):
    refs = smooth_references(4, 16, 1)
    pixels = mixed_pixels(refs, 700, 2)

    actual, fallback, solver, gpu = init["solve_abundances_checked"](pixels, refs)
    expected, _, expected_solver = init["solve_abundances_cpu"](pixels, refs)

    assert gpu is None
    assert solver == expected_solver
    assert_bit_identical(expected, actual)


def test_gpu_result_within_tolerance_is_kept(init):
    refs = smooth_references(4, 16, 3)
    pixels = mixed_pixels(refs, 3000, 4)
    lumic_result, _, _ = init["solve_abundances_cpu"](pixels, refs)
    gpu_result = lumic_result * (1 + 1e-9)
    with_fake_gpu(init, lambda p, c: gpu_result)

    actual, fallback, solver, gpu = init["solve_abundances_checked"](pixels, refs)

    assert solver == init["SOLVER_GPU"]
    assert actual is gpu_result
    assert fallback == 0
    assert gpu["checked"] == init["GPU_CHECK_PIXELS"]
    assert gpu["max_rel_diff"] == pytest.approx(1e-9, rel=1e-3)
    assert gpu["fell_back"] is False and gpu["note"] is None


def test_gpu_result_beyond_tolerance_is_replaced_by_lumic(init):
    refs = smooth_references(5, 16, 5)
    pixels = mixed_pixels(refs, 2000, 6)
    lumic_result, _, lumic_solver = init["solve_abundances_cpu"](pixels, refs)
    with_fake_gpu(init, lambda p, c: lumic_result * (1 + 1e-3))

    actual, _, solver, gpu = init["solve_abundances_checked"](pixels, refs)

    assert solver == lumic_solver
    assert_bit_identical(lumic_result, actual)
    assert gpu["fell_back"] is True
    assert gpu["max_rel_diff"] == pytest.approx(1e-3, rel=1e-3)
    assert "limit" in gpu["note"]


def test_one_wrong_pixel_among_the_checked_ones_is_caught(init):
    refs = smooth_references(4, 16, 7)
    pixels = mixed_pixels(refs, 5000, 8)
    lumic_result, _, _ = init["solve_abundances_cpu"](pixels, refs)
    wrong = lumic_result.copy()
    row = init["check_rows"](len(pixels))[100]
    wrong[row, 2] += 1e-3 * np.abs(lumic_result).max()
    with_fake_gpu(init, lambda p, c: wrong)

    actual, _, _, gpu = init["solve_abundances_checked"](pixels, refs)

    assert gpu["fell_back"] is True
    assert_bit_identical(lumic_result, actual)


def test_above_the_component_limit_lumic_solves_and_says_why(init):
    k = init["GPU_MAX_COMPONENTS"] + 1
    refs = smooth_references(k, 24, 9)
    pixels = mixed_pixels(refs, 300, 10)
    calls = []
    with_fake_gpu(init, lambda p, c: calls.append(1))

    actual, _, solver, gpu = init["solve_abundances_checked"](pixels, refs)
    expected, _, _ = init["solve_abundances_cpu"](pixels, refs)

    assert calls == []
    assert_bit_identical(expected, actual)
    assert gpu["fell_back"] is True and gpu["checked"] == 0
    assert "limit of %d" % init["GPU_MAX_COMPONENTS"] in gpu["note"]


@pytest.mark.parametrize(
    "fake, note",
    [
        (
            lambda p, c: "the references are linearly dependent in these channels",
            "dependent",
        ),
        (lambda p, c: 1 / 0, "GPU error: ZeroDivisionError"),
    ],
)
def test_a_declined_or_failed_gpu_call_is_solved_by_lumic(init, fake, note):
    refs = smooth_references(3, 12, 11)
    pixels = mixed_pixels(refs, 400, 12)
    with_fake_gpu(init, fake)

    actual, _, _, gpu = init["solve_abundances_checked"](pixels, refs)
    expected, _, _ = init["solve_abundances_cpu"](pixels, refs)

    assert_bit_identical(expected, actual)
    assert gpu["fell_back"] is True
    assert note in gpu["note"]


def test_solve_abundances_keeps_its_three_values(init):
    refs = smooth_references(4, 16, 13)
    pixels = mixed_pixels(refs, 500, 14)
    with_fake_gpu(init, lambda p, c: init["solve_abundances_cpu"](p, c)[0])

    result = init["solve_abundances"](pixels, refs)

    assert len(result) == 3
    assert result[2] == init["SOLVER_GPU"]


def test_check_rows_spread_over_the_call():
    scope = fresh_init()
    rows = scope["check_rows"](100000)
    assert len(rows) == scope["GPU_CHECK_PIXELS"]
    assert rows[0] == 0 and rows[-1] == 99999
    assert list(scope["check_rows"](10)) == list(range(10))


def test_relative_difference_edge_cases():
    rel = fresh_init()["relative_difference"]
    zeros = np.zeros((3, 2))
    assert rel(zeros, zeros) == 0.0
    assert rel(np.ones((3, 2)), zeros) == float("inf")
    lumic_rows = np.array([[1.0, 2.0], [np.nan, np.nan], [4.0, 0.0]])
    gpu_rows = np.array([[1.0, 2.0], [7.0, 7.0], [4.0, 0.004]])
    assert rel(gpu_rows, lumic_rows) == pytest.approx(0.001)  # NaN row skipped


# --- The kernel itself (GPU environment and an NVIDIA card) ----------------------


@pytest.fixture(scope="module")
def gpu():
    pytest.importorskip("cupy")
    scope = fresh_init()
    state = scope["enable_gpu_solver"]()
    if not state["enabled"]:
        # UNMIXING_REQUIRE_GPU=1 (on a machine with the card) turns a skip into a
        # failure, so a kernel that no longer compiles cannot pass as "skipped".
        assert not os.environ.get("UNMIXING_REQUIRE_GPU"), state["reason"]
        pytest.skip("GPU solver unavailable: %s" % state["reason"])
    return scope


@pytest.mark.parametrize(
    "k, channels, counts",
    [
        (1, 5, True),
        (4, 5, True),
        (4, 32, False),
        (6, 32, True),
        (7, 32, True),
        (8, 32, True),
        (8, 9, False),
        (10, 32, True),
    ],
)
def test_kernel_agrees_with_lumic(gpu, k, channels, counts):
    refs = smooth_references(k, channels, 20 + k)
    pixels = mixed_pixels(refs, 5000, 40 + k, counts=counts)

    result = gpu["gpu_solve"](pixels, refs)
    expected, _, _ = gpu["solve_abundances_cpu"](pixels, refs)

    assert not isinstance(result, str), result
    assert gpu["relative_difference"](result, expected) < 1e-12


def test_exact_fits_prefer_the_simpler_set_as_lumic_does(gpu):
    refs = smooth_references(4, 16, 30)
    rng = np.random.default_rng(31)
    abundance = np.zeros((600, 4))
    for i in range(600):
        present = rng.choice(4, size=1 + i % 3, replace=False)
        abundance[i, present] = rng.uniform(10, 1000, size=len(present))
    pixels = abundance @ refs  # noise-free: every pixel is an exact fit

    result = gpu["gpu_solve"](pixels, refs)
    expected, _, _ = gpu["solve_abundances_cpu"](pixels, refs)

    np.testing.assert_array_equal(result == 0, expected == 0)
    assert gpu["relative_difference"](result, expected) < 1e-12


def test_dependent_references_are_declined(gpu):
    refs = smooth_references(3, 16, 32)
    refs = np.vstack([refs, 0.5 * refs[0] + 0.5 * refs[1]])
    pixels = mixed_pixels(refs, 100, 33)

    result = gpu["gpu_solve"](pixels, refs)

    assert isinstance(result, str) and "dependent" in result


def test_whole_call_is_checked_and_kept(gpu):
    refs = smooth_references(8, 32, 34)
    pixels = mixed_pixels(refs, 70000, 35)  # more than one chunk

    actual, fallback, solver, check = gpu["solve_abundances_checked"](pixels, refs)

    assert solver == gpu["SOLVER_GPU"]
    assert check["checked"] == gpu["GPU_CHECK_PIXELS"]
    assert check["max_rel_diff"] < 1e-12
    expected, _, _ = gpu["solve_abundances_cpu"](pixels[-3000:], refs)
    assert gpu["relative_difference"](actual[-3000:], expected) < 1e-12
