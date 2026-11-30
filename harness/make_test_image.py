"""Synthetic 32-channel spectral image with known EGFP / mCherry abundances.

Spectra: LUMIC's bundled FPbase emission curves sampled by its ZEISS LSM 980
32-channel detector profile. Three vertical bands, each of known abundance:
  x   0- 99  EGFP 1000, mCherry 0
  x 100-199  EGFP 0,    mCherry 2000
  x 200-299  EGFP 600,  mCherry 900
Pixel = abundances @ references, rounded to uint16; no noise. Peak value is
kept well under 65535 (no saturation).
"""
import json
import numpy as np
import tifffile
from lumic import SpectrumCollection
from lumic.simulation import SpectralDetector, load_offline_emission_spectrum

names = ("EGFP", "mCherry")
det = SpectralDetector.from_profile("980_32ch")
refs = np.stack([det.sample(*load_offline_emission_spectrum(n)) for n in names])
edges = det.bin_edges
SpectrumCollection(refs, wavelengths_nm=det.channel_centers,
                   detection_bands_nm=np.column_stack((edges[:-1], edges[1:])), names=names,
                   row_provenance=[{"source": "LUMIC bundled FPbase emission curve"} for _ in names],
                   provenance={"detector_profile": det.name}).save_json("refs_egfp_mcherry.json")
h, w = 120, 300
ab = np.zeros((h, w, 2))
ab[:, 0:100] = (1000, 0)
ab[:, 100:200] = (0, 2000)
ab[:, 200:300] = (600, 900)
img = (ab.reshape(-1, 2) @ refs).T.reshape(32, h, w)
print("ref max per component", refs.max(axis=1), "image max", img.max())
assert img.max() < 60000
img16 = np.round(img).astype(np.uint16)
tifffile.imwrite("spectral_egfp_mcherry_32ch.ome.tif", img16, ome=True, photometric="minisblack",
                 metadata={"axes": "CYX", "Channel": {"Name": [f"{c:.0f} nm" for c in det.channel_centers]},
                           "PhysicalSizeX": 0.2, "PhysicalSizeY": 0.2})
truth = {"bands": [{"x": [0, 100], "EGFP": 1000, "mCherry": 0},
                   {"x": [100, 200], "EGFP": 0, "mCherry": 2000},
                   {"x": [200, 300], "EGFP": 600, "mCherry": 900}],
         "note": "pixels rounded to uint16, so recovery is to about 0.1 %"}
json.dump(truth, open("ground_truth.json", "w"), indent=1)
