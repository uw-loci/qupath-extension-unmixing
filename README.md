# QuPath Extension: Spectral Unmixing (LUMIC)

Spectral (lambda-stack) unmixing in QuPath. The unmixing itself is done by
[LUMIC](https://github.com/CCI-GU-Sweden/lumic) (Linear Unmixing for Microscopy) from the Centre
for Cellular Imaging, University of Gothenburg; please [cite LUMIC](#how-to-cite) when you
publish. The extension also corrects crosstalk between the channels of filter-based scans.

**Contents:** [What it does](#what-it-does) - [What it can and cannot unmix](#what-it-can-and-cannot-unmix) -
[Status](#status) - [Installation](#installation) - [Quick start](#quick-start) -
[Documentation](#documentation) - [About LUMIC](#about-lumic) - [How to cite](#how-to-cite) -
[Getting help](#getting-help) - [Building from source](#building-from-source) - [License](#license)

## What it does

A spectral detector records many narrow wavelength bands, and overlapping dyes put light in all of
them. Unmixing uses one *reference spectrum* per dye, fluorescent protein or autofluorescence (a
*component*) to split each pixel into one channel per component, its *abundance map*, plus a
*residual* channel for the part of each pixel that no mix of the references can explain. This
extension:

- **Builds reference spectra** three ways: from annotations drawn on single-dye regions, from
  fluorophore emission curves sampled for your detector channels, or by finding candidate spectra
  in the image and refining them against the image's own pixels (MCR-ALS).
- **Unmixes images into abundance maps**: a new project image with one channel per component plus
  a residual channel, ready for cell detection. Or, instead of an image, the mean abundance of
  each component as measurements on your annotations.
- **Runs across a project** with a data check first: images that do not fit the reference set are
  skipped with the reason, and the rest run.
- **Keeps a record of every run** (settings, software versions, a copy of the references, the data
  check, per-image outcome) and a script that replays it.
- **Linear channels without a file**: a project entry QuPath computes from the source image when
  shown, for looking around a whole slide in about a second
  ([task 4b](documentation/user-guide.md#linear-channels)).
- **Reports saturated pixels** per channel at the end of every run
  ([Saturated pixels](documentation/user-guide.md#saturation-report)).
- **Two optional solvers**, both off by default: a
  [GPU solver](documentation/user-guide.md#gpu-solver) for NVIDIA cards and a
  [Poisson solver](documentation/user-guide.md#richardson-lucy) (Richardson-Lucy). See
  [About LUMIC](#about-lumic) for which code is LUMIC's.

It is for core facilities and labs with spectral confocal data (lambda stacks) who want unmixing
that does not depend on the microscope maker's software.

## What it can and cannot unmix

- **Works:** lambda stacks (one channel per narrow detector band, such as a 32-band spectral
  confocal stack). You get one channel per reference spectrum, plus `Residual`.
- **Works, with limits:** scans with a few broad filter channels (for example a 5-filter slide
  scan) get crosstalk correction between the filters; dyes read through the same filter separate
  poorly. With more stains than channels the run goes ahead with warnings, the answer is not
  unique, and the normalization you choose changes which stain gets the light; the data check and
  a per-stain *re-mix score* say how well each stain is separated. For a unique answer, record
  more channels than stains.
- **You supply:** a reference for every dye, fluorescent protein and the autofluorescence,
  recorded with the same channels and gain as the image. Light from a stain without a reference
  goes into the other components, and `Residual` can still look low. Give the exposures and the
  detector offset when they differ from the references' (see
  [Exposures and offset](documentation/user-guide.md#exposures-offset)); an offset you do not give
  adds to every abundance. On tissue stained with many dyes, measure references on single-stain
  control slides or, for lambda stacks, use fluorophore curves: regions drawn on a multiplexed
  section carry the other stains, and in our test the markers came out 1.5-2 times too bright.
- **Refused:** RGB images (brightfield, H&E) and images that are already unmixed (PerkinElmer
  inForm component files, this extension's own outputs). An unmixed export saved as 8- or 16-bit
  without a marker is not recognized, so check that your channels are detector bands or filters,
  not stains.
- **Saturated pixels** are counted at the pixel type's maximum (65535 for 16-bit) and reported
  after every run. A camera that saturates below that (12-bit data in 16-bit files) is not
  detected.

The user guide explains each point: [Can the stains be told apart?](documentation/user-guide.md#concepts-identifiability),
[Data requirements](documentation/user-guide.md#data-requirements) and
[Limitations](documentation/user-guide.md#limitations).

## Status

**0.1.1, released 2026-12-11.** LUMIC 0.1.0 is itself labeled Alpha by its authors, so results and
its interface may change between LUMIC versions; this extension pins one exact LUMIC version.
Read [What it can and cannot unmix](#what-it-can-and-cannot-unmix) and the user guide's
[Limitations](documentation/user-guide.md#limitations) before relying on it.

**For research use only.** The extension and LUMIC have not been validated for clinical or
diagnostic use; do not use their results to make decisions about patient care.

**Tested on real data** (Linux, QuPath 0.7; details and sources in the user guide's
[Limitations](documentation/user-guide.md#limitations); r is the Pearson correlation):

| Data | Compared with | Result |
|---|---|---|
| LUMIC's COS-7 example (BioImage Archive S-BIAD4448): 32-band ZEISS LSM 880 lambda stack, 3 dyes | LUMIC called directly, same references | identical: 0 of 6,786,048 values differ |
| the same, references from single-laser images of the same field | each dye's single-laser image | r 0.983 (DAPI), 0.901 (Oregon Green 488), 0.967 (TMR) |
| Guo et al. 2024: 8 polymer-dot (Pdot) stains in 8 channels, 3 under 3 lasers | SciPy reproduction of the authors' unmixing | identical: 0 of 33,554,432 and 0 of 12,582,912 values differ |
| Follicular lymphoma Vectra core: 35 bands, 7 stains plus autofluorescence | inForm (the Vectra maker's unmixing software) | r 0.98-1.00 for the 7 stains, with the references rescaled to the core's exposures read from the `.im3` files (the default); autofluorescence not reproduced |
| PerkinElmer LuCa: 5-filter scan, 8 components | inForm, best case | r 0.725-0.974 for all 8 (L2, pixels averaged 4 x 4); whole 24,960 x 34,560 slide unmixed with 4 components in 9-14 min |

| Platform | State |
|---|---|
| Linux x64 | Tested in QuPath 0.7 |
| Windows x64 | Run in QuPath 0.7 on Windows 11: environment build, unmixing, Python console, Poisson solver, saturation report, linear channels, Preview. Not yet run there: Cancel, FPbase download, GPU solver |
| macOS, Apple silicon | The Python environment is built for it; not tested |
| macOS, Intel | **Not supported**: LUMIC needs `pylibCZIrw`, which publishes no Intel-Mac build |

Requirements: QuPath 0.7.

## Installation

**From the catalog (recommended):** in QuPath, open **Extensions > Manage extensions**, add the
catalog https://github.com/uw-loci/qupath-catalog-mikenelson by its URL, and install
**Spectral Unmixing (LUMIC)**. QuPath then tells you when an update is available.

**By hand:** download `qupath-extension-unmixing-<version>-all.jar` from the
[Releases page](https://github.com/uw-loci/qupath-extension-unmixing/releases), drag it onto the
QuPath window (or copy it into QuPath's extensions folder), and restart QuPath.

**The Python environment.** The first time you unmix or build references (or when you choose
**Extensions > Spectral Unmixing > Set up Python environment...**), the extension downloads
Python 3.12, LUMIC 0.1.0 and their dependencies into a private environment. It takes several
minutes once. The environment itself needs about 700 MB of disk (663 MB measured on Linux); the
packages it is built from also stay in the package downloader's cache. Nothing is installed
system-wide. It installs a fixed list of tested package versions shipped with the extension (a
lockfile), so every computer gets the same ones. Before the first download the extension shows
where the environment will go and offers **Change...**: the default is
`~/.local/share/appose/qupath-unmixing` (`~` is your home folder, for example `C:\Users\<you>` on
Windows). On a shared or managed computer, or when your home folder has a quota, choose a folder on
a disk with space. With a chosen folder the package downloader's cache goes there too, in
`pixi-cache`, so nothing large lands in your home folder. The same setting is **Edit > Preferences
> Spectral Unmixing > Python environment location**.

**Optional GPU environment.** The GPU solver needs a second environment (Python, LUMIC and CuPy;
about 210 MB to download, 300 MB on Windows, and 1.1 GB on disk), downloaded only when you press
**Install GPU solver** in **Set up Python environment...**. Linux and Windows with an NVIDIA card.

**Output space.** Abundance images are 32-bit. Before compression an unmixed image needs width x
height x (components + 1) x 4 bytes per plane: about 2 GB for one 10,000 x 10,000 plane with four
components. The saved file is losslessly compressed, but the pyramid levels add back about what
compression saves, so expect a file of about that size (measured on synthetic images: 85.5 MB for
a 2048 x 2048 plane with four components, against 83.9 MB by the formula). The data check refuses
an image when there is not about 1.7 times the uncompressed size free (every pyramid level plus
working files).

## Quick start

1. **Open a lambda stack in a QuPath project**: an image with one channel per detector band, for
   example a ZEISS `.czi` or OME-TIFF lambda stack. A project is required: results, reference sets
   and run records are saved in its folder. (New to QuPath projects? See QuPath's own
   documentation, https://qupath.readthedocs.io.)
2. **Set up the Python environment** (first time only): choose **Extensions > Spectral Unmixing >
   Set up Python environment...** and press **Build environment**. It downloads about 700 MB and
   takes several minutes. (If you skip this, the first reference step asks, and **Set up and
   continue** does the same.)
3. **Choose Extensions > Spectral Unmixing > Reference spectra...** The **Reference Spectra**
   window opens.
4. **Add one component for every dye in the sample, and one for autofluorescence**, by one of two
   routes:
   - *From curves:* on the **From fluorophore curves** tab, select **This image's channels**,
     check your fluorophores (or press **Download from FPbase...** to add one), and press **Add
     selected as components**. Curves cover dyes and fluorescent proteins only; for
     autofluorescence, use the other route on an unstained region, or **Find in image** (user
     guide, task 3). If the line next to **This image's channels** says "No wavelengths found in
     this image's metadata or channel names", press **Edit wavelengths...** and type each
     channel's center.
   - *From your sample (usually more accurate when a region holds only one dye, as on a
     single-stain control slide):* draw one annotation per dye on a region that holds only that
     dye, give each a name or a class (for example `EGFP`), select them, and press **Measure
     spectra** on the **From annotations** tab (user guide, task 1). The status line says "Added N
     component(s) from M annotation(s) on <image>." Each annotation's name or class becomes its
     component's name. On a section stained with many dyes such regions rarely exist; see the user
     guide, task 1, *Multiplexed tissue*.

   The components appear in the **Components** table and on the chart.
5. **Type a name in the Reference set: box** at the top of the window and press **Save**.
6. **Choose Extensions > Spectral Unmixing > Unmix images...**
7. **Pick your set under Reference set:**. The line below it says how many channels the new image
   will get.
8. **Scroll down to the Data check section** at the bottom of the dialog (or make the window
   taller) and read it. `[OK]` means you can run. `[WARNING]` lines: read them, then check **I
   have read the N warnings and want to run anyway**. `[REFUSED]`: this image cannot be unmixed
   with this set, and the line says why (for example an already-unmixed image, or a channel count
   that does not match the references).
9. Optional: **press Preview...** to unmix the selected annotation, or the visible part of the
   viewer, without saving an image.
10. **Press Run.** The **Unmixing Progress** window shows the tiles, and at the end a line such as
    `[OK]   <image> -> <image> [unmixed: <set>]: channels EGFP, mCherry, Residual (32-bit
    abundances)`.
11. **Double-click the new image in the Project tab.** It is called `<your image> [unmixed:
    <reference set>]` and has one channel per component plus `Residual`. Use QuPath's
    **Brightness/Contrast** dialog to show one channel at a time. You can run cell detection on it
    like on any other image.

How to tell it from the original: its name ends in `[unmixed: <reference set>]`, its channels are
named after your components with `Residual` (gray) last, its pixels are 32-bit, and its metadata
has **Unmixing kind** = `Abundance channels`. It can have as many channels as the original (4
components plus `Residual` from a 5-channel scan), so check the channel names, not the count.

For every step on a real lambda stack you can download, see the user guide's
[worked example](documentation/user-guide.md#worked-example) (LUMIC's COS-7 cells).

## Documentation

- [User guide](documentation/user-guide.md): a worked example on real data, every window, the data
  checks, run records, the scripting API, the science behind it, limitations, troubleshooting and
  a glossary.
- [Developer guide](documentation/developer-guide.md): building, tests, the reference-file
  format, and how a LUMIC version change moves through the repository.
- LUMIC's own documentation: https://cci-gu-sweden.github.io/lumic/
- No reference spectra and one marker per filter channel? Egor Zindy's Mosaic-PICASSO workflow
  for QuPath unmixes blind; the user guide compares the two under
  [Other ways to unmix in QuPath](documentation/user-guide.md#other-ways).

## About LUMIC

**All of the unmixing method, reference refinement and candidate search is
[LUMIC](https://github.com/CCI-GU-Sweden/lumic)'s** (Linear Unmixing for Microscopy), an
open-source Python toolbox from the Centre for Cellular Imaging (CCI), University of Gothenburg,
by Rafael Camacho, Ketan Gupta, Raffaele Vitale and contributors (MIT license). This extension
reads pixels and annotations from QuPath, hands them to LUMIC in a private Python environment, and
writes LUMIC's results back into the QuPath project. The extension itself measures the mean
spectra of annotations, checks the data before a run, computes the residual channel and records
each run. The extension was written after the LUMIC team announced LUMIC 0.1.0 on the image.sc
forum.

Three parts are the extension's own code:

- **More than six components** (the default solver): the extension runs the per-pixel steps of
  LUMIC's `nnls` solver itself (SciPy `nnls` in LUMIC's batches of 1000, with LUMIC's retry for a
  batch SciPy cannot solve), without scikit-learn, which is about four times faster. In our tests
  the results are identical to LUMIC's to the last bit, and each image's record names the solver
  that ran.
- **The GPU solver** (NVIDIA cards only, off by default) runs the method LUMIC uses for up to six
  components (trying every set of components exactly) for up to 10 components on the graphics
  card, with every tile checked against LUMIC on the processor
  ([Faster on an NVIDIA graphics card](documentation/user-guide.md#gpu-solver)).
- **The Poisson solver** (off by default) fits each pixel by the Richardson-Lucy method of Kumar
  et al. (Nature Photonics, 2025, https://doi.org/10.1038/s41566-025-01745-7), written from their
  paper. It approaches the most likely abundances under photon noise; by default each pixel stops
  early ([Poisson solver](documentation/user-guide.md#richardson-lucy)). Cite them when you use
  it.

Fluorophore emission curves, both those bundled with LUMIC and those you download, come from
[FPbase](https://www.fpbase.org) (Lambert 2019).

- LUMIC source: https://github.com/CCI-GU-Sweden/lumic
- LUMIC documentation, tutorials and examples: https://cci-gu-sweden.github.io/lumic/
- The same team's napari plugin: [`napari-lumic-cci`](https://pypi.org/project/napari-lumic-cci/)
- Example data used in LUMIC's tutorials: BioImage Archive
  [S-BIAD4448](https://www.ebi.ac.uk/biostudies/bioimages/studies/S-BIAD4448)
- LUMIC contributors (from its README): Noemi Bosio, Rafael Camacho, Julia Fernandez-Rodriguez,
  Ketan Gupta, Simon Leclerc, Raffaele Vitale. LUMIC acknowledges Raffaele Vitale (University of
  Lille) for the MATLAB implementation behind parts of its code.

## How to cite

If you use this extension in published work, **cite LUMIC**. The LUMIC team asks for the Zenodo
record of the LUMIC version you used. This extension installs LUMIC 0.1.0:

> Gupta K, Vitale R, Camacho R. *Lumic: Linear Unmixing for Microscopy*, version 0.1.0. Zenodo, 2026. https://doi.org/10.5281/zenodo.24505172

Cite QuPath:

> Bankhead P, Loughrey MB, Fernández JA, et al. QuPath: Open source software for digital pathology image analysis. *Scientific Reports* 7, 16878 (2017). https://doi.org/10.1038/s41598-017-17204-5

If your reference spectra came from fluorophore curves, also cite FPbase:

> Lambert TJ. FPbase: a community-editable fluorescent protein database. *Nature Methods* 16, 277-278 (2019). https://doi.org/10.1038/s41592-019-0352-8

If you used the Poisson solver, cite Kumar et al. (2025):

> Kumar A, et al. Multispectral live-cell imaging with uncompromised spatiotemporal resolution. *Nature Photonics* 19, 1146-1156 (2025). https://doi.org/10.1038/s41566-025-01745-7

Every run record (`run.txt`) names the LUMIC version, so you can read the right citation off it
later. The same text is in QuPath under **Extensions > Spectral Unmixing > About LUMIC and how to
cite it...**, and in [`CITATION.cff`](CITATION.cff). The user guide has a
[methods sentence](documentation/user-guide.md#citing) you can adapt.

## Getting help

- Problems with the QuPath side (windows, menus, project images, run records): open an issue at
  https://github.com/uw-loci/qupath-extension-unmixing/issues. **Issues are public.** In
  **Extensions > Spectral Unmixing > Run history...**, select the run and press **Copy without
  image names**, read the text, and paste it into the issue. Do not paste **Copy details** or
  attach `run.txt` from a clinical project: they name every image (often an accession number) and
  your folders. Also attach the text of **Extensions > Spectral Unmixing > Python console**
  (**Save to file...**) after checking it for folder paths you do not want to publish.
- Questions about the unmixing method itself: LUMIC's issue tracker,
  https://github.com/CCI-GU-Sweden/lumic/issues.

## Building from source

```bash
./gradlew build shadowJar
```

The jar is `build/libs/qupath-extension-unmixing-<version>-all.jar`. The Python tests need a
Python with LUMIC; see the [developer guide](documentation/developer-guide.md).

## License

Apache License 2.0 (see [`LICENSE`](LICENSE)). LUMIC is a separate project under the MIT license;
it is installed from PyPI at runtime, not copied into this repository. [`NOTICE`](NOTICE) lists the
third-party software the extension installs or bundles, and the FPbase attribution.
