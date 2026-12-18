# Changelog

## 0.1.2 (unreleased)

- The Python worker watches QuPath itself, so it can exit when QuPath is force-killed. It watched its parent
  process, which is the pixi launcher and not QuPath, every 3 seconds; it now watches the QuPath
  process itself every second and writes `UNMIXING WORKER EXIT: host process N is gone` as its
  last line. Not yet checked on Windows with a force-killed QuPath.
- A script preview box that reaches past the image edge works on QuPath 0.7.1 as on 0.7.0: the
  part outside the image reads as zero (0.7.1 refused the read).
- A project run no longer replaces what you saved to an image while that image was being unmixed.
  The run now reads the image's saved data again just before it adds its workflow step (or its
  measurements) and saves. If a measured annotation was deleted meanwhile, its measurements are
  not saved and the run lists a warning.
- In a project run from the **Unmix Images** dialog, an image open in any viewer, not only the main
  one, runs on its open data and is not saved behind the viewer.
- A failure after the unmixed image was added to the project (for example a full disk while
  saving) no longer deletes the file the new entry points to; the run record keeps the entry and
  the file. A new entry whose own data cannot be saved is removed again instead of staying in
  the project without data (unmixed images and linear-unmixing entries).
- With **update**, when an earlier unmixed entry is refreshed and saving it fails, the entry is put
  back as it was: it keeps its name, metadata, objects and thumbnail and still opens the earlier
  file. The run reports the failure.

## 0.1.1 (2026-12-11)

- Before the first download, the setup question and the **Set up Python environment** window show
  where the environment will go, with **Change...** and **Use default**.
- With a chosen location, the package downloader's cache goes in `pixi-cache` beside the
  environment instead of the home folder.
- The Python console opens however it was first requested (a script asking for it from a
  background thread left it unable to open).

## 0.1.0 (2026-12-11)

First release. The unmixing method, reference refinement and candidate search are LUMIC 0.1.0's
(Centre for Cellular Imaging, University of Gothenburg; https://doi.org/10.5281/zenodo.24505172).
For research use only; not validated for clinical or diagnostic use. Every action needs an open
project.

Every dye and the autofluorescence need a reference. More components than channels run with
warnings, and their answer is not unique in general. Images with a few filter channels get
crosstalk correction between those channels. References measured at other exposures than the
image are rescaled to the image's exposures when both record them; otherwise they must be in the
same exposure units as the image.

### Reference spectra

Extensions > Spectral Unmixing > Reference spectra...

- From annotations: the mean spectrum of each annotation or each class (Automatic by default: per
  class when every annotation has one, else per annotation), optionally skipping saturated pixels
  (on by default) or keeping only the brighter half of each annotation.
- From fluorophore curves: LUMIC's four bundled FPbase curves (EBFP2, EGFP, mCherry, mNeptune),
  your own FPbase-format CSV files, or curves downloaded from FPbase after you confirm (only the
  spectrum ID is sent; curves are cached). Sampled at the image's channel wavelengths, typed
  wavelengths, or LUMIC's idealized ZEISS LSM 980 32-channel profile. A curve cut off inside the
  detector's range is warned about when it is added.
- Find in image: candidate spectra from a pixel sample (search dimensions 2-8, at most 200,000
  pixels), refined with MCR-ALS. Cancel restarts only that search's Python process. The pixel
  sample and LUMIC's candidate search both use a fixed seed, so the same image, region and
  settings give the same candidates.
- A chart (as stored or normalized, against wavelength or channel number), a match line against
  the open image, and checks before saving. Every set is written and read back by LUMIC itself.
  "Without image names" (script option `withoutNames`) saves a set for sharing without the image
  name, file locations or annotation names. Component and set names are kept as shown, so names
  built from an image name (grouping `image`, or the default `candidates <image>` set name) keep
  it.
- One set can collect components from several images (for example single-stain control slides):
  the Components table keeps its rows when you open another image, and **All with class** switches
  to a class of the new image. Scripts do the same with `referencesFromImages` (grouping `image`:
  one component per image). The saved set lists every source image.

### Unmix images

Extensions > Spectral Unmixing > Unmix images...

- The open image or checked project images, under one run. Output: a new project image with one
  32-bit abundance channel per component plus a `Residual` channel (on by default; root mean
  square over channels, in intensity units, shown in gray), written tile by tile as a pyramidal OME-TIFF, with the source's
  annotations copied; or mean abundances as annotation measurements.
- L1 normalization by default (None and L2 available); region: whole image, selected
  annotations, or annotations of a class; current plane or every plane; several Python processes
  side by side.
- A live data check (Refused / Warning / Note, rules E1-E7, W1-W9, W11, I1-I4, I10, I20): refused images are
  skipped with the reason, warnings need an acknowledgment, already-unmixed images (inForm
  component files, this extension's outputs) are refused, and saturation is checked on up to
  about 4 million full-resolution pixels (an estimate per channel).
- Saturated pixels: every run, measurement and Preview counts the pixels at the pixel type's
  maximum in each input channel over everything it processes, and warns at the end with the pixel
  count, the area in um² (when the image has a pixel size) and the percentage per channel, in the
  progress window, `run.txt`, the run log, Run history and `run.json`. Floating-point images are
  reported as not measurable. Linear channels, which compute nothing ahead, give an estimate from
  their pixel sample instead, labeled as one ("none in the sample" when it finds none).
- More components than channels are allowed, with a warning (W8) that lists how far each
  reference is from the nearest nonnegative mix of the others; a component close to such a mix
  gets its own warning (W9) naming the mix, with any number of components. Runs and Preview report
  a re-mix score per component, a ranking of how well each component is separated on that image.
- Exposures: each image's per-channel exposures are read from Vectra/Nuance `.im3` records (which
  Bio-Formats does not pass on) or OME plane exposure times, or from the project entry's metadata
  (`UnmixingScripts.setImageExposures`); references built from annotations record the exposures of
  the image they were measured on. When both sides are known and differ, the references are
  rescaled channel by channel to the image's exposures before the fit (note I10, with the factors);
  fluorophore curves are exposure-free and follow the image's per-channel exposures;
  when one side is unknown while the channels used different exposures, W11 warns. Equal or
  unknown exposures change nothing. Script option `exposures` (`file`, `ignore`, or ms per channel).
- Unmix images dialog: **Subtract offset** (**None**, **Median of background annotations of
  class**, or **Typed per channel**, in the image's own pixel values) and an **Exposures** line for the image and the set, with **Enter image
  exposures...** for files that record none.
- Offset: script options `offset` (per channel) or `offsetClass` (the median of each channel over
  each image's background annotations of that class), subtracted before the fit; the same options
  on `referencesFromAnnotations`/`referencesFromImages` remove it from measured references. Both
  are written to the run record (`inputs`) and the fingerprint.
- Running again: an earlier unmixed image is refreshed only when the run's fingerprint (source
  pixels, region, reference values, result-changing settings, versions) is the same; otherwise a
  new image is added and the earlier one is left alone.
- Preview: one region of at most 1024 x 1024 pixels unmixed in memory, one panel per component
  plus the residual, shown over the 0.5-99.5 percentile range by default (2-98 % and minimum to
  maximum available) so a few saturated pixels do not hide the rest; the residual is shown from 0
  to at least the region's typical signal, so a good fit looks dark. No image is saved; the preview is logged.
- The reference-set line says what the output will hold ("The new image gets 3 channels: the 2
  components, then Residual"), and the progress window's `[OK]` line names the new image's
  channels, so the output can be told from the source image at a glance. A component named like a source channel
  takes that channel's display color.
- Progress window with Cancel (stops the run and removes partial files); closing it does not stop
  the run, and Show run progress brings it back; Open unmixed image after a single-image run.
- More than six components: the default solver runs the per-pixel steps of LUMIC's `nnls`
  solver itself (SciPy `nnls`, LUMIC's batches and retry) without scikit-learn, about four times
  faster, with results identical to LUMIC's in our tests; the run record names the solver.
- Create script: one script that checks (with the run's solver) and unmixes the same images with
  the same settings, and
  stops if the reference set has changed since (`referencesSha256`). Each unmixing also adds a
  runnable step to the source image's Workflow history; replays report SAME or DIFFERENT per image.
- Linear channels...: a new project entry whose channels QuPath computes from the source image
  when shown, as fixed weighted sums of its channels (the pseudo-inverse of the references), with
  no file written. Linear and unconstrained: values can be negative and differ from Run's result;
  the entry name, channel names and metadata say so. Refused for more components than channels.
  A pixel sample is also unmixed with the default solver, and the share of negative values and
  Pearson r per component are reported. The entry uses only QuPath's own transforms, so it opens
  without this extension. Also `UnmixingScripts.linearChannels`.

### Optional GPU solver

NVIDIA cards, Linux and Windows; off by default.

- The extension's own GPU version of the method LUMIC uses for up to six components, in double
  precision, for up to 10 components. LUMIC
  solves 256 pixels of every tile too; a tile that differs by more than 1e-8 of its largest
  abundance is solved by LUMIC instead. Measured agreement: 4.6e-16 on a whole-slide scan, 2.7e-15
  on a 32-channel image. Whole runs on one test computer: 103 s -> 54 s (8 components, 32
  channels), 549 s -> 391 s (a 24,960 x 34,560 whole-slide scan, 4 components).
- A separate environment with CuPy (about 210 MB to download, 1.1 GB on disk), installed only with
  **Install GPU solver** in Set up Python environment; then **Use the GPU solver** (also in
  Preferences). The card is chosen by the shared "GPU device (all Appose extensions)" preference.
- Run records name the solver and its check ("validated against LUMIC on N pixels, max relative
  difference X"), `run.json` has a `gpu` entry per image, and the fingerprint records `+gpu`.

### Optional Poisson solver (Richardson-Lucy)

- **Solver: Poisson, Richardson-Lucy** in Unmix Images, `solver: 'rl'` in scripts: per-pixel
  Poisson maximum likelihood by the Richardson-Lucy update of Kumar et al. (Nature Photonics 2025,
  doi:10.1038/s41566-025-01745-7), the extension's own implementation. Each pixel stops after 1000
  steps or the first step that changes it by at most 0.0001 of its sum (`rlIterations`,
  `rlTolerance`, under Advanced). Values below 0 are set to 0 and counted.
- On a 5-channel scan unmixed into 8 stains it correlated better with the scanner maker's
  unmixing on 7 of 8 stains (mean r 0.85-0.86 against 0.66-0.84 for least squares) and depended
  far less on the normalization.
- Runs on the graphics card with the GPU solver on, checked against the processor on every tile.
  Used for unmixing to an image, Measurements, Preview and the re-mix score. On the processor it
  is about as fast as least squares with 5 channels and 10 times slower with 32 (1.5 s against
  2.5 s, 23 s against 2.3 s per tile); on the card 0.1-1.6 s per tile.
- Run records, the fingerprint (`solver=rl(iterations=...,tolerance=...)`), the data check (I20,
  and W8's text) and the image metadata say when it ran.

### Records and tools

- A run folder per run under `<project>/unmixing/runs/`: `run.json`, `run.txt`, `run.log`, a
  copy of the reference set, `rerun.groovy`; `runs/index.tsv` lists every run. Records keep the
  data check, the settings, software versions, per-image outcome, the fingerprint and a hash of
  the computed pixels, and credit FPbase when downloaded curves were used.
- Reference builds (each step, including saves and FPbase downloads) and previews leave run
  records too; every component carries the run ID that made it, and measured annotations name
  their run.
- Run history window: every run of the project, what it did, its record, folder, rerun script,
  and its reference set; Copy without image names for public bug reports.
- Python console window, Set up Python environment window, User guide (web), About LUMIC and how
  to cite it.
- Preferences: Python environment location; Python processes (0 = automatic); Use the GPU solver;
  GPU device.
- Scripting: `qupath.ext.unmixing.scripting.UnmixingScripts` (`check`, `checkImage`,
  `unmixImage`, `unmixEntry`, `unmixProject`, `unmixAnnotation`, `preview`, `linearChannels`,
  `projectScript`, `saveProjectScript`, `referencesFromAnnotations`, `referencesFromImages`,
  `referencesFromLibrary`, `referencesFromCandidates`, `imageExposures`, `setImageExposures`,
  `measureOffset`, `setReferenceExposures`). Option maps refuse unknown keys.

### Platforms

The bundled lockfile for the Python environment (Python 3.12, LUMIC 0.1.0) covers
Windows x64, Linux x64 and macOS on Apple silicon. The environment has been installed and tested
inside QuPath on Linux only. No Intel Mac: LUMIC's dependency `pylibCZIrw` has no Intel-Mac
build.
