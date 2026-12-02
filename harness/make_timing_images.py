"""Large 32-channel test images and reference sets for the M3 timing table and cancel test.

Usage: python make_timing_images.py <out_dir> [size]   (size default 4096)

Writes, for K = 4 and K = 8:
  timing_k<K>_<size>.ome.tif   size x size x 32 channels, uint16, tiled 512 (OME-TIFF)
  refs_k<K>.json               the K reference spectra (LUMIC SpectrumCollection)
Spectra: LUMIC's four bundled FPbase curves (EBFP2, EGFP, mCherry, mNeptune) on its ZEISS LSM
980 32-channel profile; K = 8 adds four overlapping Gaussian emitters. Abundances are sparse
and gamma distributed (seeded), no noise; the peak stays below the uint16 maximum.
"""

import sys
from pathlib import Path

import numpy as np
import tifffile
from lumic import SpectrumCollection
from lumic.simulation import SpectralDetector, load_offline_emission_spectrum

out = Path(sys.argv[1])
size = int(sys.argv[2]) if len(sys.argv) > 2 else 4096
out.mkdir(parents=True, exist_ok=True)

det = SpectralDetector.from_profile("980_32ch")
centers = np.asarray(det.channel_centers, dtype=float)
edges = det.bin_edges
bands = np.column_stack((edges[:-1], edges[1:]))
curves = ["EBFP2", "EGFP", "mCherry", "mNeptune"]
base = [det.sample(*load_offline_emission_spectrum(n)) for n in curves]
gauss = []
for mu, sd in ((470, 25), (540, 30), (600, 20), (650, 35)):
    g = np.exp(-0.5 * ((centers - mu) / sd) ** 2)
    gauss.append(g / g.max() * np.max(base[1]))

for k in (4, 8):
    refs = np.stack(base + gauss[: k - 4]) if k > 4 else np.stack(base)
    names = curves + ["Gauss%d" % (i + 1) for i in range(k - 4)]
    SpectrumCollection(
        refs,
        wavelengths_nm=centers,
        detection_bands_nm=bands,
        names=names[:k],
        row_provenance=[{"source": "timing harness"} for _ in range(k)],
        provenance={"detector_profile": det.name},
    ).save_json(out / ("refs_k%d.json" % k))
    rng = np.random.default_rng(k)
    path = out / ("timing_k%d_%d.ome.tif" % (k, size))
    # Each abundance is clipped at cap, so no pixel can exceed 30000 counts.
    cap = 30000.0 / refs.sum(axis=0).max()
    scale = cap / 3.0
    with tifffile.TiffWriter(path, bigtiff=True) as tif:
        rows = []
        for y0 in range(0, size, 512):
            h = min(512, size - y0)
            ab = np.minimum(rng.gamma(1.0, scale, size=(h, size, k)), cap)
            ab[rng.random((h, size, k)) < 0.5] = 0  # sparse
            rows.append(np.round(ab.reshape(-1, k) @ refs).T.reshape(32, h, size))
        img = np.concatenate(rows, axis=1)
        assert img.max() < 65535, img.max()
        tif.write(
            img.astype(np.uint16),
            tile=(512, 512),
            photometric="minisblack",
            metadata={
                "axes": "CYX",
                "Channel": {"Name": ["%.0f nm" % c for c in centers]},
                "PhysicalSizeX": 0.2,
                "PhysicalSizeY": 0.2,
            },
        )
    print(path, img.shape, "max", int(img.max()))
