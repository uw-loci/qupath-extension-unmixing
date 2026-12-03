# Changelog

## 0.1.0 (unreleased)

First release. All unmixing, reference refinement and candidate search is done by LUMIC 0.1.0
(Centre for Cellular Imaging, University of Gothenburg; https://doi.org/10.5281/zenodo.24505172).

**Reference spectra** (Extensions > Spectral Unmixing > Reference spectra...)

- From annotations: the mean spectrum of each annotation or each class, optionally skipping
  saturated pixels (on by default) or keeping only the brighter half of each annotation.
- From fluorophore curves: LUMIC's four bundled FPbase curves (EBFP2, EGFP, mCherry, mNeptune),
  your own FPbase-format CSV files, or curves downloaded from FPbase after you confirm (only the
  spectrum ID is sent; curves are cached). Sampled at the image's channel wavelengths, typed
  wavelengths, or LUMIC's idealized ZEISS LSM 980 32-channel profile.
- Find in image: candidate spectra from a pixel sample (search dimensions 2-8, at most 200,000
  pixels), refined with MCR-ALS. Cancel restarts only that search's Python process.
- A chart (as stored or normalized, against wavelength or channel number), a match line against
  the open image, and checks before saving. Every set is written and read back by LUMIC itself.

**Unmix images** (Extensions > Spectral Unmixing > Unmix images...)

- The open image or ticked project images, under one run. Output: a new project image with one
  32-bit abundance channel per component plus a `Residual` channel (root mean square over
  channels, in intensity units), written tile by tile as a pyramidal OME-TIFF, with the source's
  annotations copied; or mean abundances as annotation measurements.
- L1 normalization by default (None and L2 available); region: whole image, selected
  annotations, or annotations of a class; current plane or every plane; several Python processes
  side by side.
- A live data check (Refused / Warning / Note, rules E1-E6, W1-W6, I1-I3): refused images are
  skipped with the reason, warnings need an acknowledgment, unmixed outputs are never unmixed
  again, and saturation is checked on a sample of up to about 4 million pixels.
- Preview: one region of at most 1024 x 1024 pixels unmixed in memory, one panel per component
  plus the residual, shown over the 0.5-99.5 percentile range by default (2-98 % and minimum to
  maximum available) so a few saturated pixels do not hide the rest. Nothing is saved.
- Progress window with Cancel (stops the run and removes partial files).
- Create script: one script that checks and unmixes the same images with the same settings.
  Each unmixing also adds a runnable step to the source image's Workflow history.

**Records and tools**

- A run folder per run under `<project>/unmixing/runs/`: `run.json`, `run.txt`, `run.log`, a
  copy of the reference set, `rerun.groovy`; `runs/index.tsv` lists every run. Records keep the
  data check, the settings, software versions, per-image outcome and a hash of the computed
  pixels, and credit FPbase when downloaded curves were used.
- Run history window: every run of the project, its record, folder, rerun script, and its
  reference set.
- Python console window, Set up Python environment window, About LUMIC and how to cite it.
- Preferences: Python environment location; Python processes (0 = automatic).
- Scripting: `qupath.ext.unmixing.scripting.UnmixingScripts` (`check`, `checkImage`,
  `unmixImage`, `unmixEntry`, `unmixProject`, `unmixAnnotation`, `preview`, `projectScript`,
  `saveProjectScript`, `referencesFromAnnotations`, `referencesFromLibrary`,
  `referencesFromCandidates`). Option maps refuse unknown keys.

**Platforms:** the bundled lockfile for the Python environment (Python 3.12, LUMIC 0.1.0) covers
Windows x64, Linux x64 and macOS on Apple silicon. The environment has been installed and tested
inside QuPath on Linux only. No Intel Mac: LUMIC's dependency `pylibCZIrw` has no Intel-Mac
build.
