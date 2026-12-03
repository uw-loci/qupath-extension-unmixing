# Spectral Unmixing (LUMIC): User Guide

This guide covers version 0.1.0 of the QuPath extension. **All of the unmixing is done by
[LUMIC](https://github.com/CCI-GU-Sweden/lumic)** (Linear Unmixing for Microscopy, Centre for
Cellular Imaging, University of Gothenburg). The extension moves pixels, annotations and reference
spectra between QuPath and LUMIC, checks your data before a run, and records what it did. Please
[cite LUMIC](#citing) when you publish results.

Every section below is folded. Open **Getting started** first; the rest is for when you need it.
The menu is **Extensions > Spectral Unmixing**:

| Menu item | Opens |
|---|---|
| Reference spectra... | the **Reference Spectra** window: build, view, load and save reference sets |
| Unmix images... | the **Unmix Images** dialog (needs an open image) |
| Run history... | the **Unmixing Run History** window (needs a project) |
| Set up Python environment... | the **Spectral Unmixing Environment** window |
| Python console | the **Spectral Unmixing Python Console** window |
| About LUMIC and how to cite it... | the credits and citation text |

Words in *italics* the first time they appear are in the [Glossary](#glossary).

<a id="getting-started"></a>
<details>
<summary><strong>Getting started</strong> (read this first)</summary>

### What unmixing does

A spectral detector splits the emitted light into many narrow wavelength bands and records each
band as one image channel. The result is a *lambda stack*. When two or more dyes are present,
their emission overlaps, so every channel holds some light from each of them.

Unmixing assumes that each pixel's spectrum is a weighted sum of a few known spectra, one per
*component* (a dye, a fluorescent protein, or autofluorescence). Given those *reference spectra*,
it finds the weights, the *abundances*, for every pixel. Each component then gets its own image
channel, an *abundance map*, with the overlap removed. What the reference spectra cannot explain
goes into a *residual* channel.

For example, if 60 % of a pixel's light (summed over its 32 channels) comes from EGFP and 40 %
from mCherry, unmixing with the default L1 normalization returns an EGFP abundance and an mCherry
abundance in a 60:40 ratio, and a residual near zero.

### What you need

- **A lambda stack** open in a QuPath project: one image channel per detector band, at least two
  channels. RGB images cannot be unmixed. See [Data requirements](#data-requirements).
- **Reference spectra** for every component in the sample, measured with the same detector
  channels in the same order. You can make them in QuPath (see
  [Build reference spectra](#common-tasks)) or load a LUMIC reference file made elsewhere.
- **The Python environment**, set up once. It downloads Python 3.12, LUMIC 0.1.0 and their
  dependencies, takes several minutes the first time, and needs about 700 MB of disk for the
  environment itself, plus the downloaded packages, which stay in a cache in your home folder.

### First run: set up the Python environment

The extension offers to set it up the first time it needs it: when you first build reference
spectra (the question ends "Download about 700 MB now (several minutes, once)?" and the button is
**Set up and continue**), or when you first press **Run** in Unmix Images (**Set up and run**). To
set it up ahead of time:

1. Choose **Extensions > Spectral Unmixing > Set up Python environment...**.
2. The **Spectral Unmixing Environment** window shows the location and whether the environment is
   built. Press **Build environment**.
3. Wait for "Setup complete: LUMIC 0.1.0". If it fails, the window says "Setup failed: " and the
   reason; see [Troubleshooting](#troubleshooting).

The environment goes to `~/.local/share/appose/qupath-unmixing` unless you set **Edit >
Preferences > Spectral Unmixing > Python environment location**. **Rebuild environment** deletes
it and installs it again. The environment installs a fixed list of tested package versions shipped
with the extension (a lockfile), so every computer gets the same ones. The package downloader also
keeps a cache of downloaded packages in your home folder, which the location preference does not
move.

**Next:** build a reference set (task 1, from annotations, or task 2, from fluorophore curves),
then unmix the image (task 4). The README's Quick start is the short version.

</details>

<a id="common-tasks"></a>
<details>
<summary><strong>Common tasks</strong></summary>

These tasks assume you can draw annotations in QuPath, set their classification and select them;
QuPath's own documentation (https://qupath.readthedocs.io) covers that.

<details>
<summary><strong>The Reference Spectra window at a glance</strong></summary>

![Reference Spectra window: the Reference set row with Load, Save and Save as, the line "[OK] Matches this image: 32 channels, wavelengths agree within half a band", a Components table with EGFP and mCherry checked, a chart of their two emission curves, and the From annotations tab open below](images/Docs_ReferenceSpectra_Window.png)

*The window in QuPath 0.7 on Linux with a set of two LUMIC bundled curves (EGFP, mCherry) loaded
for a synthetic 32-channel test image; the **From annotations** tab is open below.*

- **Reference set:** pick a set saved in this project (`<project>/unmixing/references/`), or
  **Load...** any LUMIC reference file. **Save** writes the checked components to
  `<project>/unmixing/references/<name>.json`. **Save as...** asks for a new name and saves the set
  under that name in this project (with no project open, it asks where to save the file). Every
  file is written by LUMIC's own writer and read back before it counts as saved, so it loads in
  LUMIC too.
- The line under it compares the set with the open image: "[OK] Matches this image: 32 channels,
  wavelengths agree within half a band", or a `[WARNING]` naming the first difference.
- **Components** table: the check box says whether a component is saved and used; double-click a
  name, or select it and press **Rename**, to edit it (it names the output channel and
  measurements); **Up** / **Down** set the output channel order; **Remove** deletes a row.
- Chart: **y:** **As stored**, **Normalized L1** or **Normalized L2**; **x:** **Wavelength (nm)** or
  **Channel number**.
- The three tabs at the bottom (**From annotations**, **From fluorophore curves**, **Find in
  image**) add components; tasks 1-3 below.
- Saving checks that there are at least two checked components, no more than the channels, every
  name filled in and different (ignoring case), no component called `Residual`, and a set name of
  letters, digits, spaces and `- _ . ( ) +` (at most 80 characters).

</details>

<details>
<summary><strong>1. Build reference spectra from annotations</strong></summary>

**When:** you have regions where only one dye is present: a single-stained control slide, an
unstained region for autofluorescence, or a structure that unmistakably carries one dye ("dye"
here also means a fluorescent protein). This is usually the most accurate source of references,
because it includes your filters, lasers, detector settings and sample.

1. **Draw one area annotation per dye**, on a region that holds only that dye. Give each a
   classification (for example `EGFP`, `mCherry`, `Autofluorescence`) or a name.
2. **Choose Extensions > Spectral Unmixing > Reference spectra...** and open the **From
   annotations** tab.
3. **Use annotations:** **Selected** (the annotations selected in the viewer) or **All with
   class** and a class.
4. **Make:** **One component per class** pools every annotation of a class into one reference;
   **One component per annotation** makes a separate one from each. One component per class needs
   a class on every annotation.
5. Optional, under **Advanced**: **Use only the brighter half of the pixels in each annotation**
   (off by default; leaves out the dimmer half, where noise dominates) and **Skip pixels at the
   image's maximum value (saturated)** (on by default).
6. **Press Measure spectra.** Each new component is the mean spectrum of its pixels and appears in
   the **Components** table and the chart.
7. **Type a name in the Reference set: box and press Save.**

**Pitfalls:** a region that mixes two dyes gives a mixed reference; background inside the outline
dilutes it; saturated pixels have clipped spectra (they are skipped unless you clear the box). A
detector offset (a nonzero reading where there is no light) ends up inside the reference, most of
all in dim regions; see [Data requirements](#data-requirements).

</details>

<details>
<summary><strong>2. Build reference spectra from fluorophore curves</strong></summary>

**When:** you have no single-dye regions, or want a starting point. Curves describe the dye alone;
filters, laser lines, detector gain and your sample change real spectra, so references measured on
your sample are usually closer (the tab says so too).

1. **Choose Extensions > Spectral Unmixing > Reference spectra...** and open the **From
   fluorophore curves** tab.
2. **Detector:** choose how the curves become one value per channel. Each curve is integrated over
   each channel's band.
   - **This image's channels** uses the open image's channel wavelengths, with band edges halfway
     between neighboring channel centers. If the line beside it says "No wavelengths found in this
     image's metadata or channel names", press **Edit wavelengths...** and type the center of each
     channel (the values are saved in the reference set, not in the image).
   - **ZEISS LSM 980, 32 channels (LUMIC profile, idealized)** uses LUMIC's built-in detector
     profile, whose box-shaped bands are an idealization, not a measured transmission curve.
3. **Curves:** check the curves to use. The list holds:
   - LUMIC's four bundled curves: EBFP2, EGFP, mCherry and mNeptune (from FPbase);
   - curves you added with **Add CSV curve...** (an emission curve in FPbase's CSV export format);
   - curves you downloaded with **Download from FPbase...** (below).
4. **Press Add selected as components.** If part of a curve falls outside the detector, the status
   line says how much (for example "mCherry: only 89 % of the curve falls inside the detector").
5. **Type a name in the Reference set: box and press Save.**

**Downloading a curve from FPbase.** Nothing is ever downloaded without these steps, and scripts
never download.

1. **Press Download from FPbase...** The window says: "Find and Download connect to
   https://www.fpbase.org. The first Find fetches FPbase's list of emission spectra (what you type
   is not sent); Download sends only the number of the spectrum you choose. Both are cached on this
   computer, and the run record notes the source address and date."
2. **Type a fluorophore name**, for example `DAPI` or `Alexa Fluor 568`, and **press Find**. The
   first search fetches FPbase's list of emission spectra (what you type is not sent; the list is
   searched on your computer).
3. **Select a match and press Download.** Only the FPbase spectrum number is sent. The status line
   says "Downloaded <name> from fpbase.org and cached it."

Downloaded and added curves are kept in `<project>/unmixing/spectra-cache/` (or
`~/.qupath-unmixing/spectra-cache` when no project is open); the tab shows the folder.

</details>

<details>
<summary><strong>3. Find spectra in the image (candidates and MCR-ALS)</strong></summary>

**When:** you do not know every spectrum in the sample, for example autofluorescence or an
unexpected dye.

1. **Choose Reference spectra...** and open the **Find in image** tab.
2. **Sample pixels from:** **Selected annotations** or **Whole image**. **Pixels:** how many to
   sample (default 50,000, at most 200,000; 20,000-100,000 is usually enough). A large whole image
   is sampled from random 512 x 512 tiles. The sample uses a fixed seed, so the same image, region
   and settings give the same candidates.
3. **Number of components:** how many spectra to find, including autofluorescence (default 4).
4. **Press Find candidates.** The extension finds the most distinct pixel spectra in the sample as
   starting points ([how](#concepts)) and adds them as components.
5. **Start from:** **Candidates found in the image** or **The checked components above** (for
   example curves or annotation references you want to adjust). **Press Refine with MCR-ALS**,
   which adjusts the starting spectra until abundances x spectra reproduce the sampled pixels.
6. **Check every result on the chart.** Rename each component after what it is, clear the check
   box of any that does not look like a real dye, and save the set.

Advanced settings:

- **Candidate search dimensions (2-8)** (default 4): how many dimensions the sampled spectra are
  reduced to before the most extreme ones are picked. Set it at least to the number of components
  you ask for. Higher finds more distinct candidates but is much slower.
- **Noise allowance (%)** (default 1.0): an offset, as a percentage of the brightest candidate's
  mean, added before candidates are ranked by how distinct they are. Raising it favors brighter
  candidates and keeps noisy, dim pixels from being picked; 0 ranks dim and bright candidates
  alike.
- **Maximum iterations** (default 50): the most refinement rounds MCR-ALS runs.
- **Stop when change below (%)** (default 0.1): MCR-ALS stops when a round improves the fit (the
  relative residual on the sampled pixels) by less than this percentage of its previous value.

The saved set records these settings and how MCR-ALS stopped.

**Pitfalls:** MCR-ALS finds spectra that *fit*, which is not proof that they are real dyes; the
answer depends on the starting spectra and the number of components. **Cancel** stops a running
search by restarting its Python process, which takes a few seconds.

</details>

<details>
<summary><strong>4. Unmix one image</strong></summary>

The steps follow the dialog from top to bottom. The script option each control sets is in
brackets (see [Scripting](#scripting)).

1. **Open the image and choose Extensions > Spectral Unmixing > Unmix images...**
2. **Reference set:** pick a set from the project, or **Browse...** for a file. **Edit...** opens
   it in Reference Spectra. The line below says how many components and channels it has.
3. **Normalize references:** **L1 (sum to 1)** is the default and the usual choice. **None (as
   stored)** and **L2 (length 1)** are LUMIC's other options. This sets what an abundance value
   means; see [Concepts](#concepts). (`normalization`)
4. **Unmix:** **Current image**.
5. **Region:** **Whole image**, or **Inside selected annotations** (the bounding box of the
   selected area annotations; pixels outside every annotation are written as 0). Unmixing only the
   tissue you need is the main way to save time on large images. (`region`)
6. **Planes:** shown only for z-stacks and time series: **Current plane** or **All z-slices and
   time points**. (`planes`)
7. **Output:** **New image with abundance channels (recommended)** or **Mean abundances as
   annotation measurements** (task 5). (`output`)
8. **Name:** of the new image; `{image}`, `{refs}` and `{date}` are filled in. Default
   `{image} [unmixed: {refs}]`. (`name`)
9. **Add a residual channel** (on by default; `residual`), **Copy annotations to the new image**
   (on; `copyAnnotations`), and **If an unmixed image already exists:** **Update it (old file
   kept)** or **Add another** (`existing`).
10. Optional: **expand Advanced** to set **Python processes** (`workers`; several processes unmix
    tiles side by side, help most above six components, and use about 0.3-0.7 GB of memory each)
    and **Pixels that cannot be fit:** **Write 0 and count them** (default) or **Leave them empty
    (NaN)** (`nanPolicy`).
11. **Read the Data check box** ([what each line means](#data-checks)). If it lists `[WARNING]`
    lines, read them and check **I have read the N warnings and want to run anyway**.
12. **Press Run.** The **Unmixing Progress** window opens.

<!-- TODO: Add screenshot of the Unmix Images dialog with a warning in the Data check and the acknowledgment box (render from a real QuPath, off-screen). -->

The **Unmixing Progress** window shows the tile count, elapsed time and an estimate of the time
left, the output file, **Show Python console** and **Cancel run**. Cancel asks first (**Stop run**
or **Keep running**); images already finished stay in the project, the image in progress is
discarded and its partial file deleted. When the run ends, **Open run record** shows `run.txt`.

**What you get:** a new project image, by default `<image> [unmixed: <reference set>]`, with one
32-bit channel per component (named after the components) plus `Residual`. The source image's
annotations are copied (only those inside the region, with their IDs and measurements; detections
are not copied). The new image starts with the source image's metadata, then gets **Unmixing
kind** (marks it as an unmixed output), **Unmixing source image**, **Unmixing source entry ID**,
**Unmixing reference set**, **Unmixing references**, **Unmixing references SHA-256**, **Unmixing
run**, **Unmixing LUMIC**, **Unmixing normalization**, **Unmixing residual**, **Unmixing region**
and **Unmixed with**, which point back to the source and the references. The file is a pyramidal,
losslessly compressed OME-TIFF in `<project>/unmixing/images/`. Run cell detection on it like on
any other image.

Running again with the same reference set and **Update it (old file kept)** updates that image to
the new file; the earlier file stays on disk, and the run record lists it as superseded.

</details>

<details>
<summary><strong>4a. Preview a small region first</strong></summary>

**Preview...** in Unmix Images unmixes one small region in memory and shows the result without
saving anything. It works in **Current image** mode, on the one selected area annotation, or on
the visible part of the viewer when nothing is selected, at most 1024 x 1024 pixels (a larger
region is cropped about its center). When it is off, hold the pointer over it: the tooltip says
why, for example "Preview is off: preview works on the current image; choose Current image."

![Unmixing Preview of three test bands: pure EGFP, pure mCherry and a mixture. Each pure band is bright only in its own panel, the mixed band shows in both, and the bottom line reads "Unresolved pixels: 0. Residual / signal over the region: 0.01 %"](images/Docs_Preview_SameRange.png)

*The **Unmixing Preview** window in QuPath 0.7 on Linux, on a synthetic test image with three
bands (pure EGFP, pure mCherry, a mixture), contrast **Percentile 0.5 to 99.5** and **Same range
for all components**.*

Each component and the residual get a grayscale panel with the value range it is shown over.
**Contrast** sets how values are scaled to gray. **Percentile 0.5 to 99.5** (the default) ignores
the darkest and brightest 0.5 % of pixels, so a few saturated pixels do not turn the rest of a
panel black; **Percentile 2 to 98** ignores more, for regions where saturation covers more than a
few pixels; **Minimum to maximum** uses the full range. Next to it, choose **Each panel its own
range** or **Same range for all components** (the residual always keeps its own). Contrast changes
only the display: the values under the pointer, saved images and run records are not affected.
Values under the pointer are shown in image pixel coordinates. The bottom line gives the number of
unresolved pixels and "Residual / signal over the region" (the [relative residual](#concepts), as
a percentage). **Preview again** reruns on the current selection; **Close** stops a preview that
is still running. The Preview uses exactly the same computation as a full run: on the test image
above, every pixel matched the saved output.

</details>

<details>
<summary><strong>5. Mean abundances as annotation measurements</strong></summary>

Choose **Output: Mean abundances as annotation measurements** to skip the new image. The region
switches to **Inside selected annotations** for the current image. For project images, choose
**Inside annotations of class** and a class (Run stays off until you do). Each annotation gets:

- `LUMIC: <component> mean abundance`, one per component, the mean over the annotation's pixels
  that could be fit;
- `LUMIC: Relative residual` (the relative residual over the annotation, as a fraction);
- `LUMIC: Unmixed pixels` and `LUMIC: Unresolved pixels`.

Each annotation is read in one piece, so its bounding box x channels must stay under 1 GiB as
32-bit values (about 2,900 x 2,900 pixels at 32 channels). A larger one is refused with a message
asking for a smaller annotation. In a floating-point image, a NaN value inside the annotation
makes this output fail for that annotation.

A mean abundance above zero does not by itself mean the dye is present: in noisy pixels an absent
component still gets small positive values ([why](#concepts)). Compare with an annotation on a
region known to lack that dye.

</details>

<details>
<summary><strong>6. Unmix a whole project</strong></summary>

1. **Open any image of the project and choose Unmix images...**
2. **Reference set:** and **Normalize references:** as in task 4.
3. **Unmix:** **Project images**. **Check the images in the list.** **Filter by name...** and
   **Metadata:** narrow the list; **Select all** and **Select none** act on the images shown.
   Images that are themselves unmixed outputs start unchecked and are never unmixed again.
4. **Region:** **Whole image**, or **Inside annotations of class** and a class (a selection
   cannot apply to many images).
5. **Name:** in Project images mode it must contain `{image}`, or the new images would share one
   name.
6. **Read the Data check**, which covers every checked image. Refused images are skipped; Run
   stays available for the rest. If the check lists warnings, check **I have read the N warnings
   and want to run anyway**. You do this for every run; it is never remembered.
7. **Press Run.** One run, one run ID, one record. A failing image is recorded as failed and the
   next one runs. The progress window ends with one line per image: `[OK]`, `[SKIP]` (with the
   reason), `[FAIL]` or `[STOP]`, and counts of done, failed and skipped.

To check images without running anything, open the dialog, read the Data check, and close it;
**Copy report** puts the check on the clipboard. The dialog remembers whether you last used
Current image or Project images.

</details>

<details>
<summary><strong>7. Repeat a run with a script</strong></summary>

There are three ways to replay a run, all through the same code as the dialog:

- **Create script...** in Unmix Images opens the **Unmixing Project Script** window: a script that
  runs the same data check and then unmixes the same images with the same settings. **Copy**,
  **Save to project** (to `<project>/unmixing/scripts/unmix_project_<stamp>.groovy`) or **Open in
  Script Editor**. Run it **once** with **Run**, not **Run for project**: it handles every image
  itself (if run per image, only the first call does the work).
- Each run folder holds `rerun.groovy`, which replays that run with the run's own copy of the
  reference set and the run's settings (so it updates the same output images when the run used
  **Update it (old file kept)**).
- Each unmixing adds a step **Spectral unmixing (LUMIC)** to the source image's **Workflow**
  history, which repeats the unmixing of that image with the run's copy of the references.

Both scripts also run headless: `QuPath script -p "<project.qpproj>" "<script file>"`.

Safe to edit in a generated script: the list of image names, the reference file, and the option
values (see [Scripting](#scripting)). The header records the LUMIC version, the reference file's
SHA-256 and the citation.

In current-image mode with **Inside selected annotations**, a selection cannot be scripted, so
Create script writes a whole-image script and says so.

</details>

<details>
<summary><strong>8. Look back at earlier runs</strong></summary>

**Extensions > Spectral Unmixing > Run history...** opens the **Unmixing Run History** window. It
lists every run of the project, newest first, with **Started (local)**, **Images**, **Reference
set**, **Comps**, **Norm**, **LUMIC** and **Outcome**. **Filter** keeps runs with that text in any
column; **Show runs for this image only** keeps runs that read or wrote the open image. Selecting
a run shows its `run.txt`. The buttons:

- **Open run folder** opens the run's folder in your file browser.
- **Show rerun script** shows the run's `rerun.groovy`.
- **Load its reference set** opens Reference Spectra with the run's copy of the references.
- **Copy details** copies the run's record to the clipboard.

What the records hold is under [Reproducibility](#reproducibility).

</details>

<details>
<summary><strong>9. Read the Python console</strong></summary>

**Extensions > Spectral Unmixing > Python console** shows the messages from the Python side, one
prefix per process (`[Unmixing Python w0]`, `w1`, ...). Normal output includes `LUMIC 0.1.0
loaded` when a process starts. A failure shows a Python error and traceback; error messages in
the other windows end with "Details: Extensions > Spectral Unmixing > Python console." **Clear**,
**Auto-scroll** and **Save to file...** (default name `unmixing_python_console.log`) are at the
top. Attach the saved file to a bug report. The same lines also go into the run's `run.log`.

</details>

</details>

<a id="data-checks"></a>
<details>
<summary><strong>The data check: Refused, Warning, Note</strong></summary>

Before every run, in the dialog and in scripts, each image is compared with the reference set and
with the other images. Each line has a tag:

- **`[REFUSED]`**: the image is skipped. The rest of a project run continues.
- **`[WARNING]`**: the image runs, but check the result. In the dialog, you must check the
  acknowledgment box first. In scripts, warnings do not stop the run unless the option
  `failOnWarnings: true` is set.
- **`[NOTE]`**: information only.
- **`[OK]`**: the images that pass every check.

The run record keeps the same lines with a code (E for refused, W for warning, I for note), so
records can be searched.

| Code | Tag | Rule |
|---|---|---|
| E1 | Refused | RGB image. Unmixing needs one channel per detector band. |
| E2 | Refused | Fewer than two channels. |
| E3 | Refused | The image's channel count differs from the reference set's. "References must have the same channels, in the same order, as the image." |
| E4 | Refused (every image) | The reference set cannot be read, has a component that is all zeros, or has more components than the images have channels. |
| E5 | Refused | The image cannot be read, or there is not enough free disk space (about twice the uncompressed output, counting the earlier images of the same run). |
| E6 | Refused | The output file path would be longer than 240 characters. Move the project to a shorter folder (the image and set names in the file name are already cut to 60 and 30 characters). |
| W1 | Warning | A channel's wavelength differs from the reference set's: by more than half the reference's band width, or 5 nm when the set has no band widths. The first differing channel is named, with a count. |
| W2 | Warning | Channel names differ from those of the image the reference set was measured on. |
| W3 | Warning | Channel names or order differ from most images in the run. |
| W4 | Warning | No pixel size, or a pixel size more than 2 % away from most images'. Unmixing is per pixel; this matters later for cell sizes. |
| W5 | Warning | Bit depth differs from most images, or the pixel type differs from the image the reference set was measured on. |
| W6 | Warning | More than 0.1 % of sampled pixels are at the maximum value of the pixel type (65535 for 16-bit). Saturated pixels do not follow the linear model, so their abundances are wrong. |
| I1 | Note | Wavelengths unknown for the image or the set; only the channel count was checked. |
| I2 | Note | The image has z-slices or time points; says whether only the current plane or every plane is unmixed. |
| I3 | Note | More than six components: LUMIC uses its slower solver; expect several times longer runs. More Python processes help. |

**Where wavelengths come from.** QuPath stores channel names and colors, not wavelengths. The
check reads each channel's emission wavelength from the file's OME metadata when Bio-Formats
provides it, otherwise a number in the channel name (exactly one "NNN nm" per name). Otherwise
the image gets I1.

**The saturation sample** (W6, integer pixel types only) reads part of the first z-slice and time
point to stay fast: the lowest pyramid level with at least 1 million pixels, or, for an image
without a pyramid, about 4 million pixels of full-resolution tiles spread across it. Saturation
concentrated in a small area (one bright cell) can fall between the sampled tiles. "Saturated"
means the maximum of the pixel type, so data from a 12-bit detector saved as 16-bit (saturating at
4095) is not detected; check such images yourself. The record names what was sampled.

The dialog adds `[NOTE]` lines of its own, for example when an image already has an unmixed
image that will be updated or added to.

</details>

<a id="data-requirements"></a>
<details>
<summary><strong>Data requirements</strong></summary>

- **One channel per detector band** (a lambda stack), at least two channels. Not an RGB image,
  and not an image the microscope software already unmixed.
- **References with the same channels, in the same order** as the image, ideally recorded with
  the same detector settings (gain, laser power, pinhole). QuPath does not see those settings, so
  the check cannot compare them.
- **No saturated pixels** where it matters. LUMIC does not check for saturation; the data check
  warns on a sample.
- **No detector offset.** Unmixing assumes a pixel with no light reads 0 in every channel. The
  extension does not subtract a dark level or offset. An offset adds to every abundance and to the
  residual, and annotation references measured on dim regions include it. Acquire with the offset
  at zero, or subtract it before unmixing.
- **Z-stacks and time series:** the dialog offers the current plane or every plane; scripts unmix
  every plane unless `planes: 'current'` is set.
- **File formats:** anything QuPath opens. A CZI file is read by QuPath (through Bio-Formats), not
  by LUMIC's own CZI reader.

</details>

<a id="concepts"></a>
<details>
<summary><strong>Concepts</strong> (plain language, with sources)</summary>

**Linear mixing model.** A pixel's signal in each detector channel is the sum, over the dyes
present, of that dye's spectrum times how much of it is there, plus noise (Zimmermann 2005;
Dickinson et al. 2001). It fails for saturated pixels and with a detector offset that is not
subtracted. With energy transfer between dyes (FRET), the fit still works, but a donor's energy
appears as acceptor abundance.

<details>
<summary>Formula</summary>

For a pixel with measured channel values x (one per channel c) and K components with reference
spectra s_k:

x_c ≈ Σ_k a_k · s_k,c, with every abundance a_k ≥ 0.

</details>

**Nonnegative least squares (NNLS).** LUMIC finds the abundances that reproduce the pixel best,
in the least-squares sense, without letting any go below zero, because a negative amount of dye is
not physical (Lawson and Hanson 1995). Two consequences: unmixing a downsampled image is not the
same as downsampling an unmixed one, because the zero limit is not linear; and in noisy pixels a
component that is absent still gets small positive abundances, because noise that would push it
below zero is clipped. Its mean over a region is therefore above zero, more so in dim regions, so
judge presence against a region known to lack that dye, not against zero. Up to six components
LUMIC uses a fast solver; above six, a per-pixel solver that gives the same results more slowly.

**Normalization and the abundance scale.** An abundance has no fixed unit; it is measured against
the reference spectrum's own scale. Before the fit, each reference is scaled:

- **L1 (sum to 1)**, the default: each reference sums to 1 over its channels. Then an abundance is
  the part of the pixel's detected signal, summed over all channels, that the fit assigns to that
  component (exactly so only where the residual is small). It is in the image's intensity units
  times channels, and it can be compared between components and between reference sources *as
  detected signal*. It is not the amount of dye: dyes differ in brightness, in excitation at your
  laser lines and in detector response.
- **None (as stored)**: an abundance of 1 means as bright as the reference as stored. That has a
  physical meaning only for annotation references (1 = that region's mean); curve references are on
  an arbitrary scale and MCR-ALS references are stored L1-normalized.
- **L2 (length 1)**: each reference has length 1; the abundance is the signal along that spectrum.

Normalization changes the scale of each abundance map, not the separation: the fitted spectra,
and so the residual, are the same. Compare abundances only between runs made with the same
references and normalization; both are in every run record.

<details>
<summary>Why L1 gives "signal summed over channels"</summary>

With L1, Σ_c s_k,c = 1 for every component. Summing the model over channels:
Σ_c x_c ≈ Σ_k a_k · Σ_c s_k,c = Σ_k a_k. So, where the fit is good, the abundances split the
pixel's total signal among the components, and a_k is the part of the total signal that belongs
to component k.
LUMIC's documented workflow also normalizes references with L1.

</details>

**Residual.** What the references cannot explain in a pixel. The `Residual` channel is the root
mean square over channels of the difference between the measured spectrum and the fitted one, in
the image's intensity units. A high residual means a missing component, a wrong reference,
saturation, or misregistered channels. The residual is per channel, while an L1 abundance is
summed over channels, so compare the residual with the pixel's per-channel intensity, not with an
abundance.

The *relative residual* (in run records, the Preview and the measurements output) is
‖measured − fitted‖ / ‖measured‖ over a whole region, a ratio of root-sum-of-squares (L2) norms:
0.01 means the unexplained part is 1 % of the size of the measured signal. Bright pixels dominate
it, so a poor fit in dim tissue barely moves it. The Preview shows it as a percentage; run records
and the `LUMIC: Relative residual` measurement store it as a fraction (0.01 = 1 %).

<details>
<summary>Formula</summary>

Residual at one pixel, with C channels and the fitted abundances a_k:
r = sqrt( (1/C) · Σ_c (x_c − Σ_k a_k · s_k,c)² ).

Relative residual over a region with pixels X (pixels x channels), abundances A and references S:
‖X − A·S‖ / ‖X‖ (Frobenius norms). Pixels that could not be fit are left out.

</details>

**Unresolved pixels.** Pixels the solver returned no answer for, and pixels with a non-finite
value in any channel. With the default **Write 0 and count them**, an unresolved pixel gets
abundance 0, and the count goes in the run record. Its residual is the whole pixel when the solver
failed, and 0 when the input itself was not finite. With **Leave them empty (NaN)**, they are NaN
in every output channel. Pixels that are zero in every
channel (including pixels outside the chosen annotations) get abundance 0 and residual 0 without
a fit.

**Detector channels (bands).** A reference spectrum is one value per band, so it only fits the
same bands. A reference made on another microscope, or with other detector settings, does not
transfer.

**Candidate search.** LUMIC reduces the sampled pixel spectra to a few dimensions (the *candidate
search dimensions*) and takes the most extreme ones, the corners of the cloud of points, as
candidates, the idea behind essential spectral pixels (Ghaffari et al. 2019). From those corners
it picks the requested number of most distinct spectra by a purity ranking as in SIMPLISMA (Windig
and Guilment 1991); the noise allowance keeps it from picking dim, noisy pixels. Higher dimensions
find more candidates but take much longer, so the extension caps them at 8.

**MCR-ALS** (multivariate curve resolution by alternating least squares) starts from rough
spectra and alternately solves for abundances and spectra, both nonnegative, until the fit stops
improving. It finds spectra from the data itself, but the answer depends on the starting spectra
and the number of components, so review the result (Tauler 1995; de Juan and Tauler 2006). LUMIC
returns the best iteration it found (the lowest relative residual on the sampled pixels), not
simply the last one. The extension normalizes spectra with L1 during MCR-ALS; the scale used for
unmixing is set later, by the normalization choice.

#### Sources

- Zimmermann T. Spectral Imaging and Linear Unmixing in Light Microscopy. In: *Microscopy Techniques*, Advances in Biochemical Engineering/Biotechnology, Springer, 2005, pp. 245-265. https://doi.org/10.1007/b102216
- Dickinson ME, Bearman G, Tille S, Lansford R, Fraser SE. Multi-spectral imaging and linear unmixing add a whole new dimension to laser scanning fluorescence microscopy. *BioTechniques* 31:1272-1278 (2001). https://doi.org/10.2144/01316bt01
- Lawson CL, Hanson RJ. *Solving Least Squares Problems*. SIAM, 1995 (reprint). https://doi.org/10.1137/1.9781611971217
- Tauler R. Multivariate curve resolution applied to second order data. *Chemometrics and Intelligent Laboratory Systems* 30:133-146 (1995). https://doi.org/10.1016/0169-7439(95)00047-X
- Windig W, Guilment J. Interactive self-modeling mixture analysis. *Analytical Chemistry* 63:1425-1432 (1991). https://doi.org/10.1021/ac00014a016
- Ghaffari M, Omidikia N, Ruckebusch C. Essential Spectral Pixels for Multivariate Curve Resolution of Chemical Images. *Analytical Chemistry* 91:10943-10948 (2019). https://doi.org/10.1021/acs.analchem.9b02890
- de Juan A, Tauler R. Multivariate Curve Resolution (MCR) from 2000: Progress in Concepts and Applications. *Critical Reviews in Analytical Chemistry* 36:163-176 (2006). https://doi.org/10.1080/10408340600970005

</details>

<a id="reproducibility"></a>
<details>
<summary><strong>Reproducibility: what a run leaves behind</strong></summary>

Everything goes under `<project>/unmixing/`:

```
references/<name>.json                     reference sets saved in this project
images/<image>__<set>__<run ID>.ome.tif    unmixed images (never overwritten)
runs/index.tsv                             one line per finished run
runs/<run ID>/run.json                     the full record, machine-readable
runs/<run ID>/run.txt                      the same record for people
runs/<run ID>/run.log                      timestamped events and Python messages
runs/<run ID>/references.json              a copy of the reference set used
runs/<run ID>/rerun.groovy                 replays this run
scripts/unmix_project_<stamp>.groovy       scripts saved from Create script
spectra-cache/                             downloaded and added curves
.temp/                                     working files, deleted after each run
```

A run ID looks like `20261202-134950-3c6797` (date, time, a short code). Without a project, the
same layout goes in an `unmixing` folder next to the image.

The record holds: status (`complete`, `partial`, `failed`, `canceled`) and what started the run
(dialog, script, generated script, rerun); the extension, LUMIC, QuPath and Java versions and the
operating system; the reference set's name, file, SHA-256 fingerprint, component names and
wavelengths, and its copy; the settings (normalization, residual, unfit pixels, planes and, for
the current plane, its `z` and `t`, region and region class, output, tile size, Python processes,
solver); the Python, numpy, scipy and scikit-learn versions of the Python processes; every
data-check line; and for each image its size, channels, pixel
size, outcome, output file and entry, tile count, time, counts of solved, all-zero and unresolved
pixels, the relative residual, a SHA-256 of the computed pixel values, and what the saturation
sample read. When the reference set used curves downloaded from FPbase, the record names the
address, the download date and the cache folder, and `run.txt` credits FPbase.

The annotation IDs of a region drawn from selected annotations are in the run's `rerun.groovy` and,
in short form, in the output image's **Unmixing region** metadata, not in `run.json`.

The pixel hash makes a replay checkable: `rerun.groovy`, the generated script and the workflow
step all gave the same hash as the original run in our tests, on the same computer. On another
computer or operating system the last bits of the values, and so the hash, may differ; compare
the images within a tolerance there.

**Not recorded:** detector gain, laser power, pinhole and offset, which QuPath does not see. The
full list of Python package versions is fixed by the lockfile of the extension release named in
the record (a development build, `-SNAPSHOT`, names no fixed release).

Each saved reference set also records how it was made (from annotations, curves or candidates),
the image and annotations it came from, and the LUMIC version, inside LUMIC's own file format.

</details>

<a id="scripting"></a>
<details>
<summary><strong>Scripting</strong></summary>

Everything the windows do goes through one class, `qupath.ext.unmixing.scripting.UnmixingScripts`,
so a script gives the same result as the dialog. Reference sets are named by file: an absolute
path, or a name resolved in `<project>/unmixing/references/` and then the project folder (`.json`
may be left off).

Script it when the same reference set and settings must be applied to many projects, or when
unmixing is one step of a larger analysis script (unmix, then detect cells, then export). For one
project, the dialog's **Create script...** writes the script for you (task 7).

**Worked example:** build references from two bundled curves on the image's own channel
wavelengths, check the project, and unmix every image.

Before you run it:

1. Open the project, and open one lambda stack whose channel wavelengths QuPath can read (OME
   emission wavelengths, or channel names like `510 nm`). Without wavelengths, replace `'image'`
   with `'profile:980_32ch'` or `'centers:415,424,433,...'` (one center per channel, in nm).
2. Set up the Python environment first (**Extensions > Spectral Unmixing > Set up Python
   environment...**). A script that needs it builds it without asking, and the Script Editor shows
   nothing while the environment (about 700 MB) is built.

```groovy
import qupath.ext.unmixing.scripting.UnmixingScripts

// 1. A reference set from LUMIC's bundled curves, integrated over this image's channel bands.
//    Saved as <project>/unmixing/references/egfp_mcherry.json; overwrite: true replaces the
//    file left by an earlier run of this script (each run record keeps its own copy).
def refs = UnmixingScripts.referencesFromLibrary(
        ['bundled:EGFP', 'bundled:mCherry'], 'image', 'egfp_mcherry', getCurrentImageData(),
        [overwrite: true])
println refs

// 2. The data check over every image that is not already an unmixed output, without unmixing.
println UnmixingScripts.check(getProject(), null, 'egfp_mcherry').toText()

// 3. Unmix every image that is not already an unmixed output.
def batch = UnmixingScripts.unmixProject(getProject(), null, 'egfp_mcherry', [normalization: 'L1'])
println batch
```

Run it once with **Run** in the Script Editor (not **Run for project**). On three 32-channel test
images, one of them deliberately given 31 channels, it printed (path shortened):

```
/.../project/unmixing/references/egfp_mcherry.json
[REFUSED] c_31ch.ome.tif: the image has 31 channels but the reference set has 32. References must have the same channels, in the same order, as the image.
[OK] 2 images pass every check.
Unmixed 2 of 3 images (0 failed, 1 skipped). Run 20261202-152058-c8126b
[OK]   a_32ch_ome.ome.tif -> a_32ch_ome.ome.tif [unmixed: egfp_mcherry]: 1 tiles, relative residual 9.365e-05
[OK]   b_32ch_names.ome.tif -> b_32ch_names.ome.tif [unmixed: egfp_mcherry]: 1 tiles, relative residual 9.365e-05
[SKIP] c_31ch.ome.tif: refused by the data check: the image has 31 channels but the reference set has 32. References must have the same channels, in the same order, as the image.
```

The new images appear in the project, and the run folder is `unmixing/runs/<run ID>/`. Scripts do
not warn when part of a curve falls outside the detector (the window does); the share inside is
saved as `detector_coverage` in the reference file.

#### Methods

| Method | What it does |
|---|---|
| `check(project, imageNames, references)` | The data check, no unmixing. `imageNames` null = every image that is not an unmixed output. Returns a report; `.toText()` gives the readable form. |
| `checkImage(project, entry, imageData, references, planes)` | The data check for one open image, as the dialog shows it. |
| `unmixImage(imageData, references, options)` | Unmixes one image of the current project into a new entry. With `region: 'annotations'`, the selected area annotations set the region. Returns the outcome; a failed run throws. |
| `unmixEntry(project, entry, imageData, references, options, regionAnnotations)` | The same for a given project entry (used by `rerun.groovy`). |
| `unmixProject(project, imageNames, references, options)` | Unmixes project images under one run. `imageNames` null = every image that is not an unmixed output. Returns every image's outcome and the run status. |
| `unmixAnnotation(imageData, annotation, references, options)` | Mean abundances of one area annotation as its measurements; returns them. |
| `preview(project, imageData, references, options, box, annotation)` | Unmixes one region of at most 1024 x 1024 pixels in memory and returns the bands; writes nothing. |
| `projectScript(project, imageNames, references, options)` / `saveProjectScript(project, script)` | The Create script text, and saving it to `unmixing/scripts/`. |
| `referencesFromAnnotations(imageData, annotations, name, options)` | Reference set from annotations. Options: `grouping` (`auto`, `class`, `annotation`; default `auto` = per class when every annotation has one, else per annotation), `brighterHalf` (false), `skipSaturated` (true), `overwrite` (false). |
| `referencesFromLibrary(curves, detector, name, imageForDetector, options)` | Reference set from curves. `curves`: `bundled:<name>` (EBFP2, EGFP, mCherry, mNeptune), `fpbase:<id>` (already downloaded; the id is the "spectrum N" shown in the Download from FPbase list, for example `fpbase:223` for DAPI; scripts never download) or `csv:<path>`. `detector`: `profile:980_32ch`, `image` (needs `imageForDetector`) or `centers:<nm>,<nm>,...`. Options: `overwrite`. |
| `referencesFromCandidates(imageData, regions, components, options)` | Candidates + MCR-ALS. `regions` empty or null = whole image. Options: `name`, `names` (list), `samplePixels` (50000, at most 200000), `npc` (4, from 2 to 8), `noisePercent` (1.0), `maxIterations` (50), `tolPercent` (0.1), `mcrNorm` (L1), `seed` (0), `refine` (true), `z`, `t` (0), `overwrite` (false). |

The three `referencesFrom...` methods return the path of the file written. A `name` is saved as
`<project>/unmixing/references/<name>.json`, or give an absolute path ending in `.json`.

**Unmixing options** (a Groovy map; an unknown key or value is an error, so a typo never passes
silently). Defaults in bold.

| Key | Values |
|---|---|
| `normalization` | **`L1`**, `L2`, `none` |
| `residual` | **`rms`** (intensity units), `relative` (per pixel, ‖residual‖ / ‖pixel‖), `none` (no residual channel) |
| `nanPolicy` | **`zero`**, `nan` (unresolved pixels) |
| `planes` | **`all`**, `current` (with `z`, `t`, default 0) |
| `region` | **`image`**, `annotations` (the selected area annotations, or with `regionClass` every area annotation of that class) |
| `regionClass` | a class name; **empty** |
| `output` | **`image`**, `measurements` (needs `region: 'annotations'`) |
| `name` | **`{image} [unmixed: {refs}]`**; `{image}`, `{refs}`, `{date}` are filled in |
| `copyAnnotations` | **`true`**, `false` |
| `existing` | **`update`**, `add` |
| `workers` | Python processes; **`0`** = the preference (a number you give is used as given, without the free-memory check) |
| `failOnWarnings` | **`false`**, `true` (stop when the data check has warnings) |
| `trigger` | what started the run, for the record; set by the extension |

Note the one difference from the dialog: scripts default to every plane, the dialog to the
current plane.

</details>

<a id="settings"></a>
<details>
<summary><strong>Settings and preferences</strong></summary>

Under **Edit > Preferences > Spectral Unmixing**:

| Preference | Default | Meaning |
|---|---|---|
| Python environment location | blank (`~/.local/share/appose`) | Folder the Python environment is built under. Set it when your home folder has a quota; the package downloader's cache stays in the home folder regardless. Takes effect after restarting QuPath, or at once with **Set up Python environment... > Rebuild environment**. The old environment is left alone; you are asked about removing it only after the new one works. |
| Python processes | 0 | How many Python processes unmix at once. 0 = automatic: half the CPU cores, at most 4, and fewer when free memory is short (about 450 MB is allowed per process). A number you set yourself, here, under **Advanced** in Unmix Images (which starts at the automatic count), or as `workers` in a script, is used as given. The first process stays running; extra ones stop after a job. |

The dialogs also remember your last choices (reference set, normalization, scope, region, planes,
output, name, residual, copying annotations, existing-image policy, unfit pixels, and the
Reference Spectra tab settings). The acknowledgment of warnings is never remembered.

</details>

<a id="limitations"></a>
<details>
<summary><strong>Limitations</strong></summary>

- **LUMIC 0.1.0 is Alpha** by its authors' own label. Results and its interface may change between
  versions. The extension pins one exact version; a new LUMIC means a new extension release and a
  new citation record.
- **Platforms.** Tested inside QuPath on Linux only. On Windows the automated tests pass, but the
  extension has not yet been run inside QuPath there. Apple-silicon Macs are untested. Intel Macs
  are not supported.
- **Few bundled curves.** Four proteins (EBFP2, EGFP, mCherry, mNeptune) and one detector profile,
  an idealized ZEISS LSM 980 32-channel set whose box-shaped bands are not a measured transmission
  curve. No DAPI or Alexa dyes offline: download them from FPbase once, add your own CSV, or
  measure references on your sample.
- **Speed above six components.** Measured on a synthetic 4096 x 4096 x 32-channel 16-bit
  OME-TIFF without a pyramid, Linux, 16 cores, L1. Whole run, including starting Python, the data
  check and writing; measured before 0.1.0's faster saturation sample, which now saves about 12 s
  of each total on this file:

  | Components | 1 Python process | 4 Python processes |
  |---|---|---|
  | 4 | 77 s | 49 s |
  | 8 | 636 s | 235 s |

  The unmixing pass (reading tiles and unmixing them) took 3.0 µs per pixel at 4 components and
  34.5 µs at 8 with one process. Scaled to a 10,000 x 10,000 plane, that pass alone is about 5
  minutes (4 components) and about 58 minutes (8 components) with one process, and writing the
  pyramid adds roughly a minute; estimates, not measurements. Real images and other computers
  differ.
- **Candidate search** is capped at 8 dimensions and 200,000 sampled pixels.
- **Mean abundances as measurements** reads each annotation in one piece (limit 1 GiB of 32-bit
  values for its bounding box x channels).
- **Saturation** is checked on a sample of the first plane, so a small saturated spot can be
  missed, and only at the pixel type's maximum (a 12-bit detector saved as 16-bit is not checked).
- **No offset subtraction.** A detector offset biases every abundance; see Data requirements.
- **Disk:** outputs are 32-bit; see the README for sizes.
- **Not recorded:** detector settings QuPath cannot see; Python package versions (`null` in 0.1.0
  records).

</details>

<a id="troubleshooting"></a>
<details>
<summary><strong>Troubleshooting</strong></summary>

**"Run is off: ..."** under the buttons in Unmix Images always says why, for example "choose a
reference set.", "check the box to confirm you have read the warnings.", "the name must contain
{image}, or the new images would share one name.", "every selected image is refused by the data
check." or "a run is in progress (see Unmixing Progress)." When **Preview...** or **Create
script...** is off, its tooltip gives the reason the same way.

**"the image has N channels but the reference set has M. References must have the same channels,
in the same order, as the image."** The reference set was made for another detector setup. Build
references on this image (annotations or curves with **This image's channels**).

**The environment does not build** ("Setup failed: ..."). It needs an internet connection, about
700 MB of disk at the location shown, and room in your home folder for the package downloader's
cache of downloaded packages (it stays there whatever the location preference says). Check the
disk space in both places, and proxies or firewalls on institutional networks. Use **Rebuild
environment** to start clean, or set another **Python environment location**. Send the Python
console text with a bug report.

**"Could not download ... from fpbase.org: ... Check the connection, or add a CSV curve
instead."** FPbase is unreachable from this computer. Bundled and already cached curves still
work offline. Export the curve as CSV from fpbase.org on another computer and use **Add CSV
curve...**.

**"FPbase spectrum ... is not downloaded yet."** in a script. Scripts never connect to the
internet. Download it once in **Reference spectra... > From fluorophore curves > Download from
FPbase...**.

**"The sampled pixels vary in fewer than N independent directions ... Lower the candidate search
dimensions ..."** The sample has fewer distinct spectra than the search dimensions. Lower
**Candidate search dimensions**, or sample a region with more distinct spectra.

**"One component per class needs a class on every annotation."** Classify the annotations, or
choose **One component per annotation**.

**"the output file path would be N characters long (limit 240)."** Windows limits path lengths.
Move the project to a shorter folder; the image and set names in the file name are already cut
to 60 and 30 characters.

**"Not enough disk space for ..."** Free space in the project folder or unmix a region. The check
asks for about twice the uncompressed output.

#### Errors in scripts

| Message | Cause | Fix |
|---|---|---|
| "Unknown option(s) ..." | An option key is misspelled | The message lists the known keys |
| "Option ... must be one of ..., not ..." | An option value is misspelled | Use a value from the options table |
| "A reference set named ... already exists. Choose another name, or replace it." | A `referencesFrom...` call ran again with the same name | Add `overwrite: true` to its options, or choose a new name |
| "No wavelengths found in this image's metadata or channel names. Use 'centers:...' or 'profile:980_32ch'." | Detector `'image'` on an image without wavelengths | Use `centers:` with one value per channel, or the profile |
| "detector 'image' needs an image." | No image open | Open the image first |
| "Open a project, or give a full path ending in .json." | No project open | Open the project, or give an absolute `.json` path |
| `NoSuchFileException` naming `unmixing/references/...` | The reference set name is misspelled, or the set is in another project | Check the name in `<project>/unmixing/references/`; `check(...)` reports the path it tried |
| "Select at least one area annotation, or choose Whole image." | `region: 'annotations'` with nothing selected | Select area annotations, or add `regionClass` |
| "For several images, the region must be the annotations of a class (regionClass)." | `region: 'annotations'` in `unmixProject` without a class | Add `regionClass: '<class>'` |
| "output 'measurements' needs region 'annotations': ..." | `output: 'measurements'` alone | Add `region: 'annotations'` |

**A run is slow.** Unmix only the annotations you need, raise **Python processes** under Advanced
(most useful above six components), and look at the [Limitations](#limitations).

**Abundance looks wrong in bright areas.** Check the data check for W6 (saturation) and the
`Residual` channel: high residual marks pixels the references cannot explain.

**Filing a bug.** Issues: https://github.com/uw-loci/qupath-extension-unmixing/issues (questions
about the method itself: https://github.com/CCI-GU-Sweden/lumic/issues). In **Run history...**,
select the run and press **Copy details**, then paste the text into the issue (or attach `run.txt`
from **Open run folder**), and attach the saved Python console text. Reports land in a
public issue, so remove anything private from paths first.

</details>

<a id="citing"></a>
<details>
<summary><strong>Citing</strong></summary>

- **LUMIC** (always): the Zenodo record of the version in your run record. For LUMIC 0.1.0: Gupta K, Vitale R, Camacho R. *Lumic: Linear Unmixing for Microscopy*, version 0.1.0. Zenodo, 2026. https://doi.org/10.5281/zenodo.24505172
- **FPbase**, when references came from fluorophore curves: Lambert TJ. FPbase: a community-editable fluorescent protein database. *Nature Methods* 16, 277-278 (2019). https://doi.org/10.1038/s41592-019-0352-8. FPbase also asks you to attribute the original authors of each spectrum you used; each protein's FPbase page names its primary reference.
- **QuPath**: Bankhead P, Loughrey MB, Fernández JA, et al. QuPath: Open source software for digital pathology image analysis. *Scientific Reports* 7, 16878 (2017). https://doi.org/10.1038/s41598-017-17204-5

- **This extension** (optional, for the workflow): Spectral Unmixing (LUMIC) for QuPath, version [x], LOCI, University of Wisconsin-Madison. https://github.com/uw-loci/qupath-extension-unmixing
- **Methods used for found spectra**, when you used Find in image: Ghaffari et al. 2019, Windig and Guilment 1991, Tauler 1995 (full references under [Concepts](#concepts)).

A methods paragraph to adapt (fill in the bracketed parts from `run.txt` and the reference set):

> Lambda stacks ([detector, number of channels, wavelength range]) were unmixed in QuPath
> [version] (Bankhead et al. 2017) with the Spectral Unmixing extension [version], which runs
> LUMIC [version] (Gupta, Vitale and Camacho 2026). Abundances were fit per pixel by nonnegative
> least squares against [number] reference spectra ([names]), [measured as the mean spectrum of
> single-dye regions / integrated from FPbase emission curves (Lambert 2019; spectrum IDs [..],
> retrieved [date]) / found in the image with essential spectral pixels and SIMPLISMA (Ghaffari
> et al. 2019; Windig and Guilment 1991) and refined by MCR-ALS (Tauler 1995)], with [L1]
> normalization, over [the whole image / annotations of class X]; [no offset was subtracted / an
> offset of N was subtracted]. The run record ([run ID]) reports a relative residual of [value].

</details>

<a id="glossary"></a>
<details>
<summary><strong>Glossary</strong></summary>

| Term | Meaning |
|---|---|
| **Abundance** | How much of a component's signal the unmixing assigns to a pixel, on the scale set by the normalization (with L1: detected signal summed over channels). Not a dye concentration. Never negative. |
| **Abundance map** | An image channel holding one component's abundance at every pixel. |
| **Candidate spectrum** | A spectrum found in the image itself as a possible component, before you accept it. |
| **Component** | One thing whose light you want to separate: a dye, a fluorescent protein, or autofluorescence. Each gets its own channel in the result. |
| **Data check** | The comparison of each image with the reference set and with the other images before a run. Lines are Refused, Warning or Note. |
| **Detector channel** | One narrow wavelength band recorded as one image channel. Also called a band. |
| **Lambda stack** | An image with one channel per detector band, covering the emission range. |
| **MCR-ALS** | A method that improves rough spectra by fitting them to the image's own pixels. |
| **NaN** | "Not a number": an empty value, used for unresolved pixels when you choose **Leave them empty (NaN)**. |
| **Normalization** | How reference spectra are scaled before unmixing (None, L1, L2). Changes the scale of abundances, not the separation. |
| **Reference spectrum** | How bright one component is in each detector channel. A **reference set** (one file) holds one reference spectrum per component. |
| **Relative residual** | Over a region: the size of what the references leave unexplained divided by the size of the signal. |
| **Residual** | The part of a pixel's measured signal the reference spectra cannot explain. Near zero means a good fit. |
| **Run record** | The folder a run leaves in the project: settings, versions, a copy of the references, the data check, outcomes and a replay script. |
| **Unresolved pixel** | A pixel the solver could not fit, or one with a non-finite value (such as NaN); written as 0 (default) or NaN and counted in the run record. |

</details>
