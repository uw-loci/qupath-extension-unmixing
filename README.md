# QuPath Extension: Spectral Unmixing (LUMIC)

Spectral (lambda-stack) unmixing in QuPath, done by LUMIC. It also corrects crosstalk between the
channels of filter-based scans.

## LUMIC does the unmixing

**All of the unmixing, reference refinement and candidate search is done by
[LUMIC](https://github.com/CCI-GU-Sweden/lumic) (Linear Unmixing for Microscopy)**, an
open-source Python toolbox from the Centre for Cellular Imaging (CCI), University of Gothenburg,
by Rafael Camacho, Ketan Gupta, Raffaele Vitale and contributors (MIT license). This extension
reads pixels and annotations from QuPath, hands them to LUMIC in a private Python environment, and
writes LUMIC's results back into the QuPath project. The extension itself measures the mean
spectra of annotations, checks the data before a run, computes the residual channel and records
each run. It exists because of the LUMIC team's work
and their announcement of LUMIC 0.1.0 on the image.sc forum. Credit them for the method.

Two options are not LUMIC's code, both off by default. The **GPU solver** (NVIDIA cards only) runs
LUMIC's exact method for up to 10 components on the graphics card, with LUMIC checking a sample of
every tile; the method is still LUMIC's (user guide, "Faster on an NVIDIA graphics card"). The
**Poisson solver** fits each pixel by the Richardson-Lucy method of Kumar et al. (Nature Photonics,
2025, https://doi.org/10.1038/s41566-025-01745-7), the most likely abundances under photon noise,
written from their paper; cite them when you use it (user guide, "Poisson solver").

Fluorophore emission curves, both those bundled with LUMIC and those you download, come from
[FPbase](https://www.fpbase.org) (Lambert 2019).

## How to cite

If you use this extension in published work, **cite LUMIC**. The LUMIC team asks for the Zenodo
record of the LUMIC version you used. This extension installs LUMIC 0.1.0:

> Gupta K, Vitale R, Camacho R. *Lumic: Linear Unmixing for Microscopy*, version 0.1.0. Zenodo, 2026. https://doi.org/10.5281/zenodo.24505172

If your reference spectra came from fluorophore curves, also cite FPbase:

> Lambert TJ. FPbase: a community-editable fluorescent protein database. *Nature Methods* 16, 277-278 (2019). https://doi.org/10.1038/s41592-019-0352-8

Every run record (`run.txt`) names the LUMIC version, so you can read the right citation off it
later. The same text is in QuPath under **Extensions > Spectral Unmixing > About LUMIC and how to
cite it...**, and in [`CITATION.cff`](CITATION.cff). The user guide has a
[methods sentence](documentation/user-guide.md#citing) you can adapt.

- LUMIC source: https://github.com/CCI-GU-Sweden/lumic
- LUMIC documentation, tutorials and examples: https://cci-gu-sweden.github.io/lumic/
- The same team's napari plugin: [`napari-lumic-cci`](https://pypi.org/project/napari-lumic-cci/)
- Example data used in LUMIC's tutorials: BioImage Archive
  [S-BIAD4448](https://www.ebi.ac.uk/biostudies/bioimages/studies/S-BIAD4448)
- LUMIC contributors (from its README): Noemi Bosio, Rafael Camacho, Julia Fernandez-Rodriguez,
  Ketan Gupta, Simon Leclerc, Raffaele Vitale. LUMIC acknowledges Raffaele Vitale (University of
  Lille) for the MATLAB implementation behind parts of its backend.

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

It is for core facilities and labs with spectral confocal data (lambda stacks) who want unmixing
that does not depend on the microscope maker's software.

## What it can and cannot unmix

- **Lambda stacks** (one image channel per narrow detector band, for example 32 bands from a
  spectral confocal) are what it is made for. You get one output channel per reference spectrum,
  plus `Residual`.
- **Every stain needs a reference**: every dye, fluorescent protein, and the autofluorescence.
  Unmixing can only give light to the references you supply. Light from a stain without a
  reference is split among the other components as far as their spectra can imitate it, and only
  the rest shows in `Residual`. So a stain that is present but has no reference makes the other
  abundances wrong wherever it is, and `Residual` can still look low.
- **More stains than channels** run, with warnings. The answer is then not unique: many sets of
  abundances fit a pixel equally well, and the normalization you choose changes which stain gets
  the light. The data check says how far each reference is from the nearest mix of the others
  (W8, and W9 for each stain close to such a mix), and every run and Preview gives each stain a
  *re-mix score* that ranks the stains from best to worst separated. Run Preview with each
  normalization and keep the one with the highest mean re-mix score. Example: PerkinElmer's
  5-channel LuCa scan with its 8 components (7 stains plus autofluorescence), with the signatures
  taken from the scanner maker's own unmixing (the best case; you would not have them): with L2
  normalization all 8 agreed with that unmixing at r 0.725-0.974; with no normalization 7 did, at
  r 0.694-0.969, and autofluorescence came out empty. For a unique answer, record more channels
  than stains.
- **Filter-channel scans** (a few broad filter channels, for example a 5-filter slide scan with
  DAPI, FITC, CY3, Texas Red and CY5) also run, but what you get is crosstalk correction between
  those channels. Measure the references on single-stain control slides scanned with the same
  filters (fluorophore curves need detector bands). Stains read through the same filter look alike
  and separate poorly.
- **References drawn on a multiplexed section carry the other stains under them.** On tissue
  stained with many dyes, a region that holds only one marker rarely exists. In a test on a 32-band
  stack remixed from a 7-color lung sample, with the regions picked from the known answer, the best
  regions held 42-60 % of their marker's light and the unmixed markers came out 1.5-2 times too
  bright. Use single-stain control slides (one dye each, plus an unstained slide), or, for lambda
  stacks, fluorophore curves.
- **References and image must be in the same units**: recorded with the same gain, and with the
  same exposure in every channel unless both record their exposures. When they do (Vectra/Nuance
  `.im3` files and OME files with exposure times are read; other files need the exposures
  entered), the references are rescaled to each image's exposures before the fit and the data
  check says so; when only one side is known it warns. On a follicular lymphoma Vectra core with
  references from single-stain library slides scanned at other exposures, the default (rescaled)
  run agreed with inForm at r 0.98-1.00 for the seven stains; with rescaling turned off, CD8 was
  98.7 % zeros (r -0.02) and only a higher relative residual (0.20 against 0.08) showed it.
- **A detector offset is subtracted only when you give it** (per channel, or measured on
  background annotations, in the Unmix images dialog or a script); otherwise it adds to every abundance.
- **Images that are already unmixed** are refused (rule E7): PerkinElmer inForm component files and
  this extension's own outputs. A floating-point image without channel wavelengths gets a warning
  (W7). An unmixed export saved as 8- or 16-bit without such a flag is not recognized, so check
  that the channels you unmix are detector bands or filters, not stains.
- **RGB images** (brightfield, H&E) are refused (E1).

The user guide explains each point: [Can the stains be told apart?](documentation/user-guide.md#concepts-identifiability),
[Data requirements](documentation/user-guide.md#data-requirements) and
[Limitations](documentation/user-guide.md#limitations).

## Status

**0.1.0, not released yet.** LUMIC 0.1.0 is itself labeled Alpha by its authors, so results and
its interface may change between LUMIC versions; this extension pins one exact LUMIC version.
Read [What it can and cannot unmix](#what-it-can-and-cannot-unmix) and the user guide's
[Limitations](documentation/user-guide.md#limitations) before relying on it.

**For research use only.** The extension and LUMIC have not been validated for clinical or
diagnostic use; do not use their results to make decisions about patient care.

**Tested on real data** (Linux, QuPath 0.7; details and sources in the user guide's
[Limitations](documentation/user-guide.md#limitations)):

| Data | Compared with | Result |
|---|---|---|
| LUMIC's COS-7 example (BioImage Archive S-BIAD4448): 32-band ZEISS LSM 880 lambda stack, 3 dyes | LUMIC called directly, same references | identical: 0 of 6,786,048 values differ |
| the same, references from single-laser images of the same field | each dye's single-laser image | r 0.983 (DAPI), 0.901 (Oregon Green 488), 0.967 (TMR) |
| Guo et al. 2024: 8 Pdot stains in 8 channels, 3 under 3 lasers | SciPy reproduction of the authors' unmixing | identical: 0 of 33,554,432 and 0 of 12,582,912 values differ |
| Follicular lymphoma Vectra core: 35 bands, 7 stains plus autofluorescence | inForm | r 0.98-1.00 for the 7 stains, with the references rescaled to the core's exposures read from the `.im3` files (the default); autofluorescence not reproduced |
| PerkinElmer LuCa: 5-filter scan, 8 components | inForm, best case | r 0.725-0.974 for all 8 (L2); whole 24,960 x 34,560 slide unmixed with 4 components in 9-14 min |

| Platform | State |
|---|---|
| Linux x64 | Tested in QuPath 0.7 |
| Windows x64 | Automated tests pass on Windows; not yet run inside QuPath on Windows |
| macOS, Apple silicon | The Python environment is built for it; not tested |
| macOS, Intel | **Not supported**: LUMIC needs `pylibCZIrw`, which publishes no Intel-Mac build |

Requirements: QuPath 0.7.

## Installation

The extension is not in an extension catalog yet. When it is released it will be listed in the
catalog https://github.com/uw-loci/qupath-catalog-mikenelson: in QuPath, open **Extensions >
Manage extensions**, add that catalog by its URL, and install **Spectral Unmixing (LUMIC)**. Until
then, build the jar ([below](#building-from-source)) or take it from a GitHub release when one
exists, drag `qupath-extension-unmixing-<version>-all.jar` onto the QuPath window (or copy it into
QuPath's extensions folder), and restart QuPath.

**The Python environment.** The first time you unmix or build references (or when you choose
**Extensions > Spectral Unmixing > Set up Python environment...**), the extension downloads
Python 3.12, LUMIC 0.1.0 and their dependencies into a private environment. It takes several
minutes once. The environment itself needs about 700 MB of disk (663 MB measured on Linux); the
packages it is built from also stay in the package downloader's cache. Nothing is installed
system-wide. It installs a fixed list of tested package versions shipped with the extension (a
lockfile), so every computer gets the same ones. The default location is
`~/.local/share/appose/qupath-unmixing` (`~` is your home folder, for example `C:\Users\<you>` on
Windows); to put it somewhere else (for example when your home folder has a quota), set **Edit >
Preferences > Spectral Unmixing > Python environment location**. That setting does not move the
package downloader's cache, which stays in your home folder and counts against a quota too.

**Optional GPU environment.** The GPU solver needs a second environment (Python, LUMIC and CuPy;
about 210 MB to download, 300 MB on Windows, and 1.1 GB on disk), downloaded only when you press
**Install GPU solver** in **Set up Python environment...**. Linux and Windows with an NVIDIA card.

**Output space.** Abundance images are 32-bit. Before compression an unmixed image needs width x
height x (components + 1) x 4 bytes per plane: about 2 GB for one 10,000 x 10,000 plane with four
components. The saved file is losslessly compressed, but the pyramid levels add back about what
compression saves, so expect a file of about that size (measured on synthetic images: 85.5 MB for
a 2048 x 2048 plane with four components, against 83.9 MB by the formula). The data check refuses
an image when there is not about twice the uncompressed size free.

## Quick start

1. **Open a lambda stack in a QuPath project**: an image with one channel per detector band, for
   example a ZEISS `.czi` or OME-TIFF lambda stack. A project is required: results, reference sets
   and run records are saved in its folder. (New to QuPath projects? See QuPath's own
   documentation, https://qupath.readthedocs.io.)
2. **Choose Extensions > Spectral Unmixing > Reference spectra...** The **Reference Spectra**
   window opens.
3. **Add one component for every dye in the sample, and one for autofluorescence**, by one of two
   routes:
   - *From curves:* on the **From fluorophore curves** tab, select **This image's channels**,
     check your fluorophores (or press **Download from FPbase...** to add one), and press **Add
     selected as components**.
   - *From your sample (usually more accurate when a region holds only one dye, as on a
     single-stain control slide):* draw one annotation per dye on a region that holds only that
     dye, give each a name or a class (for example `EGFP`), select them, and press **Measure
     spectra** on the **From annotations** tab (user guide, task 1). Each annotation's name or
     class becomes its component's name. On a section stained with many dyes such regions rarely
     exist; see the user guide, task 1, *Multiplexed tissue*.

   The first time, a window asks to download the Python environment (about 700 MB once
   installed, several minutes, once); choose **Set up and continue**. The components then appear in the
   **Components** table and on the chart.
4. **Type a name in the Reference set: box** at the top of the window and press **Save**.
5. **Choose Extensions > Spectral Unmixing > Unmix images...**
6. **Pick your set under Reference set:**. The line below it says how many channels the new image
   will get.
7. **Read the Data check box.** `[OK]` means you can run. `[WARNING]` lines: read them, then check
   **I have read the N warnings and want to run anyway**. `[REFUSED]`: this image cannot be
   unmixed with this set, and the line says why (for example an already-unmixed image, or a
   channel count that does not match the references).
8. Optional: **press Preview...** to unmix the selected annotation, or the visible part of the
   viewer, without saving an image.
9. **Press Run.** The **Unmixing Progress** window shows the tiles, and at the end a line naming
   the new image and its channels.
10. **Double-click the new image in the Project tab.** It is called `<your image> [unmixed:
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
