"""
Appose task: the shuffled re-mix score, a per-component ranking of how well the
references and the solver separate each component on this image.

Steps, on a sample of the image's pixels:
  1. unmix the pixels (the run's solver, solve_for_run() from
     init_unmixing.py, and its normalization);
  2. shuffle each component's abundances across the pixels, independently, so
     every component keeps its own distribution but no longer sits where the
     others sit;
  3. mix the shuffled abundances through the references and add Gaussian noise
     whose standard deviation, per channel, is the RMS residual of step 1 in
     that channel;
  4. unmix again and take, per component, the Pearson r between the shuffled
     abundances and the recovered ones.
A component the solver confuses with others scores lower. The score is
optimistic (the references are exactly right by construction and the noise is
only the fit's residual), so it ranks components; it does not predict their
accuracy. Without the shuffle every component scores about 1, so the shuffle
is the point.

Inputs (Appose injects them as Python variables):
    pixels        : NDArray float64 (N, C), sampled pixels in image order
    basis         : NDArray float64 (K, C), reference spectra as stored (raw)
    normalization : "none" | "L1" | "L2" (LUMIC normalize_components)
    seed          : int, for the shuffle and the noise
    solver_method, rl_iterations, rl_tolerance : optional, the run's solver
                    (as in unmix_tile.py; default NNLS)

Outputs (task.outputs):
    result_json : JSON string
        {"scores": [K float or null], "nonzero_fraction": [K float],
         "n_pixels": int, "noise_sd": [C float], "seed": int, "solver": str,
         "seconds": float}
      or {"error": "..."}. A score is null when the component is 0 in every
      sampled pixel (or constant), so r is undefined.

Holds unmix_lock around every solve. Ends with gc.collect(), which frees this
task's arrays (Appose's task scope sits in a reference cycle).
"""

import gc
import json
import logging
import time
import traceback

import numpy as np

task.update(message="remix_score started")

logger = logging.getLogger("unmixing.appose.remix")


def pearson(a, b):
    """Pearson r, or None when either side is constant."""
    sa = a.std()
    sb = b.std()
    if not (sa > 0 and sb > 0):
        return None
    return float(np.mean((a - a.mean()) * (b - b.mean())) / (sa * sb))


def remix_score(x, spectra, normalization, seed, solve):
    """Shuffled re-mix score of (N, C) pixels against (K, C) references.

    solve(pixels, components) -> (N, K) abundances.
    """
    from lumic import normalize_components

    do_norm = False if normalization in (None, "", "none") else normalization
    components = normalize_components(
        np.asarray(spectra, dtype=np.float64), do_norm=do_norm
    )
    keep = np.isfinite(x).all(axis=1) & (x != 0).any(axis=1)
    x = x[keep]
    k = components.shape[0]
    if x.shape[0] < 2:
        raise ValueError("The pixel sample has fewer than two pixels with signal.")
    a = solve(x, components)
    good = np.isfinite(a).all(axis=1)
    x, a = x[good], a[good]
    noise_sd = np.sqrt(np.mean(np.square(x - a @ components), axis=0))
    rng = np.random.default_rng(int(seed))
    shuffled = np.column_stack([rng.permutation(a[:, j]) for j in range(k)])
    remixed = shuffled @ components + rng.normal(size=x.shape) * noise_sd
    recovered = solve(remixed, components)
    ok = np.isfinite(recovered).all(axis=1)
    scores = [pearson(shuffled[ok, j], recovered[ok, j]) for j in range(k)]
    return {
        "scores": scores,
        "nonzero_fraction": [float(v) for v in (a > 0).mean(axis=0)],
        "n_pixels": int(x.shape[0]),
        "noise_sd": [float(v) for v in noise_sd],
        "seed": int(seed),
    }


try:
    t0 = time.time()
    sample = np.asarray(pixels.ndarray(), dtype=np.float64)
    refs = np.asarray(basis.ndarray(), dtype=np.float64)
    if sample.ndim != 2 or refs.ndim != 2 or refs.shape[1] != sample.shape[1]:
        raise ValueError(
            "The reference spectra have %d channels but the pixel sample has %d."
            % (refs.shape[-1], sample.shape[-1])
        )
    solvers = []
    options = solver_options(globals())

    def run_solve(p, components):
        with unmix_lock:
            abundance, _, solver, _, _ = solve_for_run(p, components, options)
        solvers.append(solver)
        return abundance

    result = remix_score(sample, refs, normalization, seed, run_solve)
    result["solver"] = solvers[0] if solvers else None
    result["seconds"] = time.time() - t0
    logger.info(
        "Re-mix score on %d pixels x %d components in %.2f s",
        result["n_pixels"],
        refs.shape[0],
        result["seconds"],
    )
    task.outputs["result_json"] = json.dumps(result)
except Exception as e:
    logger.error("remix_score failed: %s\n%s", e, traceback.format_exc())
    task.outputs["result_json"] = json.dumps({"error": str(e)})
finally:
    # Appose's task scope sits in a reference cycle; collect so this task's arrays are freed.
    gc.collect()
