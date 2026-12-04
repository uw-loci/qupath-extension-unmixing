"""
Appose task: the mean spectrum of the pixels inside one region (one annotation).

Inputs (Appose injects them as Python variables):
    image          : NDArray float32 (C, H, W), the region's bounding box, all channels
    mask           : NDArray uint8 (H, W), nonzero = pixel inside the annotation
    type_max       : float, the pixel type's maximum value; <= 0 when there is none
                     (floating-point images), so nothing counts as saturated
    skip_saturated : bool, leave out pixels with any channel at type_max
    brighter_half  : bool, keep only pixels whose channel sum is at or above the median

Outputs (task.outputs):
    result_json : JSON string
        {"n": int, "mean": [C], "std": [C] (population), "sum": [C], "sum_sq": [C],
         "saturated": int (pixels at type_max inside the region, kept or not),
         "excluded_dim": int}
      or {"error": "..."}

sum and sum_sq let Java pool several annotations of one class exactly.
"""

import gc
import json
import logging
import traceback

import numpy as np

logger = logging.getLogger("unmixing.appose.region_spectrum")

try:
    img = image.ndarray()
    msk = mask.ndarray()
    n_channels = img.shape[0]
    pixels = img.reshape(n_channels, -1).T[msk.reshape(-1) != 0].astype(np.float64)
    if pixels.shape[0] == 0:
        raise ValueError("The region contains no pixels.")
    saturated_rows = (
        (pixels >= float(type_max)).any(axis=1)
        if float(type_max) > 0
        else np.zeros(pixels.shape[0], dtype=bool)
    )
    if skip_saturated:
        pixels = pixels[~saturated_rows]
    excluded_dim = 0
    if brighter_half and pixels.shape[0] > 1:
        totals = pixels.sum(axis=1)
        keep = totals >= np.median(totals)
        excluded_dim = int((~keep).sum())
        pixels = pixels[keep]
    if pixels.shape[0] == 0:
        raise ValueError("Every pixel in the region is saturated.")
    result = {
        "n": int(pixels.shape[0]),
        "mean": [float(v) for v in pixels.mean(axis=0)],
        "std": [float(v) for v in pixels.std(axis=0)],
        "sum": [float(v) for v in pixels.sum(axis=0)],
        "sum_sq": [float(v) for v in np.square(pixels).sum(axis=0)],
        "saturated": int(saturated_rows.sum()),
        "excluded_dim": excluded_dim,
    }
    task.outputs["result_json"] = json.dumps(result)
except Exception as e:
    logger.error("region_spectrum failed: %s\n%s", e, traceback.format_exc())
    task.outputs["result_json"] = json.dumps({"error": str(e)})
finally:
    # Appose's task scope sits in a reference cycle; collect so this task's arrays are freed.
    gc.collect()
