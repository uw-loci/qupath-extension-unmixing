# Spectral Unmixing (LUMIC): Developer Guide

For people who build the extension, script it in depth, or maintain it. Users start with the
[user guide](user-guide.md); its [Scripting](user-guide.md#scripting) section lists every public
method of `UnmixingScripts` with its options.

<details>
<summary><strong>Building and testing</strong></summary>

JDK 25 and the Gradle wrapper (Gradle 9.2.1):

```bash
./gradlew build shadowJar
```

`build` runs Spotless, SpotBugs, an ASCII-only check on sources, the JUnit tests, and the Python
task-script tests in `src/test/python`. The Python tests need Python 3.12 with `lumic==0.1.0` and
`pytest`; pass it with `-PlumicPython=/path/to/python`. Without one they are skipped with a
message. CI installs `lumic==0.1.0` and `pytest` with pip and passes `-PlumicPython=python`.

The environment the extension builds has LUMIC but not pytest. To test against it without
changing it, install pytest into a separate folder and put that on `PYTHONPATH`, with
`PYTHONNOUSERSITE=1` so packages from `~/.local` do not leak in.

End-to-end checks against a real QuPath live in `harness/`: synthetic images with known spectra
(`make_test_image.py`, `make_preflight_images.py`, `make_timing_images.py`,
`make_candidate_image.py`) and Groovy checks. Most Groovy checks run headless with QuPath's
`script` command; `e2e_unmix_bands.groovy` uses the `fx { }` helper of the QuPath MCP driver, so
run that one through the driver (`qupath_run_groovy`), not the Script Editor.

</details>

<details>
<summary><strong>How the code is laid out</strong></summary>

| Package | Role |
|---|---|
| `scripting` | `UnmixingScripts`: the public facade. Every window action goes through it, so dialog runs, generated scripts and workflow steps share one code path. |
| `analysis` | The unmixing job: tile server, single-pass OME-TIFF write (lower pyramid levels staged while the level above is written, `StagedPyramidServer`), the new project entry, Preview, measurements output, settings. |
| `check` | Image facts, the data check (rules E1-E7, W1-W9, I1-I4) and the cone test (`Identifiability`). |
| `refs`, `spectra` | Reference builders, the reference-file reader, detector descriptions, FPbase client and curve cache. |
| `run` | Project paths, run records, run log, run history, script templates, the output pyramid's levels and disk need (`OutputPyramid`). |
| `service` | The Python processes. `ApposeEnvLocation`, `ApposeSupport`, `ApposeTaskRunner`, `ApposeArrays` and `ApposeGpu` (and their tests) are copies shared with the other Appose-based extensions in the QPSC monorepo; change them together with `tools/check_appose_copies.py --sync --from qupath-extension-unmixing`. `ApposeUnmixingService`, `WorkerPool`, `WorkerSlot` and `WorkerSizing` belong to this extension. |
| `ui` | Windows and dialogs. |

The Python side is in `src/main/resources/qupath/ext/unmixing/scripts/`: one script per task
(`unmix_tile.py`, `unmix_region.py`, `remix_score.py`, `region_spectrum.py`, `library_references.py`,
`candidate_spectra.py`, `save_references.py`) plus `init_unmixing.py`, which every process runs
once. Python code writes nothing to stdout.

</details>

<details>
<summary><strong>Reference-set file format</strong></summary>

A reference set is a LUMIC `SpectrumCollection` JSON file (format version 1, UTF-8), as written
by LUMIC's `SpectrumCollection.save_json` and described on LUMIC's
[Load spectra](https://cci-gu-sweden.github.io/lumic/backend/load-spectra/) page. The extension
writes every file through LUMIC's own writer and reads it back with LUMIC before reporting
success, and its Java reader accepts and refuses the same files as LUMIC 0.1.0's `load_json`
(both are tested against one set of fixtures in `src/test/resources`). Provenance (method, source
image and annotations, detector, FPbase IDs, LUMIC version) goes inside the file's provenance
maps, because `load_json` refuses extra top-level keys. With `withoutNames`,
`ReferenceWriter.withoutNames` removes `uri`, `annotation_names` and `cache_dir` at any depth and
the image's `name`, and the top-level provenance gets `names_and_paths_left_out: true`; this
happens in Java before `save_references.py` runs.

Files made in LUMIC itself load in the extension directly.

</details>

<details>
<summary><strong>Changing the LUMIC version</strong></summary>

Each LUMIC version has its own Zenodo record, so a version change moves several places together:

1. `src/main/resources/qupath/ext/unmixing/pixi.toml` (`lumic = "==<version>"`), then regenerate
   `pixi.lock` with the monorepo's `tools/regen-pixi-lock.sh` and commit both.
2. `LumicCredits.LUMIC_VERSION`, `LumicCredits.CITATION` and `LumicCredits.DOI_URL`.
3. The pip pin in `.github/workflows/ci.yml`.
4. `README.md`, `NOTICE`, `CITATION.cff` (`preferred-citation` version, date and DOI), and the
   user guide's Citing section.
5. Re-run the Python tests and the end-to-end harness; LUMIC is Alpha and its API may change.

macOS on Intel stays excluded while `pylibCZIrw` publishes no Intel-Mac wheel (see the comment in
`pixi.toml`).

</details>

<details>
<summary><strong>Releasing</strong></summary>

Releases go to the `qupath-catalog-mikenelson` extension catalog. Publishing a GitHub release
triggers `.github/workflows/notify-catalog.yml`, which asks the catalog to add the new version. A
pre-release (`gh release create ... --prerelease`) is skipped, so development builds never reach
QuPath's update list.

</details>
