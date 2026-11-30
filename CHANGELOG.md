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
