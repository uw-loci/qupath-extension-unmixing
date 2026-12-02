# Changelog

## Unreleased (0.1.0-SNAPSHOT)

First scaffold.

- Appose environment: Python 3.12 + LUMIC 0.1.0 from PyPI, installed `--frozen` from a
  bundled lockfile (Windows x64, Linux x64, macOS arm64; no Intel Mac, see README).
- **Unmix images...** (replaces the scaffold's "Unmix selected annotation..."): unmixes the
  open image with LUMIC into a new project image with one abundance channel per component
  plus a residual channel (RMS over channels, in intensity units), written tile by tile as a
  pyramidal OME-TIFF in `<project>/unmixing/images/`. Region option (whole image, or only
  inside the selected annotations), current plane or every plane, L1 normalization by default,
  annotations copied, a re-run updates the earlier image. The old per-annotation result is
  the "Mean abundances as annotation measurements" output. A live data check, a progress
  window with Cancel (restarts the busy Python processes, removes partial files), and a run
  folder per run with `rerun.groovy`.
- Project runs: **Unmix images...** can unmix ticked project images under one run (one data
  check, one record; refused images and earlier outputs skipped with the reason, a failing
  image does not stop the rest); region by annotation class; **Create script...** generates one
  script that checks and unmixes the images (run once with Run; Run for project and the
  command line's `-p` no longer repeat it per image); every unmixed image gets a runnable
  Workflow step; `rerun.groovy` and the step reuse the run's copy of the reference set and
  update the same output entries. Run records keep a pixel hash per image.
- The data check's saturation test reads a sample (the lowest pyramid level with at least 1
  million pixels, or about 4 million pixels of full-resolution tiles without a pyramid): 2.4 s
  instead of 14.6 s on a 1 GiB image, which before could also run out of memory.
- **Reference spectra...** builds reference sets three ways and saves them with LUMIC's own
  writer (so every file loads in LUMIC): from annotations (mean spectrum per annotation or per
  class, optionally skipping saturated pixels or keeping the brighter half), from fluorophore
  curves (LUMIC's bundled FPbase curves, your CSV files, or curves downloaded from FPbase after
  you confirm, then cached; sampled for the image's channel wavelengths or LUMIC's LSM 980
  profile), and from the image itself (candidate spectra, refined with MCR-ALS; search
  dimensions capped at 8, Cancel restarts only that search's Python process). A chart, a match
  line against the open image, and checks before saving (names, channel counts). Downloads
  send only the FPbase spectrum ID; FPbase is credited in About and in run records.
- **Preview...** in Unmix images unmixes the one selected area annotation (or the visible part
  of the viewer, at most 1024 x 1024 pixels) in memory and shows one grayscale panel per
  component plus the residual, with min-max ranges, a shared-range option, values under the
  pointer, unresolved pixels and the residual share. Nothing is saved; closing the window stops
  it. Scripting: `UnmixingScripts.preview(...)`.
- The curves tab names the folder downloaded and added curves are kept in
  (`~/.qupath-unmixing/spectra-cache` when no project is open); run records name it too.
- **Run history...** lists the project's runs (outcome, reference set, components,
  normalization), shows each record, opens its folder or rerun script, and loads its reference
  set into Reference spectra. Unmix images remembers Current image / Project images.
- A set can be named without `.json` in scripts and option maps.
- Scripting: `UnmixingScripts.referencesFromAnnotations`, `referencesFromLibrary`
  (`bundled:EGFP`, `fpbase:223` from the cache, `csv:<path>`; detector `profile:980_32ch`,
  `image` or `centers:...`), `referencesFromCandidates`.
- Scripting: `UnmixingScripts.unmixImage`, `unmixEntry`, `unmixProject`, `unmixAnnotation`,
  `checkImage`, `projectScript`, `saveProjectScript`;
  option maps with unknown keys are refused. `UnmixAnnotationCommand` is gone.
- **Set up Python environment...**, **About LUMIC and how to cite it...**, and an
  environment-location preference.
- **Python console** (Extensions > Spectral Unmixing): live output of the Python
  processes, one prefix per process (`[Unmixing Python w0]`, `w1`, ...), with Clear,
  Auto-scroll and Save.
- Several Python processes can run side by side. Preference **Python processes**
  (0 = automatic: half the CPU cores, at most 4, fewer when free memory is short).
  The first process stays running; extra ones stop after a job; a canceled task
  restarts its process.
- LUMIC's own print() output now goes to the Python console instead of the channel
  QuPath reads results from; above six components the fit uses LUMIC's per-pixel
  solver directly (same results, no stdout message).
- Data layer for the coming Unmix images dialog and scripts: a strict reader for LUMIC
  reference-set files (accepts and refuses the same files LUMIC does), the data check
  (refused / warning / note rules E1-E6, W1-W6, I1-I3), project folder layout under
  `<project>/unmixing/`, run records (`run.json` + `run.txt`), run logs that also keep the
  Python console lines, and `runs/index.tsv`.
- Scripting: `UnmixingScripts.check(project, imageNames, references)` runs the data check
  without unmixing anything.
