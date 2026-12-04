"""Golden tests for solve_abundances() in scripts/init_unmixing.py.

Above six components the extension calls SciPy's nnls itself instead of going
through LUMIC's scikit-learn wrapper. The result must stay bit-identical to
lumic.positive_least_squares(solver="nnls"); these tests fail if a LUMIC or
SciPy update changes either path. The direct path uses LUMIC's private
_solve_batch_with_bvls, so a LUMIC update that drops it also fails here.

Needs LUMIC (Python 3.12); skipped when it is not importable.
"""

import pathlib

import numpy as np
import pytest

lumic = pytest.importorskip("lumic")

INIT = (
    pathlib.Path(__file__).resolve().parents[2]
    / "main/resources/qupath/ext/unmixing/scripts/init_unmixing.py"
).read_text(encoding="utf-8")


@pytest.fixture(scope="module")
def init():
    scope = {"__name__": "__appose_init__"}
    exec(compile("import numpy\n" + INIT, "init_unmixing.py", "exec"), scope)
    assert scope["init_error"] is None, scope["init_error"]
    return scope


def smooth_references(k, channels, seed):
    """(k, channels) Gaussian emission-like spectra, L1-normalized as the tiles use them."""
    rng = np.random.default_rng(seed)
    x = np.arange(channels)
    centers = np.sort(rng.uniform(2, channels - 3, size=k))
    widths = rng.uniform(1.5, 5.0, size=k)
    refs = np.exp(-0.5 * ((x[None, :] - centers[:, None]) / widths[:, None]) ** 2)
    refs += rng.uniform(0, 0.02, size=refs.shape)
    return lumic.normalize_components(refs, do_norm="L1")


def mixed_pixels(refs, n, seed):
    """n noisy pixels; each component is absent from about a third of them."""
    rng = np.random.default_rng(seed)
    k = refs.shape[0]
    abundance = rng.gamma(2.0, 400.0, size=(n, k)) * (rng.random((n, k)) > 0.35)
    clean = abundance @ refs
    return np.maximum(0, clean + rng.normal(0, 3.0, size=clean.shape))


def assert_bit_identical(expected, actual):
    assert expected.shape == actual.shape
    assert expected.dtype == actual.dtype
    differ = expected.view(np.uint64) != actual.view(np.uint64)
    assert not differ.any(), "%d of %d values differ, max |diff| %g" % (
        differ.sum(),
        differ.size,
        np.nanmax(np.abs(expected - actual)),
    )


@pytest.mark.parametrize(
    "k, channels, n, seed",
    [(7, 32, 2500, 0), (8, 32, 2048, 1), (8, 9, 1001, 2), (12, 16, 300, 3)],
)
def test_above_six_components_matches_lumic_nnls_bit_for_bit(
    init, k, channels, n, seed
):
    refs = smooth_references(k, channels, seed)
    pixels = mixed_pixels(refs, n, seed + 100)

    expected = lumic.positive_least_squares(pixels, refs, do_norm=False, solver="nnls")
    actual, fallback, solver = init["solve_abundances"](pixels, refs)

    assert_bit_identical(expected, actual)
    assert fallback == 0
    assert solver == init["SOLVER_DIRECT_NNLS"]


def test_a_batch_nnls_rejects_is_retried_as_lumic_retries_it(init, monkeypatch):
    from scipy import optimize

    refs = smooth_references(8, 32, 4)
    pixels = mixed_pixels(refs, 2500, 104)
    bad = pixels[1234].copy()
    real_nnls = optimize.nnls

    def nnls_failing_on_one_pixel(a, b, *args, **kwargs):
        if np.array_equal(b, bad):
            raise RuntimeError("Maximum number of iterations reached.")
        return real_nnls(a, b, *args, **kwargs)

    monkeypatch.setattr(optimize, "nnls", nnls_failing_on_one_pixel)
    with pytest.warns(RuntimeWarning, match="BVLS fallback was used for 1000"):
        expected = lumic.positive_least_squares(
            pixels, refs, do_norm=False, solver="nnls"
        )
    actual, fallback, _ = init["solve_abundances"](pixels, refs)

    assert_bit_identical(expected, actual)
    assert fallback == 1000  # the whole batch 1000-1999 is refit


def test_up_to_six_components_is_lumics_auto_solver(init):
    refs = smooth_references(4, 32, 5)
    pixels = mixed_pixels(refs, 1500, 105)

    expected = lumic.positive_least_squares(pixels, refs, do_norm=False, solver="auto")
    actual, fallback, solver = init["solve_abundances"](pixels, refs)

    assert_bit_identical(expected, actual)
    assert fallback == 0
    assert solver == init["SOLVER_LUMIC_AUTO"]


def test_without_lumics_bvls_helper_lumics_own_solver_runs(init, monkeypatch):
    import lumic.unmixing

    monkeypatch.delattr(lumic.unmixing, "_solve_batch_with_bvls")
    refs = smooth_references(7, 32, 6)
    pixels = mixed_pixels(refs, 500, 106)

    actual, _, solver = init["solve_abundances"](pixels, refs)

    assert solver == init["SOLVER_LUMIC_NNLS"]
    monkeypatch.undo()
    expected = lumic.positive_least_squares(pixels, refs, do_norm=False, solver="nnls")
    assert_bit_identical(expected, actual)
