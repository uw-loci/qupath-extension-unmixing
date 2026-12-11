"""
Appose task: find candidate spectra in sampled pixels, or refine spectra with MCR-ALS.

mode "candidates": LUMIC essential_spectral_pixels (convex hull of an SVD
projection with npc dimensions) then unique_profiles picks the k most distinct.
The hull cannot be interrupted; Java cancels by restarting this process.
mode "refine": LUMIC mcr_als from the k starting spectra in `start`.

Inputs (Appose injects them as Python variables):
    pixels      : NDArray float32 (N, C), N <= MAX_CANDIDATE_PIXELS
    mode        : "candidates" | "refine"
    k           : number of components
    npc         : search dimensions, 2..MAX_NPC (candidates)
    f           : noise allowance in percent (candidates)
    start       : NDArray float64 (k, C) (refine)
    mcr_iters   : maximum MCR-ALS iterations (refine)
    tol_percent : stop when an update improves the fit by no more than this (refine)
    norm        : "L1" | "L2" | "none" (refine)

Outputs (task.outputs):
    result_json : JSON string
        candidates: {"candidates_found": int, "profiles": [[C]] (k raw pixel spectra),
                     "pixels_used": int}
        refine:     {"spectra": [[C]], "r_history": [...], "stop_reason": str,
                     "iterations": int, "best_iteration": int, "best_relative_l2": float,
                     "mean_abundance": [k]}
      or {"error": "..."}
"""

import json
import logging
import traceback

import numpy as np

logger = logging.getLogger("unmixing.appose.candidates")


def usable_pixels(arr):
    """float64 copy without rows whose channel sum is not positive (no usable SVD coordinate)."""
    x = np.asarray(arr, dtype=np.float64)
    return x[x.sum(axis=1) > 0]


try:
    from lumic import essential_spectral_pixels, mcr_als, unique_profiles

    data = pixels.ndarray()
    if data.shape[0] > MAX_CANDIDATE_PIXELS:
        raise ValueError(
            "%d pixels were sampled; the limit is %d. Sample fewer pixels."
            % (data.shape[0], MAX_CANDIDATE_PIXELS)
        )
    x = usable_pixels(data)
    if x.shape[0] < 2:
        raise ValueError("The sampled pixels hold no signal.")
    k = int(k)
    if mode == "candidates":
        npc = int(npc)
        if npc < 2 or npc > MAX_NPC:
            raise ValueError(
                "Candidate search dimensions must be from 2 to at most %d (got %d)."
                % (MAX_NPC, npc)
            )
        task.update("Searching for candidate spectra")
        from scipy.spatial import QhullError

        try:
            with unmix_lock:
                # LUMIC's hull uses a randomized SVD drawn from numpy's global
                # generator: fix it so the same pixels give the same candidates.
                state = np.random.get_state()
                np.random.seed(0)
                try:
                    candidates, _ = essential_spectral_pixels(x, npc=npc)
                finally:
                    np.random.set_state(state)
        except QhullError as e:
            logger.warning("Convex hull failed: %s", str(e).splitlines()[0])
            raise ValueError(
                "The sampled pixels vary in fewer than %d independent directions, so the "
                "candidate search cannot build its hull (%s). Lower the candidate search "
                "dimensions (now %d), or sample a region with more distinct spectra."
                % (npc, str(e).splitlines()[0][:80], npc)
            ) from None
        if candidates.shape[0] < k:
            raise ValueError(
                "Found only %d candidate spectra, fewer than the %d components asked for. "
                "Ask for fewer components or raise the search dimensions."
                % (candidates.shape[0], k)
            )
        with unmix_lock:
            _, chosen = unique_profiles(candidates.T, k, float(f))
        result = {
            "candidates_found": int(candidates.shape[0]),
            "profiles": [[float(v) for v in candidates[i]] for i in chosen],
            "pixels_used": int(x.shape[0]),
        }
    elif mode == "refine":
        s0 = np.array(start.ndarray(), dtype=np.float64)
        iters = int(mcr_iters)
        do_norm = False if norm in (None, "", "none") else norm
        task.update("MCR-ALS", current=0, maximum=iters)

        def progress(i):
            task.update("MCR-ALS", current=int(i), maximum=iters)

        with unmix_lock:
            c, s, r, diag = mcr_als(
                x,
                s0,
                iters,
                do_norm,
                tol_percent=float(tol_percent) if tol_percent else None,
                return_diagnostics=True,
                iteration_callback=progress,
                solver=solver_for(k),
            )
        result = {
            "spectra": [[float(v) for v in row] for row in s],
            "r_history": [float(v) for v in r],
            "stop_reason": diag.stop_reason,
            "iterations": int(diag.iterations_completed),
            "best_iteration": int(diag.best_iteration),
            "best_relative_l2": float(diag.best_relative_l2),
            "mean_abundance": [float(v) for v in c.mean(axis=0)],
        }
    else:
        raise ValueError("Unknown mode %r" % (mode,))
    task.outputs["result_json"] = json.dumps(result)
except Exception as e:
    logger.error("candidate_spectra failed: %s\n%s", e, traceback.format_exc())
    task.outputs["result_json"] = json.dumps({"error": str(e)})
