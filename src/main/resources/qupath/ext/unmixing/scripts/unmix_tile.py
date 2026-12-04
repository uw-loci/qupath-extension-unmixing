"""
Appose task: unmix one tile with known reference spectra, using LUMIC's
positive (nonnegative) least squares. One task per 512 x 512 tile.

Inputs (Appose injects them as Python variables):
    image         : NDArray float32 (C, H, W), the tile's channels in image order
    out           : NDArray float32 (K+1, H, W), allocated by Java, filled here:
                    out[:K] abundances, out[K] residual
    basis         : NDArray float64 (K, C), reference spectra as stored (raw)
    normalization : "none" | "L1" | "L2", applied to the reference rows before
                    the fit (LUMIC normalize_components)
    residual      : "rms"      -> sqrt(mean over channels of (x - a S)^2), in the
                                  image's intensity units
                    "relative" -> ||x - a S|| / ||x||
    nan_policy    : "zero" -> a pixel that cannot be fit gets abundance 0 (its
                              residual is then the whole pixel); a pixel with a
                              non-finite input value gets 0 everywhere
                    "nan"  -> both get NaN in every output channel

Outputs (task.outputs):
    stats : JSON string {"solved_pixels", "zero_pixels", "nan_pixels",
            "bvls_fallback", "seconds", "sum_sq_res", "sum_sq_x"}
    sum_sq_res and sum_sq_x are over the fitted and all-zero pixels, so Java can
    report the region's relative residual ||X - A S|| / ||X||.

All-zero pixels (and pixels Java zeroed outside the chosen annotations) get
abundance 0 and residual 0 without a solve. Holds unmix_lock (init_unmixing.py)
around the LUMIC call; the solver comes from solver_for(K), which never writes
to stdout. Ends with gc.collect(), which frees the previous tile's arrays.
"""

import gc
import json
import re
import time
import warnings

import numpy as np

# The runner retries a failed task only when no UPDATE arrived, so announce that
# Python started before any work: a tile killed part-way must not be resubmitted.
task.update(message="unmix_tile started")

t0 = time.time()
from lumic import normalize_components, positive_least_squares  # noqa: E402

img = image.ndarray()
dst = out.ndarray()
spectra = np.asarray(basis.ndarray(), dtype=np.float64)
n_channels, h, w = img.shape
k = spectra.shape[0]
if spectra.ndim != 2 or spectra.shape[1] != n_channels:
    raise ValueError(
        "The reference spectra have %d channels but the tile has %d channels."
        % (spectra.shape[-1], n_channels)
    )
if tuple(dst.shape) != (k + 1, h, w):
    raise ValueError(
        "Output array shape %s, expected %s" % (tuple(dst.shape), (k + 1, h, w))
    )

pixels = img.reshape(n_channels, -1).T.astype(np.float64)  # (N, C)
n = pixels.shape[0]
nonfinite = ~np.isfinite(pixels).all(axis=1)
zero = ~nonfinite & (pixels == 0).all(axis=1)
solve = ~(nonfinite | zero)

do_norm = False if normalization in (None, "", "none") else normalization
components = normalize_components(spectra, do_norm=do_norm)
abundance = np.zeros((n, k), dtype=np.float64)
bvls_fallback = 0
if solve.any():
    with unmix_lock, warnings.catch_warnings(record=True) as caught:
        warnings.simplefilter("always", RuntimeWarning)
        abundance[solve] = positive_least_squares(
            pixels[solve], components, do_norm=False, solver=solver_for(k)
        )
    for warning in caught:
        found = re.search(r"BVLS fallback was used for (\d+)", str(warning.message))
        if found:
            bvls_fallback += int(found.group(1))

unresolved = solve & np.isnan(abundance).any(axis=1)
abundance[unresolved] = 0.0  # residual below is then the whole pixel
clean = np.where(nonfinite[:, None], 0.0, pixels)
diff = clean - abundance @ components
sq_res = np.square(diff).sum(axis=1)
if residual == "relative":
    sq_x = np.square(clean).sum(axis=1)
    res = np.divide(np.sqrt(sq_res), np.sqrt(sq_x), out=np.zeros(n), where=sq_x > 0)
else:
    res = np.sqrt(sq_res / n_channels)
fitted = ~(nonfinite | unresolved)
sum_sq_res = float(sq_res[fitted].sum())
sum_sq_x = float(np.square(clean[fitted]).sum())

if nan_policy == "nan":
    bad = nonfinite | unresolved
    abundance[bad] = np.nan
    res[bad] = np.nan
else:
    res[nonfinite] = 0.0

dst[:k] = abundance.T.reshape(k, h, w)
dst[k] = res.reshape(h, w)

task.outputs["stats"] = json.dumps(
    {
        "solved_pixels": int(solve.sum()),
        "zero_pixels": int(zero.sum()),
        "nan_pixels": int((nonfinite | unresolved).sum()),
        "bvls_fallback": int(bvls_fallback),
        "seconds": time.time() - t0,
        "sum_sq_res": sum_sq_res,
        "sum_sq_x": sum_sq_x,
    }
)

# Appose's task scope sits in a reference cycle: collect, or every finished tile's arrays stay
# in memory until Python's cycle collector happens to run.
gc.collect()
