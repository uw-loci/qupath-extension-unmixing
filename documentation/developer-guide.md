# Spectral Unmixing (LUMIC): Developer Guide

For people who build the extension, script it in depth, or maintain it. Users start with the
[user guide](user-guide.md); its [Scripting](user-guide.md#scripting) section lists the
`UnmixingScripts` methods meant for scripts, with their options. The other public methods
(`createJob`, `selectedAreaAnnotations` and the `preview` overloads with cancel and progress
arguments) serve the windows.

<details>
<summary><strong>Building and testing</strong></summary>

JDK 25 and the Gradle wrapper in this repository (Gradle 9.2.1):

```bash
./gradlew build shadowJar
```

`build` runs Spotless, SpotBugs, an ASCII-only check on sources, the JUnit tests, and the Python
task-script tests in `src/test/python`. The Python tests need Python 3.12 with `lumic==0.1.0` and
`pytest`; pass it with `-PlumicPython=/path/to/python`. Without one they are skipped with a
message. CI installs `lumic==0.1.0` and `pytest` with pip and passes `-PlumicPython=python`.

The environment the extension builds has LUMIC but neither pytest nor pip. To test against it
without changing it, install pytest into a separate folder with any other Python's pip (pytest is
pure Python) and put that folder on `PYTHONPATH`, with `PYTHONNOUSERSITE=1` so packages from
`~/.local` do not leak in. On Linux and macOS the environment's Python is
`<environment folder>/.pixi/envs/default/bin/python`; on Windows it is
`<environment folder>\.pixi\envs\default\python.exe`.

```bash
PY=~/.local/share/appose/qupath-unmixing/.pixi/envs/default/bin/python
python3 -m pip install --target ~/unmixing-pytest pytest
# the Python tests alone
PYTHONNOUSERSITE=1 PYTHONPATH=~/unmixing-pytest "$PY" -m pytest src/test/python
# or the whole build with them
PYTHONPATH=~/unmixing-pytest ./gradlew check -PlumicPython="$PY"
```

The pytest line was run on Linux (98 passed, 17 skipped without a graphics card); the Gradle line
was not.

End-to-end checks against a real QuPath live in `harness/`: synthetic images with known spectra
(`make_test_image.py`, `make_preflight_images.py`, `make_timing_images.py`,
`make_candidate_image.py`) and Groovy checks. Most Groovy checks run headless with QuPath's
`script` command. `e2e_unmix_bands.groovy` uses an `fx { }` helper that only our QuPath test
driver (a remote-control server for QuPath that runs Groovy on the JavaFX thread) provides, so it
does not run in the Script Editor as it is.

Some maintenance steps below use tools from the QPSC monorepo, which is not part of this
repository: `tools/check_appose_copies.py` (keeps the shared Appose files identical across
extensions) and `tools/regen-pixi-lock.sh` (regenerates the pixi lockfiles). Where they are named,
the text says what they do, so the step can be done by hand.

</details>

<details>
<summary><strong>How the code is laid out</strong></summary>

| Package | Role |
|---|---|
| `scripting` | `UnmixingScripts`: the public facade. Every window action goes through it, so dialog runs, generated scripts and workflow steps share one code path. |
| `analysis` | The unmixing job: tile server, single-pass OME-TIFF write (lower pyramid levels staged while the level above is written, `StagedPyramidServer`), the new project entry, Preview, measurements output, settings, and the linear channels without a file (`LinearChannels`: weights and the QuPath-only server; `LinearEntry`: the entry, its record and the comparison with the default solver). |
| `check` | Image facts, the data check (rules E1-E7, W1-W9, W11, I1-I4, I10, I20; I10/W11 in `ExposureCheck`) and the cone test (`Identifiability`). |
| `inputs` | What goes in before the fit: each image's exposures (`ImageExposures`; `.im3` records in `Im3Exposures`, OME plane exposure times), the offset (`OffsetSpec`: values, or the median of background annotations) and `InputCorrection`, which rescales the references to the image's exposures and subtracts the offset. Every solver path takes its references from `InputCorrection.references()` and its pixels through `InputCorrection.subtractOffset` (tiles via `wrap`, pixel samples, measurement regions); a new solver must do the same. |
| `refs`, `spectra` | Reference builders, the reference-file reader, detector descriptions, FPbase client and curve cache. |
| `run` | Project paths, run records, run log, run history, script templates, the output pyramid's levels and disk need (`OutputPyramid`). |
| `service` | The Python processes. `ApposeEnvLocation`, `ApposeSupport`, `ApposeTaskRunner`, `ApposeArrays` and `ApposeGpu` (and their tests) are copies shared with the other Appose-based extensions of the QPSC monorepo. A change to one should reach the other copies too (the monorepo's `tools/check_appose_copies.py --sync --from qupath-extension-unmixing` does it there). `ApposeUnmixingService`, `WorkerPool`, `WorkerSlot` and `WorkerSizing` belong to this extension. |
| `ui` | Windows and dialogs. |

The Python side is in `src/main/resources/qupath/ext/unmixing/scripts/`: one script per task
(`unmix_tile.py`, `unmix_region.py`, `remix_score.py`, `region_spectrum.py`, `library_references.py`,
`candidate_spectra.py`, `save_references.py`) plus `init_unmixing.py`, which every process runs
once. Python code writes nothing to stdout.

</details>

<details>
<summary><strong>Linear channels: what the entry may contain</strong></summary>

A linear-channels entry must open in a QuPath that does not have this extension. Its server is
built only from QuPath core classes (`TransformedServerBuilder.applyColorTransforms` with
`ColorTransforms.createLinearCombinationChannelTransform`, then `subtractOffset` for a constant),
so the project file holds builder types `color` and `normalized` around the source's own builder.
`LinearChannelsTest` fails if the builder's JSON names a class of this extension, and
`LinearEntryTest` reloads the project from disk and compares pixels with the weights. Never wrap
the server in a class of this extension, and never add a transform or normalizer QuPath cannot
read back from JSON (only the ones in `ColorTransforms` and `ImageServers` can). QuPath reads the
`ColorTransform` JSON with an adapter that its scripting class `QP` registers when it loads; the
application loads it at startup, a bare JVM test must load it first.

The constant term (per-channel offsets carried through the weights) is subtracted from the float
linear channels, after `applyColorTransforms`, never from the source. QuPath's offset normalizer
writes into the image it is given, and when the wrapped server is tile-cached and the request covers
one whole tile, that image is the cached tile itself: subtracting from the source that way changed
the source image's own pixels for the rest of the session (and clipped and rounded them to its
pixel type). `ChannelTransformFeatureServer` makes a new float image on every read, so the
normalizer only ever writes to that. `LinearChannelsTest` checks the builder order.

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
maps, because `load_json` refuses extra top-level keys. Each component measured on an image
carries `image` (`name`, `entry_id`) in its row provenance; the set's `provenance.image` is the
first source image of the saved rows, and `provenance.images` lists every one when the rows came
from more than one image (`ReferenceDraft.provenance`). With `withoutNames`,
`ReferenceWriter.withoutNames` removes `uri`, `annotation_names` and `cache_dir` at any depth and
each image's `name` (under `image` and `images`), and the top-level provenance gets `names_and_paths_left_out: true`; this
happens in Java before `save_references.py` runs.

Files made in LUMIC itself load in the extension directly.

</details>

<details>
<summary><strong>Changing the LUMIC version</strong></summary>

Each LUMIC version has its own Zenodo record, so a version change moves several places together:

1. `src/main/resources/qupath/ext/unmixing/pixi.toml` and `pixi-gpu.toml` (`lumic =
   "==<version>"` in both; `PixiManifestsTest` fails when they differ), then regenerate `pixi.lock`
   and `pixi-gpu.lock` and commit each manifest with its lock. In the monorepo,
   `tools/regen-pixi-lock.sh` does it. By hand: copy each manifest into an empty folder as
   `pixi.toml`, run `pixi lock` there with pixi 0.58.0 (the version Appose 0.12.0 runs; it reads
   lock format v6, and a newer pixi writes v7, which it cannot read), and copy the `pixi.lock` it
   writes back as `pixi.lock` or `pixi-gpu.lock`. Appose downloads that same pixi 0.58.0 into the
   shared Appose folder; a user who upgraded it by hand sees a harmless
   `WARN The lock file is up-to-date but uses an older format (v6)` once per Python process.
2. `LumicCredits.LUMIC_VERSION`, `LumicCredits.CITATION` and `LumicCredits.DOI_URL`.
3. The pip pin in `.github/workflows/ci.yml`.
4. `README.md`, `NOTICE`, `CITATION.cff` (`preferred-citation` version, date and DOI), and the
   user guide's Citing section.
5. Re-run the Python tests and the end-to-end harness; LUMIC is Alpha and its API may change.

macOS on Intel stays excluded while `pylibCZIrw` publishes no Intel-Mac wheel (see the comment in
`pixi.toml`).

</details>

<details>
<summary><strong>The optional GPU solver</strong></summary>

`init_unmixing.py` holds two solvers behind `solve_abundances(pixels, components)` (signature and
three return values stable; callers outside `unmix_tile.py` use it): LUMIC on the CPU
(`solve_abundances_cpu`) and, in a process where `enable_gpu_solver()` succeeded, the GPU kernel
(`gpu_solve`), checked against `solve_abundances_cpu` on `GPU_CHECK_PIXELS` pixels of every call
(`solve_abundances_checked`, which also returns the check for the tile stats). The kernel is a CUDA
C string compiled by CuPy's `RawKernel` per (channels, components), one thread per pixel, float64,
with LUMIC's subset order, observation and component scaling, residual comparison in channel space
and preference for simpler exact fits (`lumic/_nnls.py`); `gpu_prepare` builds the subset
pseudo-inverses with `np.linalg.pinv` exactly as LUMIC does and declines dependent references.
Pixels that are float32 numbers are sent as float32 through page-locked buffers.

Limits that must agree between Java and Python (`PixiManifestsTest` checks them):
`GPU_MAX_COMPONENTS` (10) and `GPU_TOLERANCE` (1e-8) in `init_unmixing.py` and
`UnmixingSettings`. CuPy was chosen over PyTorch for its download size (208 MB against 3.9 GB). The
measured agreement and timings behind the limits are in the user guide's
[GPU section](user-guide.md#gpu-solver).

The GPU environment is `pixi-gpu.toml` + `pixi-gpu.lock`: the CPU manifest plus `cupy-core`,
`cuda-nvrtc`, `cuda-cudart-dev` and `cuda-version 12.9`, linux-64 and win-64 only. It is built only
by `ApposeUnmixingService.installGpuEnvironment` (the Install GPU solver button); a run never
downloads it, and a GPU environment from another extension version is reported, not rebuilt. With
the preference on and the environment current, `ApposeUnmixingService` starts the pool's processes
from it (pinned to a card by `ApposeGpu.forWorker`) and runs `enable_gpu_solver()` in each; the
outcome is `getGpuStatus()`, which goes into the run record. Changing the preference restarts the
pool at the next run (`solverModeChanged`).

Tests: `src/test/python/test_gpu_solver.py` (dispatch with a stand-in kernel everywhere; the kernel
against LUMIC when CuPy and a card are present, `UNMIXING_REQUIRE_GPU=1` to fail rather than skip),
`PoolTileUnmixerTest` (tile stats and the run-record wording), `PixiManifestsTest`.

</details>

<details>
<summary><strong>The optional Poisson solver (Richardson-Lucy)</strong></summary>

Our own implementation of the update in Kumar et al., Nature Photonics 19:1146-1156 (2025),
doi:10.1038/s41566-025-01745-7. The authors' repository (`jdmanton/rlsu`) has no license; nothing
was taken from it, and nothing may be. Everything is in `init_unmixing.py`:

- `solver_options(scope)` reads the task inputs `solver_method` (`nnls` | `rl`), `rl_iterations`,
  `rl_tolerance`, with defaults (`RL_DEFAULT_ITERATIONS` 1000, `RL_DEFAULT_TOLERANCE` 1e-4, the same
  values as `UnmixingSettings`). Java sends them from `PoolTileUnmixer.solverInputs(settings)` to
  `unmix_tile.py`, `remix_score.py` and `unmix_region.py`; all three call `solve_for_run` (or
  `solve_rl`), so the re-mix score uses the run's solver.
- `rl_prepare_input(pixels)` is where values below 0 are set to 0 and counted. Offsets are
  subtracted in Java (`InputCorrection.subtractOffset`) before the arrays are built, so this call
  sees offset-free values and only sets the remaining negative ones to 0.
- `rl_solve_cpu`: numpy float64 in blocks of about 32768 values (5x faster at 32 channels than whole
  tiles); each pixel stops on its own (L1 change <= tolerance x L1 sum, or the limit), so results do
  not depend on tiling. `rl_solve_gpu`: a CUDA kernel, one thread per pixel, the same arithmetic;
  it uses no cuBLAS (the GPU environment ships `cupy-core` without it). `solve_rl` checks 256 pixels
  of every GPU call against the CPU (limit max(1e-8, tolerance)) and falls back per tile.
- Counts go back as the tile's `rl` entry and add up in `TileUnmixer.RlCounts`; the run record has
  `settings.richardsonLucy` and each image's `richardsonLucy` (`richardson_lucy` in `run.json`). NNLS option maps leave the solver
  keys out (`UnmixingSettings.toOptions`), so NNLS fingerprints and generated scripts are unchanged.

Tests: `test_rl_solver.py` (hand-computed steps, NNLS agreement on noise-free data, non-negativity,
per-pixel independence, GPU dispatch with a stand-in and the kernel against the CPU), and the
contract fixture `src/test/resources/qupath/ext/unmixing/rl_tile_contract.json`, which the pytest
reproduces from the real `unmix_tile.py` and `PoolTileUnmixerTest` parses; regenerate both together
if the stats change. The measurements (stop rule, accuracy, speed) are in the user guide's
[Poisson solver](user-guide.md#richardson-lucy) section.

</details>

<details>
<summary><strong>Releasing</strong></summary>

Releases go to the `qupath-catalog-mikenelson` extension catalog. Publishing a GitHub release
triggers `.github/workflows/notify-catalog.yml`, which asks the catalog to add the new version. A
pre-release (`gh release create ... --prerelease`) is skipped, so development builds never reach
QuPath's update list.

</details>
