# Changelog

## Unreleased (0.1.0-SNAPSHOT)

First scaffold.

- Appose environment: Python 3.12 + LUMIC 0.1.0 from PyPI, installed `--frozen` from a
  bundled lockfile (Windows x64, Linux x64, macOS arm64; no Intel Mac, see README).
- **Unmix selected annotation...**: nonnegative least-squares unmixing with LUMIC of
  one area annotation against reference spectra in a LUMIC `SpectrumCollection` JSON;
  writes mean abundance per component, relative residual and pixel counts as
  measurements. Also callable from scripts (`UnmixAnnotationCommand.unmixAndMeasure`).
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
