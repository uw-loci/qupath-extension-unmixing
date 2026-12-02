"""
Appose task: sample emission curves through a detector into reference spectra.

Each curve is read with LUMIC's load_offline_emission_spectrum (LUMIC's bundled
FPbase curves when dir is None, else a cached CSV in that folder) and sampled
with SpectralDetector.sample, which integrates the curve inside each channel.

Inputs (Appose injects them as Python variables):
    curves_json   : JSON list of {"key": str, "dir": str or null}
    detector_json : JSON {"profile": "980_32ch"} or {"centers": [C float]}

Outputs (task.outputs):
    result_json : JSON string
        {"values": [[C float] per curve], "centers": [C], "edges": [C + 1],
         "coverage": [float per curve] (share of the curve's area inside the detector),
         "curve_range_nm": [[lo, hi] per curve], "detector_name": str or null}
      or {"error": "..."}

Values are written with repr precision, so Java receives them bit for bit.
"""

import json
import logging
import traceback

import numpy as np

logger = logging.getLogger("unmixing.appose.library_references")

try:
    from lumic.simulation import SpectralDetector, load_offline_emission_spectrum

    spec = json.loads(detector_json)
    if "profile" in spec:
        detector = SpectralDetector.from_profile(spec["profile"])
    else:
        detector = SpectralDetector.from_centers(spec["centers"])
    rows, coverage, ranges = [], [], []
    for curve in json.loads(curves_json):
        try:
            w, i = load_offline_emission_spectrum(
                curve["key"], directory=curve.get("dir")
            )
        except ValueError as e:
            raise ValueError("Curve %s cannot be read: %s" % (curve["key"], e)) from e
        sampled = detector.sample(w, i)
        total = float(np.trapezoid(i, w))
        rows.append([float(v) for v in sampled])
        coverage.append(float(sampled.sum() / total) if total > 0 else 0.0)
        ranges.append([float(w[0]), float(w[-1])])
    result = {
        "values": rows,
        "centers": [float(v) for v in detector.channel_centers],
        "edges": [float(v) for v in detector.bin_edges],
        "coverage": coverage,
        "curve_range_nm": ranges,
        "detector_name": detector.name,
    }
    task.outputs["result_json"] = json.dumps(result)
except Exception as e:
    logger.error("library_references failed: %s\n%s", e, traceback.format_exc())
    task.outputs["result_json"] = json.dumps({"error": str(e)})
