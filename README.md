# QuPath Extension: Spectral Unmixing (LUMIC)

Linear spectral unmixing of multichannel fluorescence images inside QuPath.

**All of the unmixing is done by [LUMIC](https://github.com/CCI-GU-Sweden/lumic)
(Linear Unmixing for Microscopy)**, an open-source Python toolbox developed at the
Centre for Cellular Imaging (CCI),
University of Gothenburg, by Rafael Camacho, Ketan Gupta, Raffaele Vitale and
contributors. This extension is a thin bridge: it reads pixels and annotations from
QuPath, hands them to LUMIC in a private Python environment (through
[Appose](https://github.com/apposed/appose)), and writes LUMIC's results back as
QuPath measurements. It exists because of the LUMIC team's work and their
announcement of LUMIC 0.1.0 on the image.sc forum; please credit them, not us, for
the method.

> **Status: early scaffold (0.1.0-SNAPSHOT), not released.** One command works end to
> end (unmix a selected annotation with known reference spectra). Everything else
> LUMIC can do is listed under [Planned](#planned). It is not in an extension catalog
> yet.

## Credit and citation

If you use this extension in published work, **cite LUMIC**. The LUMIC team asks for
the Zenodo record of the version you used; this extension installs LUMIC 0.1.0:

> Gupta K, Vitale R, Camacho R. *Lumic: Linear Unmixing for Microscopy*, version 0.1.0.
> Zenodo, 2026. https://doi.org/10.5281/zenodo.24505172

- LUMIC source: https://github.com/CCI-GU-Sweden/lumic (MIT license)
- LUMIC documentation, tutorials and examples: https://cci-gu-sweden.github.io/lumic/
- napari plugin by the same team: [`napari-lumic-cci`](https://pypi.org/project/napari-lumic-cci/)
- Example data used in LUMIC's tutorials: BioImage Archive
  [S-BIAD4448](https://www.ebi.ac.uk/biostudies/bioimages/studies/S-BIAD4448)
- LUMIC contributors (from its README): Noemi Bosio, Rafael Camacho, Julia
  Fernandez-Rodriguez, Ketan Gupta, Simon Leclerc, Raffaele Vitale. LUMIC acknowledges
  Raffaele Vitale (University of Lille) for the MATLAB implementation behind parts of
  its backend.

The same text is in QuPath under **Extensions > Spectral Unmixing > About LUMIC and
how to cite it...**. [`NOTICE`](NOTICE) lists the third-party software the extension
installs and their licenses.

## What it does today

**Extensions > Spectral Unmixing > Unmix selected annotation...**

1. Open a multichannel image with one channel per detector band (for example a ZEISS
   lambda stack exported to OME-TIFF), and select one area annotation.
2. Choose a reference-spectra file: a LUMIC `SpectrumCollection` JSON, made in Python
   with `SpectrumCollection.save_json(...)` (see LUMIC's
   [Load spectra](https://cci-gu-sweden.github.io/lumic/backend/load-spectra/) page).
   It must have the same detector channels, in the same order, as the image.
3. Choose how the reference spectra are normalized before the fit (`none`, `L1`,
   `L2`; LUMIC's `normalize_components`).

LUMIC's `positive_least_squares` (nonnegative least squares) unmixes every pixel
inside the annotation at full resolution, and these measurements are added to the
annotation:

| Measurement | Meaning |
|---|---|
| `LUMIC: <component> mean abundance` | Mean abundance of that component over the annotation's pixels, on the scale of the (normalized) reference spectra |
| `LUMIC: Relative residual` | `‖X − A·S‖ / ‖X‖` over the region: 0 means the references explain the pixels exactly |
| `LUMIC: Unmixed pixels` | Pixels inside the annotation |
| `LUMIC: Unresolved pixels` | Pixels LUMIC's solver could not fit (NaN abundance) |

The region is read in one piece, so an annotation above 2^28 values (pixels x
channels, 1 GiB as 32-bit floats) is refused; for a 32-channel image that is about
2,900 x 2,900 pixels.

From a script:

```groovy
import qupath.ext.unmixing.analysis.UnmixAnnotationCommand
def r = UnmixAnnotationCommand.unmixAndMeasure(getCurrentImageData(), getSelectedObject(),
        new File('/path/to/references.json'), 'none')
println r.measurements()
```

## Installation

Not released yet. To try it, build the jar (below) and drop
`build/libs/qupath-extension-unmixing-<version>-all.jar` into QuPath's extensions
folder, then restart QuPath.

The first unmix (or **Set up Python environment...**) downloads Python 3.12, LUMIC 0.1.0
and its dependencies into a private environment (default `~/.local/share/appose/qupath-unmixing`;
change it under **Edit > Preferences > Spectral Unmixing**). It is about 700 MB (663 MB
measured on Linux) and takes several minutes once. The environment is installed from a lockfile, so every user gets the same
tested versions.

Requirements: QuPath 0.7, on Windows (x64), Linux (x64) or macOS on Apple silicon.
**Intel Macs are not supported**: LUMIC depends on `pylibCZIrw`, which publishes no
Intel-Mac build.

## Building

```bash
./gradlew build shadowJar
```

`check` also runs the task-script tests in `src/test/python` when it can find a
Python with LUMIC; pass one with `-PlumicPython=/path/to/python` (for example the
environment the extension built: `~/.local/share/appose/qupath-unmixing/.pixi/envs/default/bin/python`
plus `pytest`). Without it the Python tests are skipped with a message.

## Planned

In rough order; all of it is LUMIC functionality this extension does not expose yet:

- Abundance maps as image channels (a per-pixel result, not only the region mean),
  plus reconstruction and residual images.
- Building reference spectra in QuPath: from annotations drawn on single-label
  regions, and from LUMIC's bundled FPbase spectra for a chosen detector profile.
- Finding candidate spectra in the image (`essential_spectral_pixels`,
  `unique_profiles`, `spectral_uniqueness_map`) and refining them with MCR-ALS.
- Tiled processing of whole images and batch runs over a project.
- A workflow step so a run can be replayed as a script.

## License

Apache License 2.0 (see [`LICENSE`](LICENSE)). LUMIC is a separate project under the
MIT license; it is installed from PyPI at runtime, not copied into this repository.
