"""
Appose task: unmix the pixels of one region with known reference spectra,
using LUMIC's positive (nonnegative) least squares, or the optional
Richardson-Lucy solver.

Inputs (Appose injects them as Python variables):
    image         : NDArray float32 (C, H, W), the region's channels in image order
    mask          : NDArray uint8 (H, W), nonzero = pixel belongs to the region
    basis         : NDArray float64 (K, C), reference spectra as stored (raw)
    names         : list of K str, component names in row order
    normalization : str, "none" | "L1" | "L2", applied to the reference rows
                    before the fit (LUMIC normalize_components)
    solver_method, rl_iterations, rl_tolerance : optional, the run's solver
                    (as in unmix_tile.py; default NNLS)

Outputs (task.outputs):
    result_json : JSON string
        {"names": [K str], "n_pixels": int, "n_channels": int,
         "mean_abundance": [K float], "nan_pixels": int,
         "relative_residual": float, "lumic_version": str, "solver": str,
         "rl": null or solve_rl()'s counts}
      or {"error": "..."}

relative_residual is ||X - A S|| / ||X|| over the region (Frobenius norms):
0 means the references explain every pixel exactly. Pixels with a NaN or Inf
channel, and pixels the solver leaves unresolved, are left out of the means and
the residual and counted in nan_pixels.

Holds unmix_lock (from init_unmixing.py) around every LUMIC call.
"""

import gc
import json
import logging
import time
import traceback

import numpy as np

logger = logging.getLogger("unmixing.appose.region")


def run_unmix(pixels, spectra, normalization, options=None):
    """Unmix an (N, C) pixel matrix against (K, C) references; returns a result dict.

    options: solver_options() of init_unmixing.py; None = LUMIC's NNLS.
    """
    from lumic import normalize_components, positive_least_squares

    do_norm = False if normalization in (None, "", "none") else normalization
    basis = normalize_components(np.asarray(spectra, dtype=float), do_norm=do_norm)
    # As in unmix_tile.py: a pixel with a NaN or Inf channel is not fit and counts as NaN.
    nonfinite = ~np.isfinite(pixels).all(axis=1)
    abundance = np.full((pixels.shape[0], basis.shape[0]), np.nan)
    solver = None
    rl_info = None
    if (~nonfinite).any():
        if options is not None and options["method"] == "rl":
            abundance[~nonfinite], solver, rl_info = solve_rl(
                pixels[~nonfinite],
                basis,
                options["iterations"],
                options["tolerance"],
            )
        else:
            abundance[~nonfinite] = positive_least_squares(
                pixels[~nonfinite], basis, do_norm=False
            )
            solver = "LUMIC positive_least_squares"
    nan_rows = np.isnan(abundance).any(axis=1)
    good = ~nan_rows
    recon = abundance[good] @ basis
    denom = float(np.linalg.norm(pixels[good]))
    rel = (
        float(np.linalg.norm(pixels[good] - recon) / denom)
        if denom > 0
        else float("nan")
    )
    mean_ab = (
        np.nanmean(abundance, axis=0) if good.any() else np.full(basis.shape[0], np.nan)
    )
    return {
        "n_pixels": int(pixels.shape[0]),
        "n_channels": int(pixels.shape[1]),
        "mean_abundance": [float(v) for v in mean_ab],
        "nan_pixels": int(nan_rows.sum()),
        "relative_residual": rel,
        "solver": solver,
        "rl": rl_info,
    }


try:
    t0 = time.time()
    img = image.ndarray()
    msk = mask.ndarray()
    values = np.asarray(basis.ndarray(), dtype=float)
    if values.ndim != 2:
        raise ValueError(
            "Reference spectra must be a 2-D table (components x channels); got shape %s"
            % (values.shape,)
        )
    n_channels = img.shape[0]
    if values.shape[1] != n_channels:
        raise ValueError(
            "The reference spectra have %d channels but the image has %d. The references must "
            "be measured with the same detector channels, in the same order, as the image."
            % (values.shape[1], n_channels)
        )
    inside = msk.reshape(-1) != 0
    if not inside.any():
        raise ValueError("The region contains no pixels.")
    pixels = img.reshape(n_channels, -1).T[inside].astype(float)
    options = solver_options(globals())
    with unmix_lock:
        result = run_unmix(pixels, values, normalization, options)
    names = list(names) if names else []
    if len(names) != values.shape[0]:
        names = ["Component %d" % (i + 1) for i in range(values.shape[0])]
    result["names"] = [str(n) for n in names]
    result["lumic_version"] = globals().get("lumic_version", "unknown")
    logger.info(
        "Unmixed %d pixels x %d channels into %d components in %.2f s",
        result["n_pixels"],
        n_channels,
        values.shape[0],
        time.time() - t0,
    )
    task.outputs["result_json"] = json.dumps(result)
except Exception as e:
    logger.error("unmix_region failed: %s\n%s", e, traceback.format_exc())
    task.outputs["result_json"] = json.dumps({"error": str(e)})
finally:
    # Appose's task scope sits in a reference cycle; collect so this task's arrays are freed.
    gc.collect()
