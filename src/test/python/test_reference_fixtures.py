"""LUMIC's own load_json against the reference fixtures the Java reader is tested on.

fixtures.json says which files are valid; ReferenceSetTest asserts the Java
reader agrees file by file, and this test asserts LUMIC does. Together they
keep the Java reader and LUMIC accepting the same files.
"""

import json
import pathlib

import pytest

pytest.importorskip("lumic")
from lumic import SpectrumCollection  # noqa: E402

FIXTURES = (
    pathlib.Path(__file__).resolve().parents[1]
    / "resources/qupath/ext/unmixing/spectra"
)
MANIFEST = json.loads((FIXTURES / "fixtures.json").read_text(encoding="utf-8"))


@pytest.mark.parametrize("entry", MANIFEST, ids=[e["file"] for e in MANIFEST])
def test_lumic_agrees_with_the_manifest(entry):
    path = FIXTURES / entry["file"]
    if entry["valid"]:
        SpectrumCollection.load_json(path)
    else:
        with pytest.raises(ValueError):
            SpectrumCollection.load_json(path)
