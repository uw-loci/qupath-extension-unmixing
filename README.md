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

**Extensions > Spectral Unmixing > Unmix images...** unmixes the image that is open, or the project
images you tick (**Unmix: Project images**, with a name filter and Select all / none).

1. Open a multichannel image with one channel per detector band (for example a ZEISS
   lambda stack exported to OME-TIFF).
2. Choose a reference set: a LUMIC `SpectrumCollection` JSON, made in Python with
   `SpectrumCollection.save_json(...)` (see LUMIC's
   [Load spectra](https://cci-gu-sweden.github.io/lumic/backend/load-spectra/) page).
   Sets saved in `<project>/unmixing/references/` are listed; **Browse...** opens any other.
   The set must have the same detector channels, in the same order, as the image.
3. Choose how the references are normalized before the fit. The default, **L1**, makes an
   abundance "that component's signal summed over all channels", comparable between
   components; **L2** and **None** are LUMIC's other `normalize_components` choices.
4. Choose the region (the whole image; only the pixels inside the selected annotations, with
   everything else 0; or, for project images, inside the annotations of a chosen class) and the
   output:
   - **New image with abundance channels**: a new project image, named
     `<image> [unmixed: <reference set>]` by default, with one 32-bit channel per component
     and a `Residual` channel (root mean square over channels of what the references leave
     unexplained, in the image's intensity units). The image's annotations are copied to it.
     Running again with the same reference set updates that image; the earlier file stays on
     disk.
   - **Mean abundances as annotation measurements**: no new image; each selected annotation
     gets `LUMIC: <component> mean abundance`, `LUMIC: Relative residual`
     (`‖X − A·S‖ / ‖X‖` over the region), `LUMIC: Unmixed pixels` and
     `LUMIC: Unresolved pixels`. An annotation is read in one piece, so one above 2^28 values
     (pixels x channels; about 2,900 x 2,900 pixels at 32 channels) is refused.

The dialog checks the images against the reference set as you change settings (channel
count, wavelengths, pixel size, saturation on a sample of about 1-4 million pixels, free disk
space). A refused image is skipped with the reason and the others still run; warnings must be
acknowledged first. Images that are themselves unmixed outputs are never unmixed again.
**Create script...** shows a script that repeats the settings on the chosen images (save it in
`<project>/unmixing/scripts/` or open it in the Script Editor); run it once with Run. Each
unmixed image also gets a step in its Workflow history that repeats the unmixing. LUMIC's `positive_least_squares` (nonnegative least
squares) unmixes the image in 512 x 512 tiles, using one or more Python processes
(**Advanced**), and the result is written as a pyramidal OME-TIFF in
`<project>/unmixing/images/`. **Cancel run** in the progress window stops it and removes the
partial files.

Every run gets a folder `<project>/unmixing/runs/<run ID>/` with `run.json` and `run.txt`
(settings, software versions, the data check, pixel counts), `run.log`, a copy of the
reference set, and `rerun.groovy`, which repeats the run from the Script editor or headless.
`<project>/unmixing/runs/index.tsv` lists every run.

From a script:

```groovy
import qupath.ext.unmixing.scripting.UnmixingScripts
println UnmixingScripts.check(getProject(), null, 'my_refs.json').toText()
println UnmixingScripts.unmixImage(getCurrentImageData(), 'my_refs.json', [normalization: 'L1'])
println UnmixingScripts.unmixProject(getProject(), null, 'my_refs.json', [region: 'annotations', regionClass: 'Tumor'])
println UnmixingScripts.unmixAnnotation(getCurrentImageData(), getSelectedObject(), 'my_refs.json', [:])
```

Option keys (unknown keys are an error): `normalization` (`L1`, `L2`, `none`), `residual`
(`rms`, `relative`, `none`), `nanPolicy` (`zero`, `nan`), `planes` (`all`, `current` with
`z`, `t`), `region` (`image`, `annotations`: the selected area annotations, or with
`regionClass` every area annotation of that class), `output`
(`image`, `measurements`), `name` (`{image}`, `{refs}`, `{date}` are filled in),
`copyAnnotations`, `existing` (`update`, `add`), `workers` (0 = the preference),
`failOnWarnings`.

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

- Building reference spectra in QuPath: from annotations drawn on single-label
  regions, and from LUMIC's bundled FPbase spectra for a chosen detector profile.
- Finding candidate spectra in the image (`essential_spectral_pixels`,
  `unique_profiles`, `spectral_uniqueness_map`) and refining them with MCR-ALS.
- Batch runs over a project (with a generated script), and a workflow step.

## License

Apache License 2.0 (see [`LICENSE`](LICENSE)). LUMIC is a separate project under the
MIT license; it is installed from PyPI at runtime, not copied into this repository.
