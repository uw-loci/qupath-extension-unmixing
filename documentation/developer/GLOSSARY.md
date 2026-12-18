# Spectral Unmixing developer glossary

One name per concept in new code, comments and docs. The project-wide rules are in
`agents/extension-team/shared/NAMING_AND_CONCEPTS.md` (QPSC monorepo); this file adds the terms
specific to this extension and lists the names that must not change. Nothing in the last section
is ever renamed. Architecture and file formats are in [`../developer-guide.md`](../developer-guide.md).

## Terms

| Concept | Use | Not |
|---|---|---|
| Channel | one channel of the image that was acquired (a detection band) | "band" for an image channel in prose; `band` stays for raster indices and `detection_bands_nm` |
| Component | one thing the image is unmixed into: a fluorophore, a stain or autofluorescence. One row of the reference matrix, one channel of the output | "endmember", "species", "fluor" |
| Reference spectrum | the emission of one component across the image's channels | "signature", "basis" (`basis` is only the Appose key) |
| Reference set | the named JSON file holding the reference spectra used by a run (`spectra/ReferenceSet`, a LUMIC `SpectrumCollection`) | "library" (the library is where FPbase and user curves come from), "panel" |
| Abundance | the unmixed amount of a component in a pixel or region | "concentration", "intensity" |
| Residual | what the fit leaves unexplained; `rms`, `relative` or `none` | "error" |
| Unresolved pixel | a pixel the solver could not fit; becomes 0 or NaN by the unresolved policy | "bad pixel" |
| Linear channels | the image after offset and exposure correction, before unmixing (`LinearEntry`, `LinearChannels`) | "normalized image" |
| Offset | the per-channel dark level subtracted before unmixing, measured on the image or entered | "background" (that is a class name a user may choose) |
| Exposure | per-channel exposure time in ms, read from the file or the entry's metadata; unknown stays unknown | a default exposure |
| Run | one execution with a run ID, a folder under `unmixing/runs/` and a `RunRecord` | "job" for the record; `UnmixImageJob` is the object that does the work of one image |
| Outcome | what a run or batch returns to its caller (`UnmixOutcome`, `BatchOutcome`), with a status | `null` for success |
| Fingerprint | hash of what determines an output (source, references, settings), used to tell an up-to-date output from a stale one | "checksum" (that is `references SHA-256`) |
| Image identity | the project entry ID (`Unmixing source entry ID`); the name is for display | name as a key |
| Worker | one Python process of the pool (`WorkerPool`, `WorkerSlot`) | "thread" |
| Canceled | `canceled` everywhere, including the saved status | `cancelled` |

## Look-alikes that stay separate

| Pair | Difference |
|---|---|
| channel / component | input of the fit / output of the fit |
| reference set / references | the saved file with its name / the spectra in it, or the script argument that names or holds one |
| run record / run log / run history | `run.json` (machine readable) / `run.log` (text log of that run) / the table of all runs (`index.tsv`, the Run history window) |
| unmixed entry / linear entry | project entries made by a run: the unmixed image / the corrected input image |
| scope / region / planes | which images / which part of each image / which z-slices and time points |
| preflight / check | `Preflight` runs the checks before a run and returns a `PreflightReport`; a single test inside it is a check |

## Never change

These are contracts with saved preferences, projects, files on disk, users' scripts or the bundled
Python and LUMIC. A rename breaks one of them. Add to them, do not rename or remove.

- **Preference keys**, all created in `preferences/UnmixingPreferences` with the prefix
  `unmixing.`: `env.baseDir`, `env.lastBuiltDir`, `lastReferenceSet`, `normalization`, `scope`,
  `region`, `planes`, `outputKind`, `nameTemplate`, `addResidual`, `copyAnnotations`,
  `existingOutputPolicy`, `unresolvedPolicy`, `workers`, `gpuSolver`, `solver`, `rlIterations`,
  `rlTolerance`, and the Reference Spectra settings stored through `getReferenceSetting`
  (`curves.detector`, `mcr.components`, `mcr.maxIterations`, `mcr.npc`, `mcr.samplePixels`,
  `refs.grouping`, `refs.withoutNames`). The stored value words are part of the contract
  (`current` / `project`, `image` / `annotations`, `update` / `add`, `zero` / `nan`, `nnls` / `rl`,
  `L1` / `L2` / `none`). The shared key `appose.gpuDevice` belongs to `service/ApposeGpu`.
- **Entry metadata keys** written to project entries (`analysis/UnmixedEntry`, `LinearEntry`,
  `LinearChannels`, `inputs/ImageExposures`): `Unmixing kind`, `Unmixing source image`,
  `Unmixing source entry ID`, `Unmixing reference set`, `Unmixing references`,
  `Unmixing references SHA-256`, `Unmixing run`, `Unmixing LUMIC`, `Unmixing normalization`,
  `Unmixing residual`, `Unmixing region`, `Unmixing components matching a mix`,
  `Unmixing fingerprint`, `Unmixing fingerprint parts`, `Unmixing linear weights`,
  `Unmixing linear made`, `Unmixing linear check`, `Unmixing linear about`,
  `Unmixing linear saturation (sample)`, and `unmixing.exposures_ms`. Later runs find and refresh
  earlier outputs through these.
- **Measurement names** on annotations (`analysis/UnmixResult.measurements`): `LUMIC: <component> mean
  abundance`, `LUMIC: Relative residual`, `LUMIC: Unmixed pixels`, `LUMIC: Unresolved pixels`
  (prefix `UnmixResult.PREFIX`).
- **Project folder layout**, owned by `run/UnmixingPaths`: `unmixing/references/<name>.json`,
  `unmixing/images/<source>__<references>__<runId>.ome.tif`, `unmixing/runs/index.tsv`,
  `unmixing/runs/<runId>/` with `run.json`, `run.txt`, `run.log`, `references.json`,
  `rerun.groovy`; `unmixing/scripts/unmix_project_<runId>.groovy` and
  `unmix_image_<runId>.groovy`; `unmixing/spectra-cache/fpbase` and `/user`; `unmixing/.temp`.
- **Saved fields**: `run/RunRecord` (Gson binds the Java field names: `schema` =
  `qupath-unmixing-run`, `schemaVersion`, `runId`, `kind`, `startedUtc`, `finishedUtc`, `status`,
  `trigger`, `rerunOf`, `software`, `project`, `references`, `components`, `settings`,
  `preflight`, `images`, `network`, and the nested classes' fields), with its `KIND_*`,
  `STATUS_*` (`running`, `complete`, `partial`, `failed`, `canceled`, `skipped`) and `TRIGGER_*`
  words. The reference-set JSON is LUMIC's format and is not ours to change: top-level keys
  `format`, `version`, `values`, `wavelengths_nm`, `detection_bands_nm`, `components`,
  `provenance`; LUMIC's loader refuses any other top-level key.
- **Scripting API**: every public signature in `scripting/UnmixingScripts` (`check`,
  `checkImage`, `unmixImage`, `unmixEntry`, `unmixProject`, `unmixAnnotation`, `linearChannels`,
  `createJob`, `preview`, `projectScript`, `saveProjectScript`, `referencesFromAnnotations`,
  `referencesFromImages`, `referencesFromLibrary`, `referencesFromCandidates`, `imageExposures`,
  `setImageExposures`, `setReferenceExposures`, `measureOffset`, `selectedAreaAnnotations`), the
  types they return (`UnmixOutcome`, `BatchOutcome`, `PreflightReport`, `LinearEntry.Created`,
  `UnmixPreview.Result`, `UnmixImageJob`), and the option keys of the `options` map
  (`UnmixingSettings.KEYS`: `normalization`, `residual`, `nanPolicy`, `planes`, `z`, `t`,
  `region`, `regionClass`, `output`, `name`, `copyAnnotations`, `existing`, `workers`,
  `failOnWarnings`, `trigger`, `rerunOf`, `referencesSha256`, `regionIds`, `exposures`,
  `offset`, `offsetClass`, `solver`, `rlIterations`, `rlTolerance`) with their value words.
  Generated project scripts and every `rerun.groovy` already on users' disks call these
  (`templates/unmix_project.groovy.template`, `rerun_unmix.groovy.template`).
- **Appose keys** between Java and the bundled scripts (`scripts/*.py`): every `inputs.put(...)`
  key (`image`, `mask`, `basis`, `names`, `normalization`, `nan_policy`, `residual`, `bands_nm`,
  `wavelengths_nm`, `values`, `curves_json`, `detector_json`, `provenance_json`,
  `row_provenance_json`, `path`, `out`, `mode`, `norm`, `npc`, `k`, `f`, `seed`, `start`,
  `mcr_iters`, `tol_percent`, `type_max`, `pixels`, `brighter_half`, `skip_saturated`) and every
  output key read back (`result_json`, `stats`, `init_error`, `lumic_version`, `versions`,
  `capability`, `gpu`, `cuda_available`, `cuda_build`, `archs`, `supported`, `torch`, `visible`,
  `name`, `pid`). Java and Python change together, in one commit.
- **Environment and resource names**: Appose environments `qupath-unmixing` and
  `qupath-unmixing-gpu` (a rename orphans the folder on every user's disk); `pixi.toml`,
  `pixi-gpu.toml` and their `.lock` files.
- **Entry class** `qupath.ext.unmixing.UnmixingExtension`, named in
  `META-INF/services/qupath.lib.gui.extensions.QuPathExtension`.
- **Files shared by copy** with the other Appose extensions (`service/ApposeEnvLocation`,
  `ApposeSupport`, `ApposeTaskRunner`, `ApposeArrays`, `ApposeGpu`, their tests and the fake
  worker): changed in every copy at once with `tools/check_appose_copies.py`, never here alone.

No other repository imports a class of this extension.
