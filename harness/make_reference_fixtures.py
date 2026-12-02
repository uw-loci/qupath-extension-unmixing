"""Writes the reference-set test fixtures read by ReferenceSetTest and test_reference_fixtures.py.

Valid files are written by LUMIC's own SpectrumCollection.save_json, so the Java
reader is tested against the real format. Invalid files are written by hand.
For each valid file an <name>.expected.json holds every value as float.hex()
(read back bit for bit in Java with Double.parseDouble) and the file's SHA-256.

Run with a Python that has LUMIC 0.1.0:
    <env python> harness/make_reference_fixtures.py
"""

import hashlib
import json
import pathlib

import numpy as np
from lumic import SpectrumCollection
from lumic.simulation import SpectralDetector, load_offline_emission_spectrum

OUT = (
    pathlib.Path(__file__).resolve().parents[1]
    / "src/test/resources/qupath/ext/unmixing/spectra"
)


def write_valid(name, collection):
    path = OUT / name
    collection.save_json(path)
    expected = {
        "names": list(collection.names),
        "values_hex": [[float(v).hex() for v in row] for row in collection.values],
        "wavelengths_hex": (
            None
            if collection.wavelengths_nm is None
            else [float(v).hex() for v in collection.wavelengths_nm]
        ),
        "bands_hex": (
            None
            if collection.detection_bands_nm is None
            else [[float(v).hex() for v in b] for b in collection.detection_bands_nm]
        ),
        "sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
    }
    (OUT / (path.stem + ".expected.json")).write_text(
        json.dumps(expected, indent=1) + "\n", encoding="utf-8"
    )
    return {"file": name, "valid": True}


def write_invalid(name, text, why):
    (OUT / name).write_text(text, encoding="utf-8")
    return {"file": name, "valid": False, "why": why}


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    manifest = []

    det = SpectralDetector.from_profile("980_32ch")
    names = ("EGFP", "mCherry")
    refs = np.stack([det.sample(*load_offline_emission_spectrum(n)) for n in names])
    edges = det.bin_edges
    manifest.append(
        write_valid(
            "egfp_mcherry_980_32ch.json",
            SpectrumCollection(
                refs,
                wavelengths_nm=det.channel_centers,
                detection_bands_nm=np.column_stack((edges[:-1], edges[1:])),
                names=names,
                row_provenance=[{"source": "lumic_bundled"} for _ in names],
                provenance={
                    "created_by": "fixture",
                    "method": "library",
                    "detector": {"kind": "profile", "name": "980_32ch"},
                    "image": {
                        "channel_names": [f"{c:.0f} nm" for c in det.channel_centers],
                        "pixel_type": "UINT16",
                        "pixel_size_um": 0.2,
                    },
                },
            ),
        )
    )

    # Non-ASCII names, one null name, no wavelengths, integer dtype.
    manifest.append(
        write_valid(
            "nonascii_null_wavelengths.json",
            SpectrumCollection(
                np.array([[1, 5, 2], [0, 3, 9], [4, 4, 4]], dtype=np.int64),
                names=[
                    "Gr" + chr(0xFC) + "n " + chr(0xB5) + "-dye",
                    None,
                    chr(0x7D30) + chr(0x80DE),
                ],
            ),
        )
    )

    rng = np.random.default_rng(7)
    manifest.append(
        write_valid(
            "zero_row.json",
            SpectrumCollection(
                np.vstack([rng.uniform(0.1, 1, 4), np.zeros(4)]),
                wavelengths_nm=[500.0, 520.0, 540.0, 560.0],
                names=["A", "Empty"],
            ),
        )
    )
    manifest.append(
        write_valid(
            "more_components_than_channels.json",
            SpectrumCollection(rng.uniform(0.1, 1, (3, 2)), names=["A", "B", "C"]),
        )
    )

    good = json.loads((OUT / "zero_row.json").read_text(encoding="utf-8"))

    def variant(**changes):
        d = dict(good)
        d.update(changes)
        return json.dumps(d, indent=2)

    manifest.append(
        write_invalid(
            "bad_extra_key.json", variant(note="extra"), "extra top-level key"
        )
    )
    manifest.append(write_invalid("bad_version.json", variant(version=2), "version 2"))
    manifest.append(
        write_invalid(
            "bad_format.json", variant(format="something-else"), "wrong format"
        )
    )
    bad_values = json.dumps(good, indent=2).replace(
        str(good["values"]["data"][0][0]), "1e999", 1
    )
    manifest.append(write_invalid("bad_nonfinite.json", bad_values, "infinite value"))
    rows = [dict(c) for c in good["components"]]
    rows[0] = {"name": "A", "provenance": {"detection_bands_nm": [[1, 2]] * 4}}
    manifest.append(
        write_invalid(
            "bad_row_bands.json", variant(components=rows), "detection bands in a row"
        )
    )
    manifest.append(
        write_invalid(
            "bad_component_count.json",
            variant(components=good["components"][:1]),
            "one component for two rows",
        )
    )
    manifest.append(write_invalid("bad_not_json.json", "{not json", "not JSON"))

    (OUT / "fixtures.json").write_text(
        json.dumps(manifest, indent=1) + "\n", encoding="utf-8"
    )
    print("wrote", len(manifest), "fixtures to", OUT)


if __name__ == "__main__":
    main()
