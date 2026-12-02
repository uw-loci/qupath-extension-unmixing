"""Three small spectral images and a reference set for the data-check harness.

    a_32ch_ome.ome.tif    32 channels; OME EmissionWavelength set (wavelengths read from OME)
    b_32ch_names.ome.tif  32 channels; wavelengths only in the channel names ("415 nm")
    c_31ch.ome.tif        31 channels (the last detector channel dropped): rule E3
    refs_egfp_mcherry.json  EGFP + mCherry on LUMIC's 980_32ch detector, written by LUMIC

Run with a Python that has LUMIC 0.1.0, in the output folder:
    <env python> harness/make_preflight_images.py <out_dir>
"""

import pathlib
import sys

import numpy as np
import tifffile
from lumic import SpectrumCollection
from lumic.simulation import SpectralDetector, load_offline_emission_spectrum

out = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else ".")
out.mkdir(parents=True, exist_ok=True)
det = SpectralDetector.from_profile("980_32ch")
names = ("EGFP", "mCherry")
refs = np.stack([det.sample(*load_offline_emission_spectrum(n)) for n in names])
edges = det.bin_edges
SpectrumCollection(
    refs,
    wavelengths_nm=det.channel_centers,
    detection_bands_nm=np.column_stack((edges[:-1], edges[1:])),
    names=names,
).save_json(out / "refs_egfp_mcherry.json")

h, w = 64, 96
ab = np.zeros((h, w, 2))
ab[:, : w // 2] = (1000, 0)
ab[:, w // 2 :] = (300, 900)
img = np.round((ab.reshape(-1, 2) @ refs).T.reshape(32, h, w)).astype(np.uint16)
centers = [float(c) for c in det.channel_centers]
channel_names = [f"{c:.0f} nm" for c in centers]


def write(name, data, extra_channel=None):
    channel = {"Name": channel_names[: data.shape[0]]}
    if extra_channel:
        channel.update(extra_channel)
    tifffile.imwrite(
        out / name,
        data,
        ome=True,
        photometric="minisblack",
        metadata={
            "axes": "CYX",
            "Channel": channel,
            "PhysicalSizeX": 0.2,
            "PhysicalSizeY": 0.2,
        },
    )


write(
    "a_32ch_ome.ome.tif",
    img,
    {"EmissionWavelength": centers, "EmissionWavelengthUnit": ["nm"] * 32},
)
write("b_32ch_names.ome.tif", img)
write("c_31ch.ome.tif", img[:31])
print("wrote 3 images and refs_egfp_mcherry.json to", out)
