"""Synthetic 32-channel image for the candidate search + MCR-ALS check (M5).

Three LUMIC bundled curves (EBFP2, EGFP, mCherry) sampled by the LSM 980 32-channel
profile. 256 x 256 pixels: the top-left, top-right and bottom-left quadrants hold
one pure component each (abundance 800-1600); the bottom-right quadrant holds
random mixtures. Gaussian noise (sd 2 counts), rounded to uint16, no saturation.
Writes candidates_3c_32ch.ome.tif and refs_truth3.json (the true spectra, LUMIC format).
"""

import numpy as np
import tifffile
from lumic import SpectrumCollection
from lumic.simulation import SpectralDetector, load_offline_emission_spectrum

names = ("EBFP2", "EGFP", "mCherry")
det = SpectralDetector.from_profile("980_32ch")
refs = np.stack([det.sample(*load_offline_emission_spectrum(n)) for n in names])
edges = det.bin_edges
SpectrumCollection(
    refs,
    wavelengths_nm=det.channel_centers,
    detection_bands_nm=np.column_stack((edges[:-1], edges[1:])),
    names=names,
    row_provenance=[{"source": "LUMIC bundled FPbase emission curve"} for _ in names],
    provenance={"detector_profile": det.name},
).save_json("refs_truth3.json")
rng = np.random.default_rng(5)
h = w = 256
ab = np.zeros((h, w, 3))
ab[:128, :128, 0] = rng.uniform(800, 1600, (128, 128))
ab[:128, 128:, 1] = rng.uniform(800, 1600, (128, 128))
ab[128:, :128, 2] = rng.uniform(800, 1600, (128, 128))
ab[128:, 128:] = rng.dirichlet([1, 1, 1], (128, 128)) * rng.uniform(
    600, 1600, (128, 128, 1)
)
img = (ab.reshape(-1, 3) @ refs).T.reshape(32, h, w)
img += rng.normal(0, 2.0, img.shape)
img = np.clip(np.round(img), 0, None)
print("image max", img.max())
assert img.max() < 60000
tifffile.imwrite(
    "candidates_3c_32ch.ome.tif",
    img.astype(np.uint16),
    ome=True,
    photometric="minisblack",
    tile=(128, 128),
    metadata={
        "axes": "CYX",
        "Channel": {"Name": [f"{c:.0f} nm" for c in det.channel_centers]},
        "PhysicalSizeX": 0.2,
        "PhysicalSizeY": 0.2,
    },
)
