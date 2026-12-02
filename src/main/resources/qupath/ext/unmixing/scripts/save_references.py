"""
Appose task: write a reference set with LUMIC's own writer.

LUMIC's SpectrumCollection.save_json is the only writer of reference files, so
the file is exactly LUMIC's format; it is loaded back with load_json before the
task reports success.

Inputs (Appose injects them as Python variables):
    values              : NDArray float64 (K, C), raw reference values
    names               : list of K str
    wavelengths_nm      : list of C float, or None
    bands_nm            : list of C [lower, upper], or None
    row_provenance_json : JSON list of K objects
    provenance_json     : JSON object
    path                : file to write (Java writes to a temporary name and moves it)

Outputs (task.outputs):
    result_json : JSON string {"path": str, "sha256": str} or {"error": "..."}
"""

import hashlib
import json
import logging
import pathlib
import traceback

import numpy as np

logger = logging.getLogger("unmixing.appose.save_references")

try:
    from lumic import SpectrumCollection

    target = pathlib.Path(path)
    with unmix_lock:
        collection = SpectrumCollection(
            np.array(values.ndarray(), dtype=np.float64, copy=True),
            wavelengths_nm=None if wavelengths_nm is None else list(wavelengths_nm),
            detection_bands_nm=(
                None if bands_nm is None else [list(b) for b in bands_nm]
            ),
            names=[str(n) for n in names],
            row_provenance=json.loads(row_provenance_json),
            provenance=json.loads(provenance_json),
        )
        collection.save_json(target)
        SpectrumCollection.load_json(target)
    digest = hashlib.sha256(target.read_bytes()).hexdigest()
    task.outputs["result_json"] = json.dumps({"path": str(target), "sha256": digest})
except Exception as e:
    logger.error("save_references failed: %s\n%s", e, traceback.format_exc())
    task.outputs["result_json"] = json.dumps({"error": str(e)})
