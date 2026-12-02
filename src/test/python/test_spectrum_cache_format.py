"""LUMIC reads the curve files the Java spectrum cache writes.

fpbase18_emission.csv is what SpectrumCache.storeFpbase writes for FPbase
spectrum 18 (EGFP); SpectrumCacheTest asserts the Java output equals it byte for
byte. Here LUMIC's own offline loader reads it, and the curve must equal
LUMIC's bundled EGFP curve (the same FPbase spectrum, rounded to 6 decimals).
"""

import json
import pathlib

import numpy as np
import pytest

pytest.importorskip("lumic")
from lumic.simulation import (  # noqa: E402
    SpectralDetector,
    load_offline_emission_spectrum,
)

FIXTURES = (
    pathlib.Path(__file__).resolve().parents[1] / "resources/qupath/ext/unmixing/fpbase"
)


def test_lumic_loads_the_cached_curve_by_key():
    w, v = load_offline_emission_spectrum("fpbase18", directory=FIXTURES)
    response = json.loads(
        (FIXTURES / "spectrum_18_response.json").read_text(encoding="utf-8")
    )
    data = np.asarray(response["data"]["spectrum"]["data"], dtype=float)
    np.testing.assert_array_equal(w, data[:, 0])
    np.testing.assert_array_equal(v, data[:, 1])


def test_cached_egfp_equals_lumics_bundled_egfp():
    w, v = load_offline_emission_spectrum("fpbase18", directory=FIXTURES)
    bw, bv = load_offline_emission_spectrum("EGFP")
    np.testing.assert_array_equal(w, bw)
    assert np.max(np.abs(v - bv)) < 1e-6
    det = SpectralDetector.from_profile("980_32ch")
    np.testing.assert_allclose(det.sample(w, v), det.sample(bw, bv), rtol=1e-5)
