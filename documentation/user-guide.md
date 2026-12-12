# Spectral Unmixing (LUMIC): User Guide

This guide covers version 0.1.0 of the QuPath extension. **All of the unmixing is done by
[LUMIC](https://github.com/CCI-GU-Sweden/lumic)** (Linear Unmixing for Microscopy, Centre for
Cellular Imaging, University of Gothenburg). The extension moves pixels, annotations and reference
spectra between QuPath and LUMIC, measures annotation spectra, checks your data before a run,
computes the residual channel, and records what it did. Please [cite LUMIC](#citing) when you
publish results.

**LUMIC's own instructions.** For the method, and for using LUMIC from Python or napari without
QuPath, read LUMIC's documentation, tutorials and examples (https://cci-gu-sweden.github.io/lumic/),
its source (https://github.com/CCI-GU-Sweden/lumic), and the same team's napari plugin
(`napari-lumic-cci`, https://pypi.org/project/napari-lumic-cci/). Their tutorial dataset, BioImage
Archive S-BIAD4448 (https://www.ebi.ac.uk/biostudies/bioimages/studies/S-BIAD4448), also runs in
this extension: see the [worked example](#worked-example).

**For research use only.** The extension and LUMIC have not been validated for clinical or
diagnostic use; do not use their results to make decisions about patient care.

Every section below is folded. Open **Getting started** first; the rest is for when you need it.
The menu is **Extensions > Spectral Unmixing**:

| Menu item | Opens |
|---|---|
| Reference spectra... | the **Reference Spectra** window: build, view, load and save reference sets |
| Unmix images... | the **Unmix Images** dialog (needs an open image in a project) |
| Run history... | the **Unmixing Run History** window (needs a project) |
| Show run progress | the **Unmixing Progress** window of the latest run, after you closed it (offered once a run has started) |
| Set up Python environment... | the **Spectral Unmixing Environment** window |
| Python console | the **Spectral Unmixing Python Console** window |
| User guide (web) | this guide, in your web browser |
| About LUMIC and how to cite it... | the credits, citation text and research-use statement |

Words in *italics* the first time they appear are in the [Glossary](#glossary).

**Find it fast** (each link opens a folded section; open it if the page does not move):

- [Unmix one image](#common-tasks) (task 4), [Preview](#preview) (4a), [Linear channels](#linear-channels) (4b), [Measurements on annotations](#measurements) (task 5)
- [Poisson solver (Richardson-Lucy)](#richardson-lucy) and [GPU solver (NVIDIA)](#gpu-solver)
- [Exposures and offset](#exposures-offset) and the [saturated pixels report](#saturation-report)
- [Data-check codes](#data-checks), [script methods and options](#scripting), [preferences](#settings), [troubleshooting](#troubleshooting)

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
channel, an *abundance map*, with the overlap removed as far as the reference spectra differ. What
the reference spectra cannot explain goes into a *residual* channel.

For example, if the references are exact and 60 % of a pixel's light (summed over its 32 channels) comes from EGFP and 40 %
from mCherry, unmixing with the default L1 normalization returns an EGFP abundance and an mCherry
abundance in a 60:40 ratio, and a residual near zero.

### What you need

- **A lambda stack** open in a QuPath project. See [Data requirements](#data-requirements).
  - **Works:** one image channel per narrow detector band, at least two channels.
  - **Works, with limits:** an image with a few broad filter channels, such as a 5-filter slide
    scan, gets crosstalk correction between those channels.
  - **Refused:** RGB images, and images other software already unmixed.
  - **A project is required.** Unmixing and building references save their images, reference sets
    and records in the project folder. Without a project they stop with "Open a project first:
    ...". An image that is open but not in the project gets "Add the image to the project first".
- **One reference spectrum for every dye, fluorescent protein and autofluorescence in the
  sample**, measured with the same detector channels in the same order, and at the same exposures
  as the image or with their exposures recorded so the extension can rescale them
  ([Exposures and offset](#exposures-offset)). Light from anything without a reference ends up in the other components or
  in the `Residual` channel. On tissue stained with many dyes, measure references on single-stain
  control slides, or, for lambda stacks, use fluorophore curves (task 1 explains why). You can make
  references in QuPath (see [Build reference spectra](#common-tasks)) or load a LUMIC reference
  file made elsewhere. More components than channels are allowed, with warnings; see
  [Can the stains be told apart?](#concepts-identifiability).
- **The Python environment**, set up once. It downloads Python 3.12, LUMIC 0.1.0 and their
  dependencies, takes several minutes the first time, and needs about 700 MB of disk for the
  environment itself, plus the downloaded packages, which stay in a cache in your home folder.

### First run: set up the Python environment

The extension offers to set it up the first time it needs it: when you first build reference
spectra (button **Set up and continue**), or when you first press **Run** in Unmix Images
(**Set up and run**). The question shows the folder the environment will go in, with
**Change...** and **Use default**, so you can choose before anything is downloaded. To set it up
ahead of time:

1. Choose **Extensions > Spectral Unmixing > Set up Python environment...**.
2. The **Spectral Unmixing Environment** window shows the location (with **Change...** and
   **Use default**) and whether the environment is built. Press **Build environment**.
3. Wait for "Setup complete: LUMIC 0.1.0". If it fails, the window says "Setup failed: " and the
   reason; see [Troubleshooting](#troubleshooting).

The environment goes to `~/.local/share/appose/qupath-unmixing` unless you set **Edit >
Preferences > Spectral Unmixing > Python environment location**. **Rebuild environment** deletes
it and installs it again. The environment installs a fixed list of tested package versions shipped
with the extension (a lockfile), so every computer gets the same ones. The package downloader keeps
a cache of downloaded packages: with the default location it is in your home folder; with a chosen
location it is in `pixi-cache` beside the environment, so nothing large lands in your home folder.
On a shared computer, one person can build the environment in a shared folder and everyone else
can set **Python environment location** to that folder; two people building at the same time would
collide.

**Next:** build a reference set (task 1, from annotations, or task 2, from fluorophore curves),
then unmix the image (task 4). [The README's Quick start](../README.md#quick-start) is the short version, and the
[worked example](#worked-example) goes through every step on a real lambda stack you can
download.

</details>

<a id="worked-example"></a>
<details>
<summary><strong>Worked example: LUMIC's COS-7 lambda stack</strong> (real data, four files of 145 MB)</summary>

You unmix a real 32-band image of fixed cells with references measured on single-laser images of
the same field, then check each unmixed channel against its dye's own image. Every number below
came from the steps as written, in QuPath 0.7 on Linux.

**The data.** Rafael Camacho (Centre for Cellular Imaging, University of Gothenburg) recorded these
images for LUMIC's tutorials and released them under CC0: Camacho R, *Confocal spectral imaging of
COS-7 cells at three signal-to-noise conditions for fluorescence unmixing*, BioImage Archive, 2026,
https://doi.org/10.6019/S-BIAD4448. The sample is a commercial GATTA-Cells 4C slide (GATTAquant):
fixed COS-7 cells labeled with DAPI (nuclei), Oregon Green 488 (TOM20, mitochondria), TMR
(tubulin) and SiR (actin). Only the first three are excited. The images were taken on a ZEISS LSM
880 in Lambda mode (40x/1.4 oil): 32 bands of 8.9 nm from 410 to 695 nm, 1504 x 1504 pixels of
70.7 nm, 16-bit. Please credit the dataset if you use it.

1. **Download four files** from the study's `high_SNR` folder
   (https://www.ebi.ac.uk/biostudies/bioimages/studies/S-BIAD4448): `mixed_avg_16.czi` (all three
   lasers on: the image to unmix), and the same field with one laser at a time, `DAPI_avg_16.czi`
   (405 nm), `OregonGreen488_avg_16.czi` (488 nm) and `TMR_avg_16.czi` (561 nm).
2. **Create a QuPath project and add the four files** (image type **Fluorescence**).
3. **Open `DAPI_avg_16.czi` and choose Extensions > Spectral Unmixing > Reference spectra...** The
   top line reads "Image: DAPI_avg_16.czi (32 channels, 415-690 nm)": QuPath read the 32 band
   wavelengths from the file.
4. **Add the guide's boxes**, which mark regions that carry one dye. Run this script once in
   **Automate > Script editor** with **Run**, while none of the three images is open. It adds 20
   boxes of 5 x 5 pixels per dye, chosen by brightness, and prints one line per image, for example
   `DAPI_avg_16.czi: 20 boxes of class DAPI`. The numbers below come from these boxes.

   <details>
   <summary>Script: add the guide's boxes</summary>

   ```groovy
   // Adds the guide's 5 x 5 pixel boxes to the three single-laser images (run once).
   import qupath.lib.objects.PathObjects
   import qupath.lib.objects.classes.PathClass
   import qupath.lib.regions.ImagePlane
   import qupath.lib.roi.ROIs

   def boxes = [
       'DAPI_avg_16.czi'          : ['DAPI', [[1059, 895], [1417, 778], [1188, 870], [1436, 524], [1107, 885], [1313, 690], [1419, 688], [1447, 581], [1266, 1014], [1357, 583], [1376, 657], [1164, 995], [1306, 650], [1462, 648], [1485, 781], [1204, 966], [1229, 1115], [1147, 905], [1198, 1052], [1475, 844]]],
       'OregonGreen488_avg_16.czi': ['Oregon Green 488', [[1246, 398], [1338, 455], [1406, 1215], [1240, 441], [1301, 1234], [1282, 751], [1439, 368], [1384, 382], [1322, 395], [1244, 764], [1271, 794], [1165, 473], [1316, 205], [1222, 214], [1263, 712], [1029, 211], [981, 1048], [1264, 147], [1378, 241], [1420, 134]]],
       'TMR_avg_16.czi'           : ['TMR', [[1291, 837], [475, 325], [964, 926], [1331, 1217], [1164, 1202], [922, 669], [1110, 555], [1288, 478], [612, 193], [1196, 18], [1465, 120], [855, 159], [1055, 499], [1432, 341], [1079, 822], [977, 792], [1185, 393], [1102, 64], [1153, 431], [924, 924]]],
   ]
   boxes.each { imageName, spec ->
       def entry = getProject().getImageList().find { it.getImageName() == imageName }
       def data = entry.readImageData()
       def cls = PathClass.fromString(spec[0])
       data.getHierarchy().addObjects(spec[1].collect { xy ->
           PathObjects.createAnnotationObject(ROIs.createRectangleROI(xy[0], xy[1], 5, 5, ImagePlane.getDefaultPlane()), cls)
       })
       entry.saveImageData(data)
       println "${imageName}: ${spec[1].size()} boxes of class ${spec[0]}"
   }
   ```

   </details>

   To draw your own boxes instead, draw small rectangles on structures that are bright in that
   image and dim in the other two, and give them the dye's class: nuclei in the DAPI image
   (`DAPI`), mitochondria near the edge of the cells in the Oregon Green image
   (`Oregon Green 488`), microtubules in the TMR image (`TMR`). The edge matters for Oregon Green:
   the 488 nm laser also excites TMR, which is bright in the cluster of cells. Your numbers will
   then differ slightly from ours.

5. **With `DAPI_avg_16.czi` open, choose Use annotations: All with class** on the **From
   annotations** tab. The class box shows `DAPI` and "20 found". Leave **Make: Automatic**.
6. **Press Measure spectra.** The status line says "Added 1 component(s) from 20 annotation(s) on
   DAPI_avg_16.czi."
7. **Open `OregonGreen488_avg_16.czi` and press Measure spectra.** The window stays open and keeps
   the DAPI component; the class box switches to `Oregon Green 488`.
8. **Open `TMR_avg_16.czi` and press Measure spectra.** The **Components** table now lists DAPI,
   Oregon Green 488 and TMR.
9. **Type `controls` in the Reference set: box and press Save.** The status line says "[OK] Saved 3
   components to .../unmixing/references/controls.json."

   <details>
   <summary>The same steps 5 to 9 in one script call</summary>

   `UnmixingScripts.referencesFromImages(getProject(), ['DAPI_avg_16.czi',
   'OregonGreen488_avg_16.czi', 'TMR_avg_16.czi'], 'controls', [grouping: 'class'])`. In our test it
   saved the same 96 values as a set built with the code behind the window's Measure spectra and
   Save. If you already saved `controls` in step 9, this call stops with "A reference set named
   controls already exists. Choose another name, or pass overwrite: true."; give it another name
   (for example `'controls_script'`) and pick that name in step 11.

   </details>

10. **Open `mixed_avg_16.czi` and choose Extensions > Spectral Unmixing > Unmix images...**
11. **Pick `controls` under Reference set:.** The line under it reads "3 components: DAPI, Oregon
    Green 488, TMR; 32 channels. The new image gets 4 channels: the 3 components, then Residual.",
    and the data check "[OK] 1 image passes every check."
12. **Press Run**, keeping the defaults (L1, Whole image, New image with abundance channels). On our
    computer the run took about 10 seconds (9 tiles, 4 Python processes) and ended with "[OK]
    mixed_avg_16.czi -> mixed_avg_16.czi [unmixed: controls]: channels DAPI, Oregon Green 488,
    TMR, Residual (32-bit abundances)".
13. **Press Open unmixed image**, then show one channel at a time in **Brightness/Contrast**: DAPI on
    the nuclei, Oregon Green 488 on the mitochondria, TMR on the microtubules.
14. **Press Open run record** in the progress window. It gives a relative residual of 0.1349 and
    the re-mix score "DAPI 1.00, Oregon Green 488 0.98, TMR 0.99; mean 0.99".
15. Optional: **run the single-laser check.** Each single-laser image shows mostly one dye, so
    each unmixed channel should follow its dye's image. This Python script compares them (Pearson
    r) over the bands where each dye emits and the other excited dyes barely do. Run it in a
    terminal with the Python of the extension's environment, which includes LUMIC and so reads CZI
    files (the environment folder is shown in **Set up Python environment...**):
    - Linux and macOS: `<environment folder>/.pixi/envs/default/bin/python check_single_laser.py
      <unmixed .ome.tif> <folder with the four .czi files>`
    - Windows (Command Prompt; we have not run this form): `<environment
      folder>\.pixi\envs\default\python.exe check_single_laser.py <unmixed .ome.tif> <folder with
      the four .czi files>`

    The unmixed file is in `<project>/unmixing/images/`; its name starts with
    `mixed_avg_16.czi__controls__` and ends with the run ID and `.ome.tif`.

    <details>
    <summary>Script: check_single_laser.py</summary>

    ```python
    import sys
    import numpy as np
    import tifffile
    from lumic.io import load_image

    unmixed, folder = sys.argv[1], sys.argv[2]
    out = tifffile.imread(unmixed)  # height x width x (components + 1)
    # Each dye's own single-laser image, summed over the bands where that dye emits
    # and the other excited dyes barely do (bands 0-7 = 415-477 nm, 10-15 = 504-548 nm,
    # 18-23 = 575-619 nm).
    checks = [("DAPI", "DAPI_avg_16.czi", slice(0, 8)),
              ("Oregon Green 488", "OregonGreen488_avg_16.czi", slice(10, 16)),
              ("TMR", "TMR_avg_16.czi", slice(18, 24))]
    for k, (name, file, bands) in enumerate(checks):
        single = load_image(f"{folder}/{file}", t=0, z=0).data[bands].astype(float).sum(axis=0)
        r = np.corrcoef(out[..., k].ravel(), single.ravel())[0, 1]
        print(f"{name}: r = {r:.3f}")
    ```

    </details>

    It printed `DAPI: r = 0.983`, `Oregon Green 488: r = 0.901` and `TMR: r = 0.967`. Oregon
    Green is the weakest, probably because its reference carries some TMR (488 nm excites both).
    The check has limits: the single-laser images are the same four-label slide
    lit one laser at a time, not slides stained with one dye each; a correlation measures how well
    the patterns agree, not whether the amounts are right; and there is no ground truth. The
    residual of 0.13 says the three references do not explain everything: SiR (present but not
    excited on purpose) and autofluorescence are plausible missing pieces, not tested here.

**Optional: QuPath gives LUMIC's own answer.** LUMIC's tutorial notebook takes its references from
three single pixels of the mixed image, at (x, y) = (1053, 897), (1074, 530) and (228, 252).

1. **Open `mixed_avg_16.czi` and run this script**, which draws a 1 x 1 pixel rectangle at each:

   ```groovy
   import qupath.lib.objects.PathObjects
   import qupath.lib.objects.classes.PathClass
   import qupath.lib.regions.ImagePlane
   import qupath.lib.roi.ROIs

   [['blue reference', 1053, 897], ['green reference', 1074, 530], ['red reference', 228, 252]].each { c, x, y ->
       addObject(PathObjects.createAnnotationObject(
               ROIs.createRectangleROI(x, y, 1, 1, ImagePlane.getDefaultPlane()), PathClass.fromString(c)))
   }
   ```

2. **Select the three annotations.**
3. **Press Measure spectra** with **Use annotations: Selected**, then save the set under a new name
   (for example `tutorial_pixels`).
4. **Unmix `mixed_avg_16.czi` with that set.**

The references equal the notebook's, and the unmixed image equals LUMIC's result to the last bit
of 32-bit floating point (0 of 6,786,048 values differ). These three pixels are not three pure
dyes, though: the "red" component follows the TMR image only at r 0.33, because TMR's light is
split between the "green" and "red" pixels. That is why steps 4-9 measure the references on the
single-laser images.

</details>

<a id="common-tasks"></a>
<details>
<summary><strong>Common tasks</strong></summary>

These tasks assume you can draw annotations in QuPath, set their classification and select them;
QuPath's own documentation (https://qupath.readthedocs.io) covers that.

<details>
<summary><strong>The Reference Spectra window at a glance</strong></summary>

![Reference Spectra window: the Reference set row with Load, Save, Save as and Without image names, the line "[OK] Matches this image: 32 channels, wavelengths agree within half a band", a Components table with EGFP and mCherry checked, a chart of their two emission curves, and the From annotations tab open below with Make: Automatic](images/Docs_ReferenceSpectra_Window.png)

*The window in QuPath 0.7 on Linux with a set of two LUMIC bundled curves (EGFP, mCherry) loaded
for a synthetic 32-channel test image; the **From annotations** tab is open below.*

- **Reference set:** pick a set saved in this project (`<project>/unmixing/references/`), or
  **Load...** any LUMIC reference file. **Save** writes the checked components to
  `<project>/unmixing/references/<name>.json`. **Save as...** asks for a new name and saves the set
  under that name, keeping the set you loaded. Every file is written by LUMIC's own writer and read
  back before it counts as saved, so it loads in LUMIC too.
- **Without image names**, beside **Save**: saves the set without the source image's name and file
  location and without annotation names, for a set you will share outside your lab (see
  [Sharing reference sets](#sharing-references)). The box is remembered.
- The line under it compares the set with the open image: "[OK] Matches this image: 32 channels,
  wavelengths agree within half a band", or a `[WARNING]` naming the first difference.
- **Components** table: the check box says whether a component is saved and used; double-click a
  name, or select it and press **Rename**, to edit it (it names the output channel and
  measurements); **Up** / **Down** set the output channel order; **Remove** deletes a row.
- Chart: **y:** **As stored**, **Normalized L1** or **Normalized L2**; **x:** **Wavelength (nm)** or
  **Channel number**.
- The three tabs at the bottom (**From annotations**, **From fluorophore curves**, **Find in
  image**) add components; tasks 1-3 below. Each tab's action button (**Measure spectra**, **Add
  selected as components**, **Find candidates** / **Refine with MCR-ALS**) stays at the bottom of
  the tab. The status line under the tabs says what a step is doing, including setting up or
  starting Python before the first step; **Cancel** stops a step (setup itself cannot be
  interrupted, so a step canceled during setup stops when setup finishes).
- Saving checks that there are at least two checked components, every name filled in and
  different (ignoring case), no component called `Residual`, and a set name of letters, digits,
  spaces and `- _ . ( ) +` (at most 80 characters) that is not a name Windows reserves (such as
  `CON` or `NUL`) and does not end in a period. More components than channels can be saved; the
  data check then warns (W8).

</details>

<details>
<summary><strong>1. Build reference spectra from annotations</strong></summary>

**When:** you have regions where only one dye is present: a single-stain control slide, an
unstained region for autofluorescence, or a structure that unmistakably carries one dye ("dye"
here also means a fluorescent protein). This is usually the most accurate source of references,
because it includes your filters, lasers, detector settings and sample. On a section stained with
many dyes such regions rarely exist: read *Multiplexed tissue* below before you draw.

1. **Draw one area annotation per dye**, on a region that holds only that dye. Give each a
   classification (for example `EGFP`, `mCherry`, `Autofluorescence`) or a name; the component is
   named after it.
2. **Choose Extensions > Spectral Unmixing > Reference spectra...** and open the **From
   annotations** tab.
3. **Use annotations:** **Selected** (the annotations selected in the viewer) or **All with
   class** and a class.
4. **Make:** **Automatic** (the default) makes one component per class when every annotation has a
   class, and otherwise one per annotation, named after the annotation. **One component per
   class** pools every annotation of a class into one reference and needs a class on every
   annotation (if one has none, the status line says how many and what to do, before anything
   runs). **One component per annotation** makes a separate one from each.
5. Optional, under **Advanced**: **Use only the brighter half of the pixels in each annotation**
   (off by default; leaves out the dimmer half, where noise dominates) and **Skip pixels at the
   image's maximum value (saturated)** (on by default; leaves out every pixel with any channel at
   the pixel type's maximum, such as 65535 for 16-bit, the same rule as the run's saturation
   count).
6. **Press Measure spectra.** Each new component is the mean spectrum of its pixels and appears in
   the **Components** table and the chart.
7. **Type a name in the Reference set: box and press Save.**

**Pitfalls:** a region that mixes two dyes gives a mixed reference; background inside the outline
dilutes it; saturated pixels have clipped spectra (they are skipped unless you clear the box). A
detector offset (a nonzero reading where there is no light) ends up inside the reference, most of
all in dim regions, unless you give it when you measure (scripts: `offset` or `offsetClass`; see
[Exposures and offset](#exposures-offset)).

**Multiplexed tissue.** On a section stained with many dyes, a region that holds only one marker
may not exist: autofluorescence is everywhere, and nuclear markers sit on DAPI. A reference drawn
there is the marker plus whatever else is under it, and the abundances it gives are scaled by
about 1 / purity (the marker's share of the region's light). In our check on a 32-band stack
remixed from a 7-color lung cancer field (PerkinElmer LuCa sample data, CC-BY 4.0; see
[Limitations](#limitations)), with the regions picked from the known answer (the best case a user
could draw), the best regions for the six Opal markers held only 42-60 % of their marker's light,
and the unmixed markers came out 1.5-2 times too bright, with autofluorescence moved into them.
For such samples, measure references on **single-stain control slides** (one dye each, plus an
unstained slide for autofluorescence), or, for lambda stacks, use fluorophore curves (task 2).
The relative residual in `run.txt` does not show the problem (0.035 with the exact spectra, 0.041
with the annotation references); open the `Residual` channel instead and look for tissue
structure (membranes, bright cells) rather than plain noise.

**Control slides.** Open each control slide in the same project, draw its regions, and press
**Measure spectra** on each image in turn: the **Components** table keeps the components when you
switch images, so one set collects a component from each slide (the [worked example](#worked-example)
builds a set from three images this way). Save once at the end: the saved set lists every source
image, and each component names the image it was measured on. In a script,
`referencesFromImages` does the same in one call ([Scripting](#scripting)); `grouping: 'image'`
makes one component per image, named after it. The slides must be scanned with the same channels
and gain as the sample. Exposures may differ: each component records the exposures of its slide
when the file has them (Vectra `.im3`, OME exposure times) or when you entered them, and a run
rescales the references to each sample image's exposures (data-check note I10); see
[Exposures and offset](#exposures-offset).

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
     channel (the values are saved in the reference set, not in the image). This assumes a
     spectral detector whose bands sit side by side. For an image with a few filter channels
     (broad bands with gaps between them), do not type filter centers here: the references will not
     match the scan. Measure references on single-stain control slides (task 1) instead.
   - **ZEISS LSM 980, 32 channels (LUMIC profile, idealized)** uses LUMIC's built-in detector
     profile, whose box-shaped bands are an idealization, not a measured transmission curve.
3. **Curves:** check the curves to use. The list holds:
   - LUMIC's four bundled curves: EBFP2, EGFP, mCherry and mNeptune (from FPbase);
   - curves you added with **Add CSV curve...** (an emission curve in FPbase's CSV export format);
   - curves you downloaded with **Download from FPbase...** (below).
4. **Press Add selected as components.** If part of a curve falls outside the detector, the status
   line says how much (for example "mCherry: only 89 % of the curve falls inside the detector").
   If a downloaded or CSV curve itself stops while it is still above 10 % of its peak inside the
   detector's range, the status line warns that the reference misses the dye's light beyond that
   point. Some FPbase curves are cut off this way at their short end: Opal 620 (FPbase spectrum
   6190) starts at 590 nm at 25 % of its peak, Opal 650 (6196) at 636 nm at 57 %. Measure such
   dyes on your sample instead.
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

Downloaded and added curves are kept in `<project>/unmixing/spectra-cache/`; the tab shows the
folder. Without a project the list shows LUMIC's bundled curves only, and downloading or adding a
curve needs a project.

</details>

<details>
<summary><strong>3. Find spectra in the image (candidates and MCR-ALS)</strong></summary>

**When:** you do not know every spectrum in the sample, for example autofluorescence or an
unexpected dye.

1. **Choose Reference spectra...** and open the **Find in image** tab.
2. **Sample pixels from:** **Selected annotations** or **Whole image**. **Pixels:** how many to
   sample (default 50,000, at most 200,000; 20,000-100,000 is usually enough). A large whole image
   is sampled from random 512 x 512 tiles. Both the pixel sample and LUMIC's candidate search use
   a fixed seed, so the same image, region and settings give the same candidates.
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
answer depends on the starting spectra and the number of components. Dyes whose spectra overlap
strongly can come out merged with each other or with autofluorescence while the residual stays
as flat as with the true spectra, so a flat residual does not prove the components are right. In
our check on the LuCa field, a search for 8 components found the 5 well-separated ones with the
right pattern but the wrong brightness (markers at 1.6-1.8 times the truth, DAPI at 0.87,
autofluorescence at about a third), while the three overlapping green-yellow Opals (520, 540, 570)
came out mixed with autofluorescence. Compare each found spectrum with the dye you expect. **Cancel** stops a running
search by restarting its Python process, which takes a few seconds.

</details>

<details>
<summary><strong>4. Unmix one image</strong></summary>

The steps follow the dialog from top to bottom. The script option each control sets is in
brackets (see [Scripting](#scripting)).

1. **Open the image and choose Extensions > Spectral Unmixing > Unmix images...**
2. **Reference set:** pick a set from the project, or **Browse...** for a file. **Edit...** opens
   it in Reference Spectra. The line below names the components, gives the set's channel count,
   and says what the output will hold, for example "The new image gets 3 channels: the 2
   components, then Residual."
3. **Normalize references:** **L1 (sum to 1)** is the default and the usual choice. **None (as
   stored)** and **L2 (length 1)** are LUMIC's other options. This sets what an abundance value
   means; see [Concepts](#concepts). With more components than channels it also changes which
   component gets the light: run **Preview...** with each normalization and keep the one with the
   highest mean re-mix score ([why](#identifiability)). (`normalization`)
4. **Solver:** keep **Least squares, nonnegative (LUMIC)** (the default), or choose **Poisson,
   Richardson-Lucy** for a scan with more stains than channels or for very dim images (the
   optional [Poisson solver](#richardson-lucy)). (`solver`)
5. **Subtract offset:** **None** (the default), **Median of background annotations of class**
   (pick the class of annotations you drew on background; the list also holds the classes of the
   open image's annotations; measured on each image when it runs), or **Typed per channel** (one
   value per channel, separated by commas, in the image's own pixel values). Run stays off, with
   the reason, until the class is chosen and the open image has such an annotation, or until
   there is one number per channel. (`offsetClass`, `offset`)
6. **Exposures:** a read-only line saying what was found for the open image (for example
   "2.977-15.68 ms per channel (from the .im3 file)") and for the reference set ("recorded for
   all 8 components", "2 exposure-free curves", "none for mCherry"). When the file does not record
   them, **Enter image exposures...** saves the image's exposure per channel with its project
   entry (empty removes them); runs and scripts use them. See
   [Exposures and offset](#exposures-offset).
7. **Unmix:** **Current image**.
8. **Region:** **Whole image**, or **Inside selected annotations** (the bounding box of the
   selected area annotations; pixels outside every annotation are written as 0). Unmixing only the
   tissue you need is the main way to save time on large images. (`region`)
9. **Planes:** shown only for z-stacks and time series: **Current plane** or **All z-slices and
   time points**. (`planes`)
10. **Output:** **New image with abundance channels (recommended)** or **Mean abundances as
    annotation measurements** (task 5). (`output`)
11. **Name:** of the new image; `{image}`, `{refs}` and `{date}` are filled in. Default
    `{image} [unmixed: {refs}]`. (`name`)
12. **Add a residual channel** (on by default; `residual`), **Copy annotations to the new image**
    (on; `copyAnnotations`), and **If an unmixed image already exists:** **Update it if nothing
    changed, else add** or **Add another** (`existing`; see [Running again](#running-again)).
13. Optional: **expand Advanced** to set:
    - **Python processes** (`workers`). Several processes unmix tiles side by side. They help most
      above six components, and each uses about 0.3 GB (5 channels) to 0.65 GB (32 channels) of
      memory. The box starts at the automatic count for this computer, or at the preference when
      you set one. A number you change it to is also saved as the **Python processes** preference
      ([Settings](#settings)); set that preference back to 0 for automatic.
    - **Pixels that cannot be fit:** **Write 0 and count them** (default) or **Leave them empty
      (NaN)** (`nanPolicy`).
    - With the Poisson solver, **Richardson-Lucy iterations (most)** (1 to 100,000, default 1000;
      `rlIterations`) and **Richardson-Lucy tolerance** (0 to below 1, default 0.0001; 0 runs every
      iteration; `rlTolerance`), which decide when each pixel stops.
14. **Scroll down to the Data check section** at the bottom of the dialog (or make the window
    taller) and read it ([what each line means](#data-checks)). If it lists `[WARNING]` lines,
    read them and check **I have read the N warnings and want to run anyway**.
15. **Press Run.** The **Unmixing Progress** window opens.

![Unmix Images dialog in Current image mode: reference set refs_egfp_mcherry, with the line "2 components: EGFP, mCherry; 32 channels. The new image gets 3 channels: the 2 components, then Residual.", normalization L1 (sum to 1), solver "Least squares, nonnegative (LUMIC)", Subtract offset None, Exposures not known, whole image, a new image with abundance channels named "{image} [unmixed: {refs}]", Advanced folded, the Data check starting "[OK] 1 image passes every check.", and the buttons Preview..., Create script..., Linear channels..., Cancel and Run](images/Docs_UnmixImages_Dialog.png)

*The **Unmix Images** dialog in QuPath 0.7 on Linux, at its default size, on a synthetic
32-channel test image.*

The **Unmixing Progress** window shows the tile count, elapsed time and an estimate of the time
left, the output file, **Show Python console** and **Cancel run**. Cancel asks first (**Stop run**
or **Keep running**); images already finished stay in the project, the image in progress is
discarded and its partial file deleted. Closing the window does not stop the run; **Extensions >
Spectral Unmixing > Show run progress** brings it back. When the run ends, each image gets a line
such as `[OK]   mixed_avg_16.czi -> mixed_avg_16.czi [unmixed: controls]: channels DAPI, Oregon
Green 488, TMR, Residual (32-bit abundances)`, **Open run record** shows `run.txt`, and after a
single-image run **Open unmixed image** opens the new image.

<a id="saturation-report"></a>
**Saturated pixels.** Every run counts, in each input channel, the pixels at the largest value of
the image's pixel type (255 for 8-bit, 65535 for 16-bit), over every pixel it unmixes or measures:
the whole image, or only the pixels inside the region annotations, on every plane it covers. The
values are counted as they come from the file, before any [offset](#exposures-offset) is
subtracted. When any channel has such pixels, the end of the
run shows a WARNING for that image with, per channel, the pixel count, the area in um² (pixel
count x pixel area) and the percentage of the processed pixels, then how many pixels are
saturated in at least one channel. Saturated pixels hold less than the real light, so the unmixed
values in them are wrong for every component with light in those channels. For several planes,
counts and areas are added over every plane processed, so the area can exceed the image's own
area. An image without a pixel size gets pixel counts and percentages only, never a guessed area.
Floating-point images, and 32-bit integer images, have no maximum the extension can read, so the
run says saturation could not be measured. Signed 16-bit images are counted at 32767. The same text is in
`run.txt`, the run log and Run history, and the numbers are in `run.json` (`saturation`).
**Linear channels...** (task 4b) computes no pixels ahead, so it gives an estimate from its pixel
sample instead (see task 4b).

For example, a 2048 x 2048 region of the LuCa 5-channel scan (0.498 um pixels) unmixed with four
references gave:

```
WARNING: LuCa-7color_Scan1.qptiff has saturated pixels (value 255, the largest UINT8 value) in 5 of 5 channels, as percent of the 4,194,304 pixels (1,040,181.1 um^2) processed:
  DAPI 137 pixels = 34.0 um^2 = 0.0033 %
  FITC 551 pixels = 136.6 um^2 = 0.013 %
  CY3 153 pixels = 37.9 um^2 = 0.0036 %
  Texas Red 15,239 pixels = 3,779.2 um^2 = 0.36 %
  CY5 4,650 pixels = 1,153.2 um^2 = 0.11 %
  In at least one channel: 16,038 pixels = 0.38 %
  Saturated pixels hold less than the real light, so the unmixed values in them are wrong for every component with light in those channels.
```

On the whole scan the data check does not warn (W6): only 252,414 of its 862.6 million pixels
(0.029 %) are saturated, below the 0.1 % limit for the sample. Unmixing the whole scan reports
them per channel (Texas Red 215,456 pixels = 53,432.8 um² = 0.025 %), which a cell analysis in the
region above should know about. Unmixing a region without the saturated spots, or measuring cells
away from them, avoids the problem; acquiring again with less light removes it.

**What you get:** a new project image, by default `<image> [unmixed: <reference set>]`, with one
32-bit channel per component (named after the components) plus `Residual`, shown in gray. A
component named like one of the source image's channels (for example `DAPI`) takes that channel's
display color. The source image's
annotations are copied (only those inside the region, with their IDs and measurements; detections
are not copied). The new image starts with the source image's metadata, then gets **Unmixing
kind** (marks it as an unmixed output), **Unmixing source image**, **Unmixing source entry ID**,
**Unmixing reference set**, **Unmixing references**, **Unmixing references SHA-256**, **Unmixing
run**, **Unmixing LUMIC**, **Unmixing normalization**, **Unmixing residual**, **Unmixing region**
and **Unmixed with**, which point back to the source and the references (**Unmixing references**
names the run's frozen copy, `unmixing/runs/<run ID>/references.json`), plus **Unmixing
fingerprint** and **Unmixing fingerprint parts** (below). The file is a pyramidal, losslessly compressed OME-TIFF in
`<project>/unmixing/images/`. Run cell detection on it like on any other image.

**How to tell it from the original:** its name ends in `[unmixed: <reference set>]`, its channels
are named after your components with `Residual` last (unless **Add a residual channel** was off),
its pixels are 32-bit, and its metadata has **Unmixing kind** = `Abundance channels`. It can have
as many channels as the original (4 components plus `Residual` from a 5-channel scan), so check
the channel names, not the count.

**Example.** Unmixing LUMIC's 32-band COS-7 image `mixed_avg_16.czi` with the set `controls` (DAPI,
Oregon Green 488, TMR; see the [worked example](#worked-example)) adds `mixed_avg_16.czi [unmixed:
controls]` with four 32-bit channels: **DAPI**, **Oregon Green 488**, **TMR**, **Residual**. A
5-channel filter scan unmixed with four references (DAPI, CK, CD68, Autofluorescence) also gives
five channels: **DAPI**, **CK**, **CD68**, **Autofluorescence**, **Residual**. The five output
channels hold components; the five input channels held filters.

<a id="running-again"></a>
**Running again.** Each unmixed image carries a fingerprint of everything that decides its pixels:
the source pixels that were unmixed, the image size and pixel size, the region (its bounds, planes
and each annotation's ID and outline), the reference values, the settings that change the result
(normalization, residual, unfit pixels, planes, tile size, solver, and the offset subtracted and
the exposure rescaling when they change anything) and the LUMIC and extension versions. The number of Python processes, the output name and copying annotations are not part of
it, because they do not change the pixels. With **Update it if nothing changed, else add**, a new
run on the same image with the same reference set name:

- refreshes the earlier unmixed image, keeping its detections and measurements, when the
  fingerprint is the same;
- otherwise adds a new image and leaves the earlier one, and anything you measured on it, alone.
  The run record says which parts differed. If the default name is taken, the new image's name
  gets `(run <run ID>)`.

Earlier files always stay on disk. Source pixels outside the region do not reach the output and
are not part of the fingerprint.

</details>

<a id="preview"></a>
<details>
<summary><strong>4a. Preview a small region first</strong></summary>

1. **In Unmix Images, select one area annotation** (or nothing, to use the part of the image
   visible in the viewer). **Unmix:** must be **Current image**.
2. **Press Preview...** The **Unmixing Preview** window opens with one gray panel per component
   and one for the residual.

**Preview...** unmixes one small region in memory and shows the result without saving an image.
It works on the one selected area annotation, or on the visible part of the viewer when nothing is
selected, at most 1024 x 1024 pixels (a larger region is cropped about its center). It writes a
short record (a run of kind `preview`: the image, the box, the reference set and its SHA-256, the
settings and the relative residual), so you can trace which look led to your settings. Like
**Run**, it needs an open project. When it is off, hold the pointer over it: the tooltip says
why, for example "Preview is off: preview works on the current image; choose Current image."

![Unmixing Preview of a synthetic test image with two halves: EGFP is bright on the left and dimmer on the right, mCherry only on the right, the Residual panel is black over 0 - 2899 with the line "Black = explained by the references; white = as large as the region's typical signal", and the lines below read "Unresolved pixels: 0. Residual / signal over the region: 0.01 %", a re-mix score of 1.00 for EGFP and mCherry, and "This region: no saturated pixels (value 65535, the largest UINT16 value) in any channel of the 6,144 pixels (245.8 um^2) processed."](images/Docs_Preview_SameRange.png)

*The **Unmixing Preview** window in QuPath 0.7 on Linux, on a synthetic 32-channel test image
whose two halves hold different amounts of EGFP and mCherry, contrast **Percentile 0.5 to 99.5**
and **Same range for all components**. The fit leaves 0.01 % unexplained, so the residual panel
is black.*

Each component and the residual get a grayscale panel with the value range it is shown over.
**Contrast** sets how values are scaled to gray. **Percentile 0.5 to 99.5** (the default) ignores
the darkest and brightest 0.5 % of pixels, so a few saturated pixels do not turn the rest of a
panel black; **Percentile 2 to 98** ignores more, for regions where saturation covers more than a
few pixels; **Minimum to maximum** uses the full range. Next to it, choose **Each panel its own
range** or **Same range for all components**. Contrast changes only the display: the values
under the pointer, saved images and run records are not affected.

**Reading the Residual panel.** The residual is never stretched over its own small range. It is
shown from 0 up to at least the region's typical pixel signal (the root mean square of the input,
in the residual's units), so black means "explained by the references" and white means "as large
as a typical pixel's signal". A good fit therefore looks black, even though its few remaining
counts would fill a stretched scale. When some pixels keep more than the typical signal
unexplained (saturated spots, a missing component), the contrast choice sets the top and the line
under the panel says so. The panel's range label gives the numbers.
Values under the pointer are shown in image pixel coordinates. The bottom line gives the number of
unresolved pixels and "Residual / signal over the region" (the [relative residual](#concepts), as
a percentage), then the region's [saturated pixels](#saturation-report) per channel (or that it
has none), counted over every pixel of the preview. **Preview again** reruns on the current selection; **Close** stops a preview that
is still running. The Preview uses exactly the same computation as a full run: on the test image
above, every pixel matched the saved output.

</details>

<a id="linear-channels"></a>
<details>
<summary><strong>4b. Linear channels without a file</strong></summary>

1. **In Unmix Images, choose the reference set and Normalize references.**
2. **Press Linear channels...** A question offers **Add and compare** (the default), **Add only**
   and **Cancel**.
3. **Choose Add and compare.** A new entry `<image> [linear, unconstrained: <set>]` appears in the
   Project tab, and a message gives, per component, the share of values below 0 and the Pearson r
   with the default solver.

**Linear channels...** in Unmix Images adds a project entry whose channels QuPath computes from
the source image each time they are shown. Nothing is written to disk, so it costs no disk space
and appears in about a second even for a whole slide. Each channel is a fixed weighted sum of the
image's channels: the weights are the *pseudo-inverse* of the references (normalized as chosen
under **Normalize references**), which is ordinary least squares without any constraint.

**What is different from Run.** These are linear, unconstrained results:

- values can be negative wherever the references do not fit a pixel exactly (noise, a missing
  component, background);
- they are not the default solver's result, which keeps every abundance at 0 or above; where the
  solver would set a component to 0, the linear value goes below 0 and moves the light it does not
  explain into the other components;
- there is no residual channel.

The offset and exposure settings of **Subtract offset** and **Exposures** (in Unmix Images; details under [Data requirements](#data-requirements))
apply here as they do to **Run**: the references are rescaled to the image's exposures before the
weights are computed, and the offset is subtracted with QuPath's own offset step after the
weighted sums. The run record lists what was applied.

The entry is named `<image> [linear, unconstrained: <set>]`, every channel name ends in
`(linear)`, and the entry's metadata values (listed by QuPath's **Edit project metadata...**,
and read in scripts with `entry.getMetadata()`) hold what it is (**Unmixing linear about**), the weights (**Unmixing linear weights**: one row per
component, one weight per channel, as JSON), when it was made, the reference set and its SHA-256,
and the comparison below. The run is listed in **Run history** as **Linear channels**.

**On Windows, the source image stays locked until QuPath exits** once a linear-channels entry
has been opened: closing the entry or the project does not release the file, so it cannot be
moved, renamed or deleted until you quit QuPath. (QuPath does not close the image underneath a
computed entry.)

**More components than channels is refused.** With fewer channels than components, many
different mixes fit every pixel exactly, so a linear answer would be one arbitrary choice among
them. The button is then off, and its tooltip says so; use **Run**, which writes the unmixed image
to a file with the default solver and whose data check says how well each component can be told
apart. Two references that are copies of each other, or one that is a weighted sum of the others,
are refused for the same reason.

**The comparison.** **Add and compare** (the default) also unmixes a sample of up to 20,000 pixels
with signal (from up to 16 tiles of 256 x 256 spread over the current plane) with the default
solver, and reports per component the share of linear values below 0 and the Pearson r between
the linear values and the solver's. **Add only** skips it (it needs the Python environment). The
numbers go into the entry's metadata (**Unmixing linear check**), the run record and the message
shown when the entry is added. Two examples:

| Image and set | Below 0 (per component) | Pearson r with the default solver |
|---|---|---|
| COS-7 lambda stack, 32 channels, `controls` (DAPI, Oregon Green 488, TMR) | 0.0 %, 0.0 %, 1.3 % | 1.0000, 0.9999, 0.9999 |
| LuCa slide scan, 5 filter channels, `scan4` (DAPI, CK, CD68, autofluorescence) | 26.2 %, 14.9 %, 31.0 %, 13.5 % (60.7 % of pixels have at least one) | 0.8134, 0.9996, 0.8970, 0.9408 |

**Saturated pixels.** The same pixel sample is counted for [saturated pixels](#saturation-report)
per channel, with **Add only** too (reading pixels does not start Python). Linear channels compute
nothing ahead, so this is an estimate from the sample, labeled as one: per channel the sampled
pixels at the maximum value and their percentage of the sample, no areas. A sample without them
says "none in the sample", not that the image has none; **Run** counts every pixel it unmixes. The
estimate is in the message shown when the entry is added, the entry's metadata (**Unmixing linear
saturation (sample)**), the run record (`build.saturation`, with the sample in `sample`) and Run
history (**Images** "1 read, saturated").

On the lambda stack, the linear channels are as good as the solver's result for looking at the
image. On the 5-channel scan with 4 components they are not: use them to look around, and use
**Run** for anything you measure.

**It keeps working without this extension.** The entry is built only from QuPath's own image
transforms, so it opens, and gives the same values, after a project is closed and reopened and in
a QuPath that does not have this extension installed (checked in QuPath 0.7 on Linux by reading
pixels back and recomputing them by hand from the stored weights). It reads the source image each
time, so it changes if the source file changes, and it needs the source file to stay where it is
(QuPath's **Update URIs** repairs moved files as for any entry).

**Several planes.** The weights apply to every z-slice and time point. The comparison uses the
plane shown in the viewer.

</details>

<a id="measurements"></a>
<details>
<summary><strong>5. Mean abundances as annotation measurements</strong></summary>

1. **In Unmix Images, choose Output: Mean abundances as annotation measurements.** No new image is
   made. The region switches to **Inside selected annotations** for the current image.
2. **Select the annotations.** For project images, choose **Inside annotations of class** and a
   class instead (Run stays off until you do).
3. **Press Run.**
4. **Choose Measure > Show annotation measurements** to see the values; their columns start with
   `LUMIC:`.

Each annotation gets:

- `LUMIC: <component> mean abundance`, one per component: the mean over the annotation's pixels
  that could be fit (pixels at 0 in every channel count as 0), on the scale the normalization sets
  ([Concepts](#concepts)). With L1 it is detected signal summed over channels, in the image's
  units.
- `LUMIC: Relative residual`: ‖measured - fitted‖ / ‖measured‖ over those pixels, as a fraction.
- `LUMIC: Unmixed pixels`: every full-resolution pixel whose center lies in the annotation,
  unresolved ones included.
- `LUMIC: Unresolved pixels`: the pixels with a non-finite value or no solver answer, left out of
  the means and the relative residual.

Each measured annotation's metadata also names the run ID, the reference set, its SHA-256 and the
normalization, so an exported measurement table can be traced to its run. A later run writes the
measurements again under the same names and updates that metadata.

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
3. **Unmix:** choose **Project images**.
4. **Check the images in the list.** **Filter by name...** and **Metadata:** narrow the list;
   **Select all** and **Select none** act on the images shown. Images that are themselves unmixed
   outputs start unchecked and are never unmixed again.
5. **Region:** **Whole image**, or **Inside annotations of class** and a class (a selection
   cannot apply to many images).
6. **Name:** in Project images mode it must contain `{image}`, or the new images would share one
   name.
7. **Scroll down to the Data check** and read it; it covers every checked image. Refused images
   are skipped; Run stays available for the rest. If the check lists warnings, check **I have read
   the N warnings and want to run anyway**. You do this for every run; it is never remembered.
8. **Press Run.** One run, one run ID, one record. A failing image is recorded as failed and the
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
  runs the same data check (with the run's solver) and then unmixes the same images with the same
  settings.
  1. **Copy** it, **Save to project** (to `<project>/unmixing/scripts/unmix_project_<stamp>.groovy`)
     or **Open in Script Editor**.
  2. **Run it once with Run**, not **Run for project**: it handles every image itself (if run per
     image, only the first call does the work).
- Each run folder holds `rerun.groovy`, which replays that run with the run's own copy of the
  reference set and the run's settings (with the default **Update it if nothing changed, else
  add**, it refreshes the same output images when the inputs are unchanged; see
  [Running again](#running-again)).
- Each unmixing adds a step **Spectral unmixing (LUMIC)** to the source image's **Workflow**
  history, which repeats the unmixing of that image with the run's copy of the references. For a
  run inside selected annotations, the step names those annotations by ID, so a replay uses the
  same region whatever is selected then.

Both scripts also run headless: `QuPath script -p "<project.qpproj>" "<script file>"`. A replay
says per image whether it matched the original run (**SAME**) or not (**DIFFERENT**, with the
parts that differed, for example changed source pixels or a moved annotation); a difference is a
warning in the outcome and the record.

Safe to edit in a generated script: the list of image names and the option values (see
[Scripting](#scripting)). The header records the LUMIC version, the reference file's SHA-256 and
the citation. The script also passes that SHA-256 as `referencesSha256`: if the reference set has
been saved again with other values since, the script stops with "The reference set ... has
changed since this script was made ..." and says how to use either the original copy or the
current values. **To use another reference set**, change the reference file and also delete the
`referencesSha256: '...'` entry from the options; otherwise the script stops with that same
message. Create script writes `workers: 0` (automatic, sized for whatever computer
runs it) unless you changed the count, and `failOnWarnings: true` when the data check showed
warnings you had not acknowledged.

**Many images: start one run for all of them.** Each run starts its Python processes (fewer for small
images: never more than the image has 512-pixel tiles). Running the workflow step through **Run
for project** starts one run per image, so for many images Create script or one `unmixProject`
call (generated scripts make one call) is faster.

In current-image mode with **Inside selected annotations**, a selection cannot be scripted, so
Create script writes a whole-image script and says so.

</details>

<details>
<summary><strong>8. Look back at earlier runs</strong></summary>

**Extensions > Spectral Unmixing > Run history...** opens the **Unmixing Run History** window. It
lists every run of the project, newest first, with **Started (local)**, **Run** (what the run
did: **Unmix**, **Preview**, **Linear channels**, or a reference step such as **Measure annotations**, **Curves to
references**, **Find candidates**, **MCR-ALS**, **Save reference set**, **FPbase download**),
**Images** (per-status counts for an unmixing run, plus "1 saturated" for images with
[saturated pixels](#saturation-report); "1 read" for a reference step or Preview that read one
image, "1 read, saturated" for a Preview or Linear channels run with saturated pixels), **Reference set**, **Components**, **Normalization**, **LUMIC** and **Outcome**.
**Filter** keeps runs with that text in any column; **Show runs for this image only** keeps runs
that read or wrote the open image, reference steps and Previews included. Selecting
a run shows its `run.txt`. The buttons:

- **Open run folder** opens the run's folder in your file browser.
- **Show rerun script** shows the run's `rerun.groovy`.
- **Load its reference set** opens Reference Spectra with the run's copy of the references.
- **Copy details** copies the run's record to the clipboard. It names every image, the output
  files and the project folder.
- **Copy without image names** copies the same record with image names, image and output file
  names, the project folder and your home folder replaced by labels (`image 1`, `<output file 1>`,
  `<project folder>`, `<home>`), for a public bug report. Reference set, component and class names
  stay, so read the text before you post it.

What the records hold is under [Reproducibility](#reproducibility).

</details>

<details>
<summary><strong>9. Read the Python console</strong></summary>

**Extensions > Spectral Unmixing > Python console** shows the messages from the Python side, one
prefix per process (`[Unmixing Python w0]`, `w1`, ...). Normal output includes `LUMIC 0.1.0
loaded` when a process starts. A failure shows a Python error and traceback; error messages in
the other windows end with "Details: Extensions > Spectral Unmixing > Python console." **Clear**,
**Auto-scroll** and **Save to file...** (default name `unmixing_python_console.log`) are at the
top. Attach the saved file to a bug report (it contains folder paths; read it first). The same
lines also go into the run's `run.log`.

You can ignore `WARN The lock file is up-to-date but uses an older format (v6)`. The package
installer prints it once per Python process when a newer installer is on the computer. It does not
change which package versions are installed.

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
  `failOnWarnings: true` is set; then the images with warnings (their own, or warnings about the
  reference set) are skipped with the warning codes, and the others run. The record says how
  warnings were passed (acknowledged in the dialog, or by the script option).
- **`[NOTE]`**: information only.
- **`[OK]`**: the images that pass every check.

The run record keeps the same lines with a code (E for refused, W for warning, I for note), so
records can be searched.

| Code | Tag | Rule |
|---|---|---|
| E1 | Refused | RGB image. Unmixing needs one channel per detector band. |
| E2 | Refused | Fewer than two channels. When the image has as many z-slices or time points as the set has channels, the message says they may be the channels ([Channels stored as z-slices](#channels-stored-as-z-slices)). |
| E3 | Refused | The image's channel count differs from the reference set's. "References must have the same channels, in the same order, as the image. Try: build references on this image (Reference Spectra), or use a set made with the same detector setup." |
| E4 | Refused (every image) | The reference set cannot be read, or has a component that is all zeros. |
| E5 | Refused | The image cannot be read, or there is not enough free disk space: room for the new image uncompressed (every pyramid level), plus working files of about a third of its full-resolution level while it is written, counting the earlier images of the same run. |
| E6 | Refused | The output file path would be longer than 240 characters. "Move the project to a shorter folder. Shortening the image name helps only while it is under 60 characters: image and set names in the file name are cut to 60 and 30." |
| E7 | Refused | The image is already unmixed: a PerkinElmer inForm component file (its TIFF description says `IsUnmixedComponent`), or an output of this extension. Its channels are abundances, not detector bands; unmix the original acquisition. |
| W1 | Warning | A channel's wavelength differs from the reference set's: by more than half the reference's band width, or 5 nm when the set has no band widths. The first differing channel is named, with a count. |
| W2 | Warning | Channel names differ from those of the image the reference set was measured on. |
| W3 | Warning | Channel names or order differ from most images in the run. |
| W4 | Warning | No pixel size, or a pixel size more than 2 % away from most images'. Unmixing is per pixel; this matters later for cell sizes. |
| W5 | Warning | Bit depth differs from most images, or the pixel type differs from the image the reference set was measured on. |
| W6 | Warning | More than 0.1 % of sampled pixels are at the maximum value of the pixel type (65535 for 16-bit) in at least one channel. Gives the sampled percentage per channel, labeled as an estimate from a sample: "Saturated pixels do not follow the linear model, so their abundances are wrong; the run counts every pixel it processes and reports the exact numbers. Try: acquire again with lower laser power or gain, or unmix a region without them." |
| W7 | Warning | Floating-point pixels and no channel wavelengths. This is what most exported unmixing results look like; unmix the raw detector channels instead. |
| W8 | Warning (every image) | More components than channels. Many sets of abundances can then fit a pixel equally well, so the answer is not unique in general; nonnegative abundances still separate a component that no mix of the others reproduces. Lists each component's distance from the nearest nonnegative mix of the other references (0 = reproduced exactly, 1 = nothing in common; see *Can these references be told apart?* below). Also says that the normalization changes which component gets the light, not only the scale, and suggests the [Poisson solver](#richardson-lucy), which depends much less on it. With the Poisson solver chosen, the last part instead gives our measurement of how little the normalization changed its answer, and says the answer is still one of many. |
| W9 | Warning (every image) | A component is close to a nonnegative mix of the other references (distance below 0.25), with any number of components; the line names the mix. Below 0.02 the pixel values alone cannot tell that component's light from the mix: the solver still gives an answer, preferring the fewest components, which is right where those stains do not overlap and wrong where they do. The component's entry in the run record is flagged. To measure it, record more channels (a lambda stack) or image that stain on its own slide. |
| W11 | Warning | The image's channels were acquired at different exposures but some references have no recorded exposures, or the references were measured at separate exposures but the image's are unknown. Nothing can be rescaled, so unless the exposures happen to match, the unmixed values are wrong. "Record the references' exposures (`UnmixingScripts.setReferenceExposures`)" or "Enter the image's exposures". |
| I1 | Note | Wavelengths unknown for the image or the set; only the channel count was checked. |
| I2 | Note | The image has z-slices or time points; says whether only the current plane or every plane is unmixed. |
| I3 | Note | More than six components: they are fit pixel by pixel (LUMIC's nnls method), several times slower than up to six. More Python processes help, and so does the optional [GPU solver](#gpu-solver) (NVIDIA cards). |
| I4 | Note | At most eight integer channels with no wavelengths, or with wavelengths more than 20 nm apart (median gap). If these are filter channels rather than a lambda stack, unmixing corrects crosstalk between them. Every dye on the slide, autofluorescence included, needs a reference, and with more components than channels the result depends on how different their signatures are (W8). Measure references on single-stain control slides scanned with the same filters; emission curves need detector bands. |
| I10 | Note | The references were measured at other exposures than this image, or are exposure-free curves; each is rescaled, channel by channel, to the image's exposures before the fit. Gives the range of factors (image / reference exposure) per component and names the exposure-free ones. Rescaling assumes counts proportional to exposure once the offset is removed. A note, not a warning: it needs no acknowledgment and `failOnWarnings` does not skip the image. |
| I20 | Note | The [Poisson solver](#richardson-lucy) is chosen. Names it, says it expects pixel values with any camera offset or background already subtracted (values below 0 are set to 0 and counted in the run record), and that it is slower than NNLS on the processor. Replaces I3. Numbered in the 20s, which are kept for the Poisson solver. |

W3, W4 and W5 compare an image with the other images of the same run (only those with the
reference set's channel count), so the same image can get them in one run and not in another.

<a id="identifiability"></a>
**Can these references be told apart?** Two numbers answer this, one before the run and one
after.

- *Distance from the nearest mix* (W8, W9, and `components` in the run record), before the run:
  each reference is scaled to length 1 and fit with a nonnegative mix of the other references; the
  distance is what is left over. 0 means some mix of the others reproduces that reference exactly
  in these channels, 1 means it shares nothing with them. It depends only on the reference set.
  Thresholds: below 0.25 is a W9 warning (close to a mix), below 0.02 the W9 line says the pixel
  values alone cannot tell it apart. Example, PerkinElmer's 5-filter LuCa scan with its 8 stains
  (signatures measured from the scanner maker's own unmixing): PD-L1 0.773, CD8 0.489, FoxP3 0.205,
  CD68 0.574, PD-1 0.088, CK 0.404, DAPI 0.771, autofluorescence 0.000 (it equals 0.61 DAPI + 0.59
  PD-L1 + 0.30 FoxP3 + 0.21 CD68). A distance of 0 does not mean the stain is lost: with L2
  normalization autofluorescence still came out at r 0.79 against the scanner maker's unmixing
  (best raw channel 0.59), because the solver prefers few components and the stains rarely overlap.
  With L1 it came out as 0 everywhere.
- *Re-mix score* (run record, `run.txt`, run log, Preview), after the run, on a sample of at most
  20000 pixels of the image or region: unmix them, shuffle each component's abundances across the
  pixels, mix them back through the references with Gaussian noise of the fit's RMS residual in
  each channel, unmix again, and take the Pearson r between the shuffled and recovered abundances,
  per component. It uses the run's own solver and normalization. 1 means the component was
  recovered exactly; components below 0.90 are named. **It is a ranking, not an accuracy**: the
  references are exactly right by construction, so it is optimistic and does not predict r. On
  LuCa it ranked the components as their agreement with the scanner maker's unmixing did (Spearman
  0.96, 0.96 and 0.98 for normalization none, L1 and L2). With normalization none it gave CD8 0.865
  and FoxP3 0.866, everything else 0.954-1.000 (agreement r 0.694 and 0.738, the rest 0.912-0.969);
  with L1 FoxP3 0.617, PD-1 0.851, CD8 0.880 (r 0.364, 0.688, 0.616). A component that is 0 in
  every sampled pixel has no score (`n/a`). The line also gives the mean over all components, with
  `n/a` counted as 0.

With more components than channels, the normalization changes the result itself, not only its
scale: on LuCa (pixels averaged in 4 x 4 blocks, with a fitted offset removed), FoxP3 agreed
with the scanner maker's unmixing at r 0.36 with L1, 0.77 with L2 and
0.74 with none, and autofluorescence came out as 0 everywhere with L1 and none. Run Preview with
each normalization and prefer the one with the highest mean re-mix score. On LuCa the mean was
0.913 for L2, 0.830 for none and 0.782 for L1, the same order as the mean agreement with the
scanner maker's unmixing over the 8 components (0.857, 0.771, 0.669, a lost component counted as
0); on raw full-resolution pixels the order was the same (0.902, 0.821, 0.768). The lowest single
score is a weaker guide: over the 7 stains without autofluorescence it preferred none, while the
lowest agreement was better with L2 (0.725 against 0.694).

**Where wavelengths come from.** QuPath stores channel names and colors, not wavelengths. The
check reads each channel's emission wavelength from the file's OME metadata when Bio-Formats
provides it, otherwise a number in the channel name (exactly one "NNN nm" per name). A name
that marks the number as an excitation wavelength ("355 nm ex", "Ex 488 nm", "Laser 561 nm")
gives none, since it says nothing about the detector band. Otherwise the image gets I1.

**The saturation sample** (W6, integer pixel types only) reads part of the first z-slice and time
point to stay fast: up to about 4 million full-resolution pixels as 512-pixel tiles spread across
the image (the whole image when it is smaller). It never reads a reduced pyramid level, where
averaging hides small saturated spots. Saturation concentrated in a small area (one bright cell)
can still fall between the sampled tiles. The percentages are estimates from that sample, per
channel; every run then counts every pixel it processes and reports the exact numbers (see
[Saturated pixels](#saturation-report)). The record names what was sampled.

"Saturated" means the maximum of the pixel type. A camera whose own maximum is lower than its
file's (12-bit data saved as 16-bit saturates at 4095) is not detected, and the extension does not
guess one. We looked for such a ceiling in our test data and found none that could be stated as a
fact. The ZEISS CZI and Vectra `.im3` files report 16 significant bits, the same as their container.
In the four COS-7 high-SNR files, the follicular lymphoma core with three of its library `.im3`
files, and the two Guo images, no channel piles up at a value below the type maximum: each
channel's highest value occurs once or twice, and the `.im3` values reach above 5,000, so they are
not raw 12-bit counts. The LuCa scan, whose metadata names a 12-bit camera stored as 8-bit, piles
up at 255, the type maximum (215,456 Texas Red pixels at 255, 4,910 at 254), which the count does
see. Check images from such detectors yourself.

The dialog adds `[NOTE]` lines of its own, for example when an image already has an unmixed
image that will be updated or added to.

</details>

<a id="data-requirements"></a>
<details>
<summary><strong>Data requirements</strong></summary>

- **One channel per detector band** (a lambda stack), at least two channels. Not an RGB image,
  and not an image other software already unmixed: refused as E7 when the file says so (an inForm
  component file, or this extension's output), warned as W7 when it has floating-point pixels and
  no wavelengths. An unmixed export stored as whole numbers (8- or 16-bit) without such a flag is
  not recognized; check that the image's channels are detector bands or filters, not dyes.
- **Filter channels.** A few filter channels can be run too: that corrects crosstalk between the
  filters. Every dye on the slide needs a reference, and the references should be measured on
  single-stain control slides scanned with the same filters (a multiplexed section has no
  single-stain areas, and emission curves need detector bands). Dyes read through the same filter
  have nearly the same signature and separate poorly. The data check notes such images (I4) when
  they have at most eight integer channels and either no wavelengths or wavelengths more than
  20 nm apart; with more components than channels W8 applies too.
- **References with the same channels, in the same order** as the image, recorded with the same
  detector settings (gain, laser power, pinhole) and **either the same exposure in each channel or
  recorded exposures**. QuPath does not see gain, laser power or pinhole, so the check cannot
  compare them. Exposures it can use: when the references and the image both record theirs, each
  reference is rescaled to the image's exposures before the fit, and the data check says so
  (note I10); when only one side records them while the channels used different exposures, the check
  warns (W11). See [Exposures and offset](#exposures-offset).
- **No saturated pixels** where it matters. LUMIC does not check for saturation; the data check
  warns on a sample, and every run reports the exact count per channel at the end.
- **No detector offset, or one you give.** Unmixing assumes a pixel with no light reads 0 in every
  channel. An offset (dark level, or a background glow on glass) adds to every abundance and to
  the residual, and annotation references measured on dim regions include it. Acquire with the
  offset at zero, or give it to the run (values per channel, or a background annotation class whose
  median is measured on each image); see [Exposures and offset](#exposures-offset).
- **Z-stacks and time series:** the dialog offers the current plane or every plane; scripts unmix
  every plane unless `planes: 'current'` is set.
- **File formats:** anything QuPath opens. A CZI file is read by QuPath (through Bio-Formats), not
  by LUMIC's own CZI reader.

<a id="channels-stored-as-z-slices"></a>
**Channels stored as z-slices.** Some files store the channels as z-slices or time points, so
QuPath opens them as one channel with several planes; ImageJ TIFF stacks often do (the header
says `slices=8` instead of `channels=8`). The data check refuses such an image as E2 and, when the
number of planes equals the reference set's channel count, says so. With the image open, run this
in **Automate > Script editor**. It adds a
second project image that shows each z-slice as a channel, without writing any pixels:

```groovy
import qupath.lib.images.ImageData
import qupath.lib.images.servers.TransformedServerBuilder

def server = getCurrentServer()
int n = server.nZSlices()
def planes = (0..<n).collect { z -> new TransformedServerBuilder(server).slice(z, z + 1, 0, 1).build() }
def channels = new TransformedServerBuilder(planes[0]).concatChannels(planes.drop(1)).build()
def entry = getProject().addImage(channels.getBuilder())
entry.setImageName(getProjectEntry().getImageName() + ' (slices as channels)')
def data = entry.readImageData()
data.setImageType(ImageData.ImageType.FLUORESCENCE)
setChannelNames(data, *(1..n).collect { 'Slice ' + it })
entry.saveImageData(data)
getProject().syncChanges()
getQuPath().refreshProject()
```

For time points, slice along t instead: `.slice(0, 1, t, t + 1)` with `server.nTimepoints()`.
The new entry is called `<image> (slices as channels)`, with channels `Slice 1` to `Slice N`.
Unmix the new image. On the 8-channel Pdot TIFF of Poudel, Guo and Vaughan's data set
(Zenodo, 2024, [doi:10.5281/zenodo.11100240](https://doi.org/10.5281/zenodo.11100240)), the new
image's pixels equal an OME-TIFF written with the slices as channels, value for value. Outside QuPath, Fiji does the same
with **Image > Hyperstacks > Re-order Hyperstacks...** (swap slices and channels), saved as
OME-TIFF.

</details>

<a id="exposures-offset"></a>
<details>
<summary><strong>Exposures and detector offset</strong></summary>

Both are applied before the fit and written to the run record (each image's `inputs` entry) and
the run log.

- *In the dialog:* **Subtract offset** sets the offset, the **Exposures** line shows what was found
  for the image and the set, and **Enter image exposures...** records an image's exposures when its
  file has none. Rescaling needs no setting; the data check shows I10 or W11.
- *Where exposures come from.* For an image: the `exposures` option of a script, if given; else
  the project entry's metadata `unmixing.exposures_ms` (enter it with
  `UnmixingScripts.setImageExposures`); else the file: the per-band exposure records of a Vectra or
  Nuance `.im3` file (Bio-Formats does not pass them on, so the extension reads them itself), or
  the OME plane exposure times of a file Bio-Formats reads (those of the first z-slice and time
  point, used for every plane). Otherwise they are unknown. For a reference built from
  annotations: the exposures of the image it was measured on, the same way, stored with that
  component in the set. Fluorophore curves are **exposure-free** (signal per unit time): the set
  marks them so (`exposure_free`), and curves in sets saved before that are recognized by their
  source; nothing to enter. Older annotation sets and found spectra have no exposures; record
  them with `UnmixingScripts.setReferenceExposures`.
- *What a run does with them.* Each reference is multiplied, channel by channel, by image exposure
  / reference exposure, so the output stays in the image's counts; an exposure-free curve is
  multiplied by image exposure / the image's longest exposure (a curve has no absolute unit, so
  only the ratios between channels matter). This needs the image's exposures and, for every
  component that is not exposure-free, its own; otherwise nothing is rescaled. Equal exposures
  change nothing (the numbers and the fingerprint are the same as without exposures). Rescaling
  assumes counts proportional to exposure once the offset is removed, so give the offset too when
  there is one. `exposures: 'ignore'` turns rescaling off.
- *Offset.* `offset: [..]` (one value per channel) or `offsetClass: 'Background'` (the median of
  each channel over the pixels in that image's area annotations of the class, measured on every
  image of the run; an image without one fails with the reason). It is subtracted from every pixel
  of the image except all-zero pixels (outside the region, or no data), which stay 0. Values can go
  below 0; the fit takes them as they are. Give the same options to `referencesFromAnnotations` or
  `referencesFromImages` and the measured references have the offset removed too (the background
  annotations are then not measured as components); each component records the offset it had
  removed.
- *Offset units.* The offset is in the image's stored pixel values (the numbers QuPath shows under
  the pointer for the original image), not in camera electrons or a vendor's rescaled units.
  Exposure rescaling changes only the references, never the image, so the offset is the same
  whatever the exposures. `offsetClass` reads each background annotation on its own z-slice and
  time point, takes one median per channel over all of them, and subtracts that value from every
  plane.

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
Above six, the extension makes the same per-pixel calls as LUMIC's own `nnls` method (SciPy's
`nnls`, in LUMIC's batches, with LUMIC's retry for a batch it cannot solve) but calls SciPy
directly instead of through scikit-learn, which is about four times faster; the results are
identical to the last bit (tested against LUMIC). Each image's record names the solver that ran.
The optional [Poisson solver](#richardson-lucy) fits a different noise model instead.

**Normalization and the abundance scale.** An abundance has no fixed unit; it is measured against
the reference spectrum's own scale. Before the fit, each reference is scaled:

- **L1 (sum to 1)**, the default: each reference sums to 1 over its channels. Then an abundance is
  the part of the pixel's detected signal, summed over all channels, that the fit assigns to that
  component (exactly so only where the residual is small). It is in the image's intensity units
  times channels, so abundances of different components in one run are on one scale of detected
  signal, provided the references are right. A different reference set, even for the same dyes
  measured another way, gives different values, so compare abundances only between runs that used
  the same set and normalization. It is not the amount of dye: dyes differ in brightness, in
  excitation at your laser lines and in detector response. Exposure rescaling (note I10) changes a
  reference's shape across channels; L1 then removes its overall scale, so abundances stay in this
  image's counts summed over channels.
- **None (as stored)**: an abundance of 1 means as bright as the reference, after any exposure
  rescaling (note I10). That has a physical meaning only for annotation references (1 = that
  region's mean, at this image's exposures when the reference was rescaled); curve references are
  on an arbitrary scale and MCR-ALS references are stored L1-normalized.
- **L2 (length 1)**: each reference has length 1; the abundance is the signal along that spectrum.
  A broad spectrum and a narrow one carrying the same signal get different abundances, so L2
  abundances are not comparable between components whose spectra differ in width; use L1 for that.

With no more components than channels, normalization changes the scale of each abundance map,
not the separation: the fitted spectra, and so the residual, are the same. With more components
than channels it can also change which component gets the light (see
[Can the stains be told apart?](#concepts-identifiability)). Compare abundances only between runs
made with the same references and normalization; both are in every run record.

Abundances are not in the units of a microscope or scanner maker's unmixing (inForm, ZEN, LAS X)
and cannot be compared with them value for value; compare patterns, for example a correlation over
the same cells. That is how the checks under [Limitations](#limitations) compare with inForm.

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
the image's intensity units. A high residual points to a missing component, a wrong reference,
saturation, or misregistered channels. A low residual does not rule them out: see *Every component
must be in the reference set* below, and task 3. The residual is per channel, while an L1
abundance is summed over channels, so compare the residual with the pixel's per-channel intensity,
not with an abundance.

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

**Every component must be in the reference set.** Each pixel gives one equation per detector
channel, and the fit can only use the references you give it. Light from a dye, protein or
autofluorescence that is not in the set is split among the components that are, as far as their
spectra can imitate it, and only the part they cannot imitate reaches the `Residual` channel. A
missing component can therefore leave a low residual and inflate other abundances. With as many
components as channels, any pixel the references can reproduce with nonnegative amounts has a
residual of zero, whatever is missing, so the residual is most informative when the image has more
channels than components. Removing a reference for a dye that is present does not help; it moves
that dye's light into the others. For example, with the four references DAPI, CK, CD68 and
autofluorescence on PerkinElmer's 5-filter LuCa scan, a pixel holding only PD-1 is reported as 71
CK and 34 CD68 (L1 units, from 100), with a residual about 13 % of the per-channel signal
(calculated from signatures measured on that scan).

<a id="concepts-identifiability"></a>
**Can the stains be told apart?** Unmixing can separate two stains only as far as their reference
spectra differ in the image's channels. Two things limit it. First, a reference that looks like a
mix of the others: if some nonnegative mix of the other references reproduces it, the pixel values
alone cannot say whether the light came from that stain or from the mix. The solver still gives
an answer: it prefers the fewest components, which is right where those stains do not overlap and
wrong where they do. Second, more components than channels: then many sets of abundances fit a
pixel equally well, so the answer is not unique, and the normalization changes which component
gets the light. The extension runs such sets, but tells you how close each reference is to a mix
of the others before the run (W8, W9) and how well each component came back in a test after it
(the re-mix score). For a unique answer, record more channels than components.

Example: PerkinElmer's LuCa slide scan has 5 filter channels and 8 components (7 stains plus
autofluorescence). Each component's distance from the nearest mix of the others (0 = reproduced
exactly, 1 = nothing in common) was PD-L1 0.773, CD8 0.489, FoxP3 0.205, CD68 0.574, PD-1 0.088,
CK 0.404, DAPI 0.771 and autofluorescence 0.000: in these five channels autofluorescence equals
0.61 DAPI + 0.59 PD-L1 + 0.30 FoxP3 + 0.21 CD68. A distance of 0 does not mean the stain cannot
be recovered. With the 8 signatures measured from the scanner maker's own unmixing (the best case;
a user would not have them), unmixing with L2 normalization gave every component at r 0.725-0.974
against that unmixing (on pixels averaged in 4 x 4 blocks, with a fitted offset removed),
autofluorescence 0.79 (its best raw channel: 0.59), because the stains
rarely overlap. With L1 normalization autofluorescence came out as 0 everywhere and FoxP3 fell to
r 0.36. These numbers come from one dataset; for your own set, read the distances in the data
check and the re-mix scores, explained under [the data check](#identifiability).

**Unresolved pixels.** Pixels the solver returned no answer for, and pixels with a non-finite
value in any channel. With the default **Write 0 and count them**, an unresolved pixel gets
abundance 0, and the count goes in the run record. Its residual is the whole pixel when the solver
failed, and 0 when the input itself was not finite. With **Leave them empty (NaN)**, they are NaN
in every output channel. Pixels that are zero in every
channel (including pixels outside the chosen annotations) get abundance 0 and residual 0 without
a fit.

**Detector channels (bands).** A reference spectrum is one value per band, so it only fits the
same bands. A reference made on another microscope, or with other detector settings or exposures,
does not transfer. The more alike two reference spectra are in those bands, the more noise moves
between their abundance maps; the data check measures this as the distance from the nearest mix
(W9), and the chart on the Reference Spectra window (**Normalized L1**) shows the shapes.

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
images/<image>__<set>__<run ID>.ome.tif    unmixed images (never overwritten; see below)
runs/index.tsv                             one line per finished run
runs/<run ID>/run.json                     the full record, machine-readable
runs/<run ID>/run.txt                      the same record for people
runs/<run ID>/run.log                      timestamped events and Python messages
runs/<run ID>/references.json              a copy of the reference set used
runs/<run ID>/rerun.groovy                 replays this run
scripts/unmix_project_<stamp>.groovy       scripts saved from Create script
spectra-cache/                             downloaded and added curves
.temp/                                     working files (lower pyramid levels while an image is written), deleted after each image
```

A run ID looks like `20261202-134950-3c6797` (date, time, a short code). An image name longer
than 60 characters is cut to its first 51 characters plus `~` and 8 hexadecimal characters taken
from a SHA-256 of the whole name, so images whose names differ only at the end (field
coordinates, for example) get different files; a file name already used gets `-2`, `-3`, ...
before `.ome.tif`.

**Output layout, for reading the files outside QuPath.** The components are stored as interleaved
samples: one plane whose pixels each hold every component in order, then the residual (axes `YXS`
in tifffile's terms), with the channel names and pixel size in the OME-XML. In Python,
`tifffile.imread(path)` returns an array of shape (height, width, components + 1), so component
`k` is `image[..., k]`, not `image[k]` (which is the first row). Reading one component
decompresses all of them.

The record holds: status (`complete`, `partial`, `failed`, `canceled`, or `skipped` when nothing
failed and nothing ran, shown as **Nothing run** in Run history) and what started the run
(dialog, script, generated script, rerun); the extension, LUMIC, QuPath and Java versions and the
operating system; the reference set's name, file, SHA-256 fingerprint, component names and
wavelengths, and its copy; the settings (normalization, residual, unfit pixels, planes and, for
the current plane, its `z` and `t`, region and region class, output, tile size, Python processes,
solver) and the run's handling choices (existing image policy, name, copying annotations, how
warnings were passed); the Python, numpy, scipy and scikit-learn versions of the Python processes
(filled once they start; a run that unmixed nothing says "Python not started in this run");
every data-check line; and for each image its size, channels, pixel size, outcome, output file
and entry, tile count, time, the solver that ran, counts of solved, all-zero and unresolved pixels, the relative
residual, a SHA-256 of the computed pixel values, the fingerprint and its parts (including a
SHA-256 of the source pixels that were unmixed), what the saturation sample read, the saturated
pixels counted over everything processed (`saturation`: the value counted, processed pixels and
um², and per channel the pixels, um² and percent, or why it could not be measured), and the re-mix
score (`remix_score`: the score per component, the components below 0.90, how it was made with
its noise model, the pixel sample and the seed, or why it was not computed), and what went in
before the fit (`inputs`: the image's exposures and where they came from, whether and by which
factors the references were rescaled, and the offset subtracted and how it was obtained). For each output
component, `components` gives its distance from the nearest mix of the other references, that
mix, and a verdict (`separable`, `close to a mix of the others`, `matches a mix of the others`);
`run.txt` marks a component that matches a mix as FLAGGED, and the unmixed image's metadata names
it under **Unmixing components matching a mix**. Preview records the same two in its own run
record. When the reference set used curves downloaded from FPbase, the record names the
address, the download date and the cache folder, and `run.txt` credits FPbase.

The region's annotation IDs and outlines are part of the fingerprint, in `run.json` and the output
image's metadata, so a record shows which area was unmixed and a replay notices when an
annotation moved.

The pixel hash makes a replay checkable: `rerun.groovy`, the generated script and the workflow
step all gave the same hash as the original run in our tests, on the same computer. On another
computer or operating system the last bits of the values, and so the hash, may differ; compare
the images within a tolerance there.

**Not recorded:** detector gain, laser power and pinhole, which QuPath does not see, and an offset
you did not give. The
full list of Python package versions is fixed by the lockfile of the extension release named in
the record (a development build, `-SNAPSHOT`, names no fixed release).

Each saved reference set also records how it was made (from annotations, curves or candidates),
the image and annotations it came from, and the LUMIC version, inside LUMIC's own file format.
Building references leaves run records too, one per step (measuring annotations, sampling curves,
finding candidates, MCR-ALS, saving, FPbase downloads), with the step's settings, the annotations'
IDs and outlines, and the components it made; saving freezes a copy of the set in its run folder.
Every component carries the ID of the run that made it (`run_id` in its provenance; annotation
components also record `skip_saturated` and `brighter_half`), so a saved set leads back to how
each row was derived. A script build is one run that includes the save.

**Absolute paths in records.** `run.json` and `run.txt` hold the project folder and each source
image's location as full paths, which include your user name and folder layout. Before you
publish run records (as supplementary material, for example), use **Copy without image names**
for the text, or replace those paths by hand in the files.

<a id="sharing-references"></a>
**Sharing reference sets.** A set built from annotations stores the source image's name, entry ID
and file location, and every annotation's name. A set built from several images (single-stain
controls, for example) lists every source image, and each component names the image it was
measured on. In a pathology lab the image name often holds an
accession number. To share a set outside your lab, check **Without image names** beside **Save**
in Reference Spectra (or pass `withoutNames: true` to a `referencesFrom...` script method): the
file then leaves out the image name, file locations (including the curve cache folder) and
annotation names, keeps the entry ID, pixel counts and settings, and says
`names_and_paths_left_out: true`. Component names and the set name are kept as shown. Rename any
taken from an annotation name or an image name: `grouping: 'image'` names each component after
its image, and `referencesFromCandidates` without a `name` names the set `candidates <image>`.

</details>

<a id="scripting"></a>
<details>
<summary><strong>Scripting</strong></summary>

Everything the windows do goes through one class, `qupath.ext.unmixing.scripting.UnmixingScripts`,
so a script gives the same result as the dialog. Every method needs an open project ("Open a
project first: ..."). Reference sets are named by file: an absolute path, or a name resolved in
`<project>/unmixing/references/` and then the project folder (`.json` may be left off). A set can
be read from anywhere, but builds save only inside the project.

Script it when the same reference set and settings must be applied to many projects, or when
unmixing is one step of a larger analysis script (unmix, then detect cells, then export). For one
project, the dialog's **Create script...** writes the script for you (task 7).

**Worked example:** build references from two bundled curves on the image's own channel
wavelengths, check the project, and unmix every image.

Before you run it:

1. Open the project, and open one lambda stack whose channel wavelengths QuPath can read (OME
   emission wavelengths, or channel names like `510 nm`). Without wavelengths, replace `'image'`
   with `'profile:980_32ch'` or `'centers:415,424,433,...'` (one center per channel, in nm; write
   all of them, since a literal `...` is not a number).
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
//    check() also writes the report to the log, so the Script Editor shows it twice.
println UnmixingScripts.check(getProject(), null, 'egfp_mcherry').toText()

// 3. Unmix every image that is not already an unmixed output.
def batch = UnmixingScripts.unmixProject(getProject(), null, 'egfp_mcherry', [normalization: 'L1'])
println batch
```

Run it once with **Run** in the Script Editor (not **Run for project**). The three test images
below come from `harness/make_preflight_images.py` in the source repository. It needs LUMIC 0.1.0,
so run it with the extension's environment Python (`<env python>
harness/make_preflight_images.py <output folder>`), then add the three `.ome.tif` files to a
project. On those three 32-channel test
images, one of them deliberately given 31 channels, it printed (log lines left out, path
shortened):

```
/.../project/unmixing/references/egfp_mcherry.json
[REFUSED] c_31ch.ome.tif: the image has 31 channels but the reference set has 32. References must have the same channels, in the same order, as the image. Try: build references on this image (Reference Spectra), or use a set made with the same detector setup.
[OK] 2 images pass every check.
Unmixed 2 of 3 images (0 failed, 1 skipped). Run 20261202-152058-c8126b
[OK]   a_32ch_ome.ome.tif -> a_32ch_ome.ome.tif [unmixed: egfp_mcherry]: 1 tiles, relative residual 9.365e-05
[OK]   b_32ch_names.ome.tif -> b_32ch_names.ome.tif [unmixed: egfp_mcherry]: 1 tiles, relative residual 9.365e-05
[SKIP] c_31ch.ome.tif: refused by the data check: the image has 31 channels but the reference set has 32. References must have the same channels, in the same order, as the image. Try: build references on this image (Reference Spectra), or use a set made with the same detector setup.
```

The new images appear in the project, and the run folder is `unmixing/runs/<run ID>/`. Scripts do
not warn when part of a curve falls outside the detector (the window does); the share inside is
saved as `detector_coverage` in the reference file.

#### Methods

| Method | What it does |
|---|---|
| `check(project, imageNames, references)` | The data check, no unmixing. `imageNames` null = every image that is not an unmixed output. Returns a report; `.toText()` gives the readable form. Add a fourth argument `'rl'` to check for the [Poisson solver](#richardson-lucy) (its W8 text and the I20 note differ). |
| `checkImage(project, entry, imageData, references, planes)` | The data check for one open image, as the dialog shows it; a sixth argument `'rl'` as for `check`. |
| `unmixImage(imageData, references, options)` | Unmixes one image of the current project into a new entry. With `region: 'annotations'`, the selected area annotations set the region. Returns the outcome; a failed run throws. |
| `unmixEntry(project, entry, imageData, references, options, regionAnnotations)` | The same for a given project entry (used by `rerun.groovy`). |
| `unmixProject(project, imageNames, references, options)` | Unmixes project images under one run. `imageNames` null = every image that is not an unmixed output. Returns every image's outcome and the run status. |
| `unmixAnnotation(imageData, annotation, references, options)` | Mean abundances of one area annotation as its measurements; returns them. |
| `preview(project, imageData, references, options, box, annotation)` | Unmixes one region of at most 1024 x 1024 pixels in memory and returns the bands; writes no image, and leaves a `preview` run record. |
| `linearChannels(imageData, references, options)` | Adds a [linear-channels entry](#common-tasks) (task 4b): linear, unconstrained, no file. Options: `normalization`, `name` (default `{image} [linear, unconstrained: {refs}]`), `z`, `t` (the plane the comparison samples), `copyAnnotations`, `referencesSha256`, `offset`, `offsetClass`, `exposures` (as for unmixing), `compare` (**`true`**; `false` skips the comparison with the default solver). Refused for more components than channels. Returns the entry, the weights and the comparison; `.summary()` gives them in words. |
| `projectScript(project, imageNames, references, options)` / `saveProjectScript(project, script)` | The Create script text, and saving it to `unmixing/scripts/`. |
| `referencesFromAnnotations(imageData, annotations, name, options)` | Reference set from annotations. Options: `grouping` (`auto`, `class`, `annotation`; default `auto` = per class when every annotation has one, else per annotation), `brighterHalf` (false), `skipSaturated` (true), `offset` (one value per channel) or `offsetClass` (background annotation class; those annotations are not measured as components), `overwrite` (false), `withoutNames` (false; see [Sharing reference sets](#sharing-references)). Each component records the image's exposures when known. |
| `referencesFromImages(project, images, name, options)` | One reference set from annotations on several images, such as single-stain control slides: `images` is a list of project image names (or entries); every area annotation on each image is measured. Give a map instead of a list to choose the annotations per image (`[(entry): annotations, 'other.czi': null]`, null = all). Options as for `referencesFromAnnotations`, plus `grouping: 'image'` (one component per image, all its annotations pooled, named after the image without its extension). |
| `imageExposures(project, imageData)` | The image's exposure per channel as a run reads it (entry metadata, then the file); `.ms()` is null when unknown and `.source()` says why. |
| `setImageExposures(project, entry, exposuresMs)` | Records an image's exposures (ms per channel) in its project entry, for files that do not record them; null removes them. |
| `measureOffset(imageData, backgroundClass)` | The per-channel median over the image's area annotations of that class, as `offsetClass` measures it. |
| `setReferenceExposures(project, references, exposuresMs, name, options)` | Saves a copy of a set with the exposures its components were measured at: one list for every component, or a map from component name to list. Options: `overwrite` (false). |
| `referencesFromLibrary(curves, detector, name, imageForDetector, options)` | Reference set from curves. `curves`: `bundled:<name>` (EBFP2, EGFP, mCherry, mNeptune), `fpbase:<id>` (already downloaded; the id is the "spectrum N" shown in the Download from FPbase list, for example `fpbase:223` for DAPI; scripts never download) or `csv:<path>`. `detector`: `profile:980_32ch`, `image` (needs `imageForDetector`) or `centers:<nm>,<nm>,...`. Options: `overwrite`, `withoutNames`. |
| `referencesFromCandidates(imageData, regions, components, options)` | Candidates + MCR-ALS. `regions` empty or null = whole image. Options: `name` (default `candidates <image name without extension>`), `names` (list), `samplePixels` (50000, at most 200000), `npc` (4, from 2 to 8), `noisePercent` (1.0), `maxIterations` (50), `tolPercent` (0.1), `mcrNorm` (L1), `seed` (0), `refine` (true), `z`, `t` (0), `overwrite` (false), `withoutNames` (false). |

The `referencesFrom...` methods return the path of the file written. A `name` is saved as
`<project>/unmixing/references/<name>.json`.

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
| `existing` | **`update`** (refresh the earlier unmixed image only when its fingerprint is the same, otherwise add a new one; see [Running again](#running-again)), `add` |
| `workers` | Python processes; **`0`** = the preference (a number you give is used as given, without the free-memory check) |
| `failOnWarnings` | **`false`**, `true` (skip the images that have data-check warnings; the rest run) |
| `referencesSha256` | the SHA-256 the reference file must have; **empty** = not checked. Generated scripts set it |
| `exposures` | **`file`** (the project entry's metadata, else the file's records), `ignore` (unknown: never rescale), or a list of milliseconds per channel for every image of the run. See [Exposures and offset](#exposures-offset) |
| `offset` | a list of values per channel, in the image's own pixel values, subtracted from the image before the fit; **empty** = none |
| `offsetClass` | a class name: the offset is the median of each channel over that image's area annotations of the class; **empty** = none. Not together with `offset` |
| `solver` | **`nnls`** (nonnegative least squares by LUMIC), `rl` (the [Poisson solver](#richardson-lucy), Richardson-Lucy) |
| `rlIterations` | with `solver: 'rl'`: most iterations per pixel, from 1 to 100000; **`1000`** |
| `rlTolerance` | with `solver: 'rl'`: a pixel stops after the first iteration that changes its abundances by at most this fraction of their sum, from 0 to below 1; **`0.0001`**; 0 = always run `rlIterations` |
| `trigger`, `rerunOf`, `regionIds` | set by the extension in generated scripts, replays and workflow steps: what started the run, the run being replayed, and the annotation IDs of the region |

Note the one difference from the dialog: scripts default to every plane, the dialog to the
current plane.

</details>

<a id="settings"></a>
<details>
<summary><strong>Settings and preferences</strong></summary>

Under **Edit > Preferences > Spectral Unmixing**:

| Preference | Default | Meaning |
|---|---|---|
| Python environment location | blank (`~/.local/share/appose`) | Folder the Python environment is built under. Also offered before the first download. Set it when your home folder has a quota or the computer is shared; with a chosen folder the package downloader's cache goes in `pixi-cache` beside the environment. Takes effect after restarting QuPath, or at once with **Set up Python environment... > Rebuild environment**. The old environment is left alone; you are asked about removing it only after the new one works. |
| Python processes | 0 | How many Python processes unmix at once. 0 = automatic (half the CPU cores, at most 4, fewer when free memory is short). Details below the table. |
| Use the GPU solver (NVIDIA) | off | Solve the abundances on an NVIDIA graphics card; needs the optional GPU environment. See [Faster on an NVIDIA graphics card](#gpu-solver). Takes effect at the next run. |
| GPU device (all Appose extensions) | auto | Which NVIDIA card the GPU solver uses. One setting shared with the other extensions that use Appose (the library several QuPath extensions use to run Python); auto picks the card with the most free memory. |

**Python processes.** With 0 (automatic), each process is allowed 0.22 GB plus 12.5 MB per image
channel and 4 MB per component (measured on Linux: about 0.3 GB for 5 channels and 4 components,
0.65 GB for 32 channels and 8 components), and fewer processes start when free memory is short. A
number you set here is capped at the number of CPU cores and lowered when free memory is short. A
number you set under **Advanced** in Unmix Images is also saved as this preference; set the
preference back to 0 for automatic. A number given as `workers` in a script, or set under
**Advanced**, is used as given, without the free-memory check. A run never starts more processes
than its images have 512-pixel tiles, and measurements use one. The first process stays running;
extra ones stop after a job.

The dialogs also remember your last choices (reference set, normalization, solver and its stop, scope, region, planes,
output, name, residual, copying annotations, existing-image policy, unfit pixels, and the
Reference Spectra tab settings). The acknowledgment of warnings is never remembered.

</details>

<a id="gpu-solver"></a>
<details>
<summary><strong>Faster on an NVIDIA graphics card (optional)</strong></summary>

Unmixing has two parts per tile: reading and writing pixels, and *solving*, finding for each pixel
the nonnegative amount of each reference that best reproduces its channel values. With an NVIDIA
graphics card, the solving can run on the card instead of on the processor.

**It is this extension's own solver, not LUMIC's code.** It does what LUMIC does for up to six
components: try every set of components that could be present in a pixel, solve each set exactly,
discard sets that need a negative amount, and keep the set that leaves the smallest remainder
(LUMIC's `solver auto`, in its file `lumic/_nnls.py`). The GPU version runs that method for every
pixel at once, in double precision, with LUMIC's own scaling, order of trying the sets and rule for
ties. The idea and the method are LUMIC's; cite LUMIC as usual (see [Citing](#citing)) and say in
your methods that the GPU solver was used, which the run record states for you.

**LUMIC checks every tile.** While the card solves a tile, LUMIC solves 256 of its pixels on the
processor. If the two answers differ by more than 1e-8 (0.000001 %) of the largest amount among
those pixels, the card's answer for that tile is thrown away and LUMIC solves the whole tile; the
run log and the run record say how many tiles that happened to and why. On our test images the
largest difference was 4.6e-16 (a whole-slide scan, 681,984 pixels checked) and 2.7e-15 (a
32-channel image, 25,344 pixels checked), the size of rounding error in double precision. The
written image is not bit-for-bit the image a processor-only run writes: on the 32-channel image, 34
of 212 million values differed, each in its last digit (at most 0.0005 on values up to 47,849).
Because of that, the output's fingerprint records the GPU solver (for example `solver=auto+gpu`), so an image
made with it is not treated as the same result as one made without it.

**What you need.** An NVIDIA graphics card with a driver for CUDA 12 or later, on Windows or Linux
(macOS has no NVIDIA cards). Up to 10 components: the work doubles with every extra component, and
above 10 the card is no faster than the processor, so LUMIC solves those runs and the log says so.
Preview uses the card too; the **Measurements** output and reference building always use LUMIC on
the processor. The [Poisson solver](#richardson-lucy) also runs on the card when this is on, for
any number of components, and for the Measurements output too.

#### Turning it on

1. **Extensions > Spectral Unmixing > Set up Python environment...**, then **Install GPU solver**
   under "Optional GPU solver (NVIDIA only)". This downloads a second environment, beside the first:
   about 210 MB (300 MB on Windows), 1.1 GB on disk, at `qupath-unmixing-gpu` in the same folder as
   the main environment. It contains the same Python and LUMIC as the main one, plus CuPy, which
   runs the solver on the card. When it finishes, the window names the card it checked, for example
   "Installed and checked: NVIDIA GeForce RTX 5060 Ti (compute 12.0), ...".
2. Check **Use the GPU solver** (the same setting as **Edit > Preferences > Spectral Unmixing > Use
   the GPU solver (NVIDIA)**). It is off until you check it. The next run restarts the Python
   processes on the GPU environment.

With several cards, **GPU device (all Appose extensions)** in the same preferences chooses one.
**Remove GPU solver** deletes the GPU environment and turns the setting off.

**When it helps.** Measured on one shared Linux computer (Intel i9-11900KF, 8 cores; NVIDIA RTX
5060 Ti; 4 Python processes; other work running at the same time, so treat the times as rough),
whole runs including the pyramid, each pair run one after the other:

| Image | Components | Processor only | With the GPU solver |
|---|---|---|---|
| 32-channel image, 5604 x 4200 pixels | 8 | 103 s | 54 s |
| Whole-slide scan, 24,960 x 34,560 pixels, 5 channels | 4 | 549 s | 391 s |

Solving alone, per Python process, took 1.0-1.2 µs per pixel with LUMIC and 0.13-0.25 µs on the
card at 4 components and 5 channels, and 10.4 µs and 0.8 µs at 8 components and 32 channels. The
rest of a run (reading the image, preparing tiles, writing the pyramid) does not change, so a whole
run gains far less. The
gain is largest with 7 to 10 components and many channels; with a few components and few channels
the solving is already a small part of the run.

**What the records say.** `run.txt` shows the line "GPU solver: on: " and the card,
CuPy and CUDA versions, and for each image "solver: own GPU solver (exact NNLS by active-set
enumeration, after LUMIC's solver auto), validated against LUMIC on N pixels, max relative
difference X". `run.json` has the same in `settings.gpu_solver` and in each image's `gpu` entry
(tiles solved on the card, tiles LUMIC solved instead, pixels checked, the largest difference, the
limit, and the reasons). The new image's "Unmixed with" metadata ends "abundances by the
extension's own GPU solver, checked against LUMIC".

</details>

<a id="richardson-lucy"></a>
<details>
<summary><strong>Poisson solver (Richardson-Lucy, optional)</strong></summary>

By default LUMIC fits each pixel by nonnegative least squares, which gives the best answer when
the noise is the same size in every pixel and channel. Light detectors count photons, and photon
noise grows with the signal. The **Poisson solver** finds the abundances that make the counted
pixel most likely under photon (Poisson) noise instead.

**To use it:** in **Unmix Images**, set **Solver:** to **Poisson, Richardson-Lucy**; in a script,
add `solver: 'rl'`.

**It is this extension's own code, not LUMIC's.** It applies the Richardson-Lucy update that Kumar
et al. (2025) published for spectral unmixing, written from their paper (their code was not used):
start every abundance at 1, then repeat, for each pixel on its own,

> a_k <- a_k · (Σ_c s_k,c · x_c / m_c) / (Σ_c s_k,c), with m_c = Σ_j a_j · s_j,c

where x is the pixel, s the references (normalized as you chose) and m the pixel the current
abundances predict. Abundances never go below zero, because each step multiplies. LUMIC still
reads and normalizes the references. Cite Kumar et al. when you use it (see [Citing](#citing)).

**Where it departs from the paper.** Kumar et al. run a fixed number of iterations (1000 by
default) from all-ones. The extension starts the same way but stops each pixel early when a step
changes its abundances by at most `rlTolerance` of their sum (below). Set `rlTolerance: 0` to run
exactly `rlIterations` steps, as in the paper. Setting negative pixel and reference values to 0
before the fit is also the extension's choice. With the default stop, the answer is close to, not
exactly, the most likely one (see *When it stops*).

#### When to choose it

- **More components than channels** (a scan with a few filter channels, W8): it was clearly better
  on our one such test, and it hardly depends on the normalization (table below). Compare the
  re-mix scores of both solvers in Preview.
- **Few photons per pixel** (photon-counting detectors, dim samples): in a simulation with real
  reference sets in 32 channels (3 and 8 components) and photon noise, its error (RMSE against the
  known abundances) was 3-9 % smaller than that of least squares at 5 to 50 photons per pixel, and
  the same at 5000 (not tested on real low-light data).
- **Lambda stacks with bright signal** (more channels than components, many counts): keep the
  default. Both solvers give nearly the same answer there, and least squares is much faster on the
  processor.

**What it needs.** Pixel values that count light from zero: subtract any camera offset or
background first. A value below zero cannot be a photon count, so it is set to 0 before the fit and
the run record counts how many were (and how many reference values below zero were set to 0).
With an offset left in, the solver treats the offset as light and spreads it over the components.

**When it stops.** Each pixel stops on its own, after the first step that changes its abundances
by at most 0.0001 of their sum (**Advanced > Richardson-Lucy tolerance**, `rlTolerance`), or after 1000
steps (**Richardson-Lucy iterations (most)**, `rlIterations`). A pixel's result therefore does not depend on the other pixels in its tile.
The run record gives, per image, the mean and largest number of steps and how many pixels reached
the limit. Measured against 5000 steps without a stop, with the defaults:

| Image | Components, channels | Mean steps | 99th percentile | Pixels at the limit | Largest difference (99th percentile), share of each component's largest value | Correlation with 5000 steps |
|---|---|---|---|---|---|---|
| Filter scan, 5604 x 4200 pixels | 8, 5 | 70 | 875 | 0 | 9.5 % (0.34 %) | 0.99996 or more |
| Whole-slide scan, central block | 4, 5 | 80 | 170 | 0 | 0.9 % (0.16 %) | 0.99999 or more |
| 32-channel image | 8, 32 | 610 | 911 | 0 | 4.5 % (1.6 %) | 0.9989 or more |

The stop tests how much a step changes, not how far the answer is from the best one, so the
defaults stop short where the solver moves slowly. Abundances whose exact answer is 0 are
approached slowly and stay small but positive, unlike with least squares. On noise-free test data
with fewer components than channels the defaults came within 0.3 % of the least-squares answer
for two well-separated dyes, and within 5-22 % (of the largest abundance, in a few pixels) for
four to six strongly overlapping synthetic spectra; 50,000 steps closed the gap to 0.001-0.5 %. If
you need the converged answer, raise `rlIterations` and lower `rlTolerance`, and check that the
record shows few pixels at the limit.

**How it did on real data.** A 5-channel slide-scanner field (5604 x 4200 pixels) unmixed into 8
stains, scored against the scanner maker's own unmixing of a 35-channel scan of the same tissue
(Pearson r on every second full-resolution pixel of the held-out half of the field, with the
offset left in; that unmixing is a reference, not the truth). Full-resolution pixels are noisier,
so the least-squares numbers here are lower than the ones on 4 x 4 averaged pixels under
[Can the stains be told apart?](#concepts-identifiability).

| Solver, normalization | PD-L1 | CD8 | FoxP3 | CD68 | PD-1 | CK | DAPI | Autofluorescence | Mean |
|---|---|---|---|---|---|---|---|---|---|
| Least squares, L1 | 0.957 | 0.597 | 0.343 | 0.858 | 0.713 | 0.863 | 0.959 | 0 everywhere | 0.661 |
| Least squares, L2 | 0.955 | 0.687 | 0.712 | 0.910 | 0.841 | 0.870 | 0.961 | 0.748 | 0.836 |
| Poisson, L1 | 0.959 | 0.778 | 0.800 | 0.919 | 0.906 | 0.893 | 0.964 | 0.597 | 0.852 |
| Poisson, L2 | 0.959 | 0.793 | 0.810 | 0.925 | 0.914 | 0.901 | 0.966 | 0.630 | 0.862 |

The Poisson solver was better on 7 of 8 stains than the better least-squares run, and worse on
autofluorescence; between L1 and L2 its correlations moved by at most 0.03, those of least squares
by up to 0.37. One field of one slide, 8-bit, with an unknown offset: treat it as one example.
Its residual is larger than the least-squares residual (0.0019 against 0.0014 here), because least
squares is the fit with the smallest residual by definition; do not compare residuals between the
two solvers.

**Speed.** Each pixel needs tens to hundreds of steps, so on the processor the Poisson solver is
as fast as least squares with few channels and much slower with many; on an NVIDIA card (the
[GPU solver](#gpu-solver) setting, which runs it too) it is fast in every case. Solving one
512 x 512 tile in one Python process (one processor core):

| Image | Components, channels | Least squares | Poisson, processor | Poisson, card |
|---|---|---|---|---|
| 5-channel scan field | 8, 5 | 2.5 s | 1.5 s | 0.19 s |
| Whole-slide scan | 4, 5 | 0.25 s | 1.9 s | 0.08 s |
| 32-channel image | 8, 32 | 2.3 s | 23 s | 1.6 s |

Whole runs, 4 Python processes, including reading and writing, measured on one Linux computer
(Intel i9-11900KF, 8 cores; NVIDIA RTX 5060 Ti) that other work was using at the same time, so
treat them as rough (the whole-slide pair ran while the computer was busier):

| Image | Components, channels | Least squares, processor | Poisson, processor | Least squares, card | Poisson, card |
|---|---|---|---|---|---|
| 5-channel scan field, 5604 x 4200 pixels | 8, 5 | 73 s | 89 s | not measured | 113 s (computer busier) |
| 32-channel image, 5604 x 4200 pixels | 8, 32 | 119 s | 826 s | 99 s | 161 s |
| Whole-slide scan, 24,960 x 34,560 pixels | 4, 5 | 841 s | 2242 s | 522 s | 484 s |

On the card the Poisson solver gave the same image as the processor (32-channel image: all 212
million values identical) and checked 4e-16 or closer on every tile. With a lambda stack and
bright signal it brings no gain: on the 32-channel image (8 components, simulated photon noise up
to about 2000 counts per channel) both solvers recovered the known abundances equally well (mean
Pearson r 0.9946 Poisson, 0.9948 least squares).

**Records.** `run.txt` has the line "Richardson-Lucy: ..." with the method, citation and stopping
rule, the solver line names "Richardson-Lucy (Poisson maximum likelihood, the extension's own
implementation of Kumar et al. 2025, numpy float64)" (or "CuPy float64 on the GPU"), and each image
has a line "Richardson-Lucy on N pixels: ..." with the step counts and the values set to 0.
`run.json` holds the same under `settings.richardson_lucy` and each image's `richardson_lucy`. The
fingerprint records `solver=rl(iterations=1000,tolerance=0.0001)`, so a Poisson output never
updates a least-squares one, and a change of the stopping rule gives a new image. The new image's
"Unmixed with" metadata starts with "Richardson-Lucy". On the graphics card, the processor solves
256 pixels of every tile too, and the card's tile is replaced when the two differ by more than the
tolerance (at least 1e-8); the largest difference on our test images was 4e-16.

</details>

<a id="other-ways"></a>
<details>
<summary><strong>Other ways to unmix in QuPath</strong></summary>

**Mosaic-PICASSO workflow (Egor Zindy).** In the image.sc thread "Using QuPath for spectral
unmixing" (https://forum.image.sc/t/using-qupath-for-spectral-unmixing/55376/21), Egor Zindy
describes a QuPath workflow around Mosaic-PICASSO, with QuPath scripts (`qupath/run_mosaic.groovy`
and `run_mosaic.py`) in his fork https://github.com/diapath/mosaic-picasso of the
`xing-lab-pitt/mosaic-picasso` repository. It is a separate workflow; this extension does not
include or adapt its code. In outline:

1. The image, or a crop of it, is exported as OME-TIFF, with a JSON file naming the channels and
   the crop (kept next to the source image and rewritten on each run).
2. Python, in a conda environment you create yourself (its path and the script's path are set in
   the Groovy script), corrects drift, subtracts a per-channel background (the 25th percentile),
   and estimates a square channel-to-channel matrix *blind*, without reference spectra: it
   removes crosstalk between pairs of channels step by step, choosing the amounts that minimize
   the channels' mutual information or structural similarity, with the coefficients bounded in
   each cycle.
3. Back in QuPath, a new project entry applies that matrix to the original image as linear
   combinations of its channels, computed whenever the image is viewed (QuPath's
   `ColorTransforms` and `TransformedServerBuilder`); no unmixed pixels are written. Annotations
   are copied, and display ranges are set from the 2nd and 98th percentiles. The matrix is
   estimated on the preprocessed crop and applied to the raw image.

The method: Mosaic-PICASSO (Cang H, Liu Y, Xing J. *Bioinformatics* 40(1):btad784, 2024,
https://doi.org/10.1093/bioinformatics/btad784), built on PICASSO (Seo J et al. *Nature
Communications* 13:2475, 2022, https://doi.org/10.1038/s41467-022-30168-z).

| | This extension (LUMIC) | Mosaic-PICASSO workflow |
|---|---|---|
| Reference spectra | Needed: from annotations, curves, or found in the image (candidates + MCR-ALS) | Not needed: the matrix is estimated blind from the image |
| Data it suits | Spectral (lambda) stacks with more channels than components | One target per channel with bleed-through between channels, such as filter-based multiplex images (for example a 5-filter scan); as many outputs as channels |
| Constraints | Nonnegative abundances, plus a residual channel showing the misfit | Linear combination of channels; values can go below zero; no residual |
| Output | A written pyramidal OME-TIFF per image: costs disk, does not change if the source changes later | Computed on view: no disk, recomputed every time the image is shown |
| Python environment | Managed and locked, installed from QuPath | A conda environment and paths you set up by hand |
| Records | Run folder with the settings, SHA-256 fingerprints, data check and a rerun script | The JSON file |

**When to use which.** If you have no reference spectra and each filter channel holds one marker
with some bleed-through from its neighbors, Mosaic-PICASSO is a reasonable choice. If you have a
lambda stack, or references you trust (single-stain controls, known dyes), and want abundances
that cannot go negative, a residual to judge the fit, and a record of each run, use this
extension.

**A matrix you already have.** If vendor software or a calibration gave you an unmixing matrix,
QuPath can apply it without either tool: `ColorTransforms.createLinearCombinationChannelTransform`
makes each output channel a weighted sum of the input channels, which is what the last step of
the Mosaic-PICASSO workflow uses. This extension's **Linear channels...** (task 4b) does the same
with the pseudo-inverse of your references as the matrix.

</details>

<a id="limitations"></a>
<details>
<summary><strong>Limitations</strong></summary>

- **Only the components you supply.** Light from a dye without a reference goes into the modeled
  components, and the residual catches only part of it. See Concepts, *Every component must be in
  the reference set*.
- **More components than channels have no unique answer.** The extension runs such a set with
  warnings (W8, and W9 for each component close to a mix of the others) and a re-mix score per
  component, but the abundances depend on the normalization, and a component that matches a mix
  of the others is flagged in the run record. See
  [Can the stains be told apart?](#concepts-identifiability).
- **Filter-channel images get crosstalk correction, not spectral unmixing.** A slide scan with a
  few broad filter channels gives one equation per filter, and dyes read through the same filter
  have nearly the same signature: on PerkinElmer's 5-filter LuCa scan, CD8 (Opal 540) and FoxP3
  (Opal 570) had a cosine similarity of 0.82 across the five channels, and PD-1 (Opal 650) and CK
  (Opal 690) 0.91 (1 = identical shape). For per-stain results from such panels, acquire a lambda
  (multispectral) image with more bands than the panel has components.
- **Exposures are rescaled only when both sides record them.** Control slides scanned at other
  exposures than the sample give wrong components when neither side's exposures are known (the
  data check cannot see it; only a higher residual shows it) or when you turn rescaling off. Files
  other than Vectra/Nuance `.im3` and OME files with exposure times need the exposures entered; see
  [Exposures and offset](#exposures-offset).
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
- **Speed.** Measured on Linux (16 threads, 4 Python processes, L1), whole run including starting
  Python, the data check and writing the pyramid, which is written while the tiles are unmixed:

  | Image | Components | Whole run |
  |---|---|---|
  | 5,604 x 4,200 pixels, 32 channels (real spectra mixed into a synthetic field) | 8 | 116 s |
  | Whole-slide scan, 24,960 x 34,560 pixels, 5 channels | 4 | 14 min, with the computer busy with other heavy work; about 9 min on a quieter run of the same steps |

  Above six components each pixel is fit on its own: about 10 µs per pixel per process at 8
  components and 32 channels, against about 1 µs at 4 components and 5 channels. Scaled to a
  10,000 x 10,000 plane with one process, the fitting alone is about 17 minutes at 8 components
  and 2 minutes at 4; estimates, not measurements. Real images and other computers differ.
- **Candidate search** is capped at 8 dimensions and 200,000 sampled pixels.
- **Mean abundances as measurements** reads each annotation in one piece (limit 1 GiB of 32-bit
  values for its bounding box x channels).
- **Saturation** is checked before the run on a sample of full-resolution tiles of the first
  plane, so the data check can miss a small saturated spot between the sampled tiles; the count
  at the end of the run covers every processed pixel. Both count only the pixel type's maximum (a
  12-bit detector saved as 16-bit is not checked), and neither applies to floating-point or 32-bit
  integer images.
- **Annotation references on multiplexed tissue** carry the other components under the marker;
  see task 1. **Found spectra** of strongly overlapping dyes can be merged while the residual
  stays flat; see task 3. **Some FPbase curves are cut off** inside the detector range; see task 2.
- **Offset only when given.** A detector offset you do not give biases every abundance; the
  extension does not guess one. See [Exposures and offset](#exposures-offset).
- **Disk:** outputs are 32-bit; see the README for sizes.
- **Not recorded:** detector settings QuPath cannot see.
- **Research use only.** Not validated for clinical or diagnostic use.

**Real-data checks.** Besides synthetic images, 0.1.0 was checked on four public datasets, on
Linux, in QuPath 0.7:

- **LUMIC's COS-7 example** (BioImage Archive S-BIAD4448, CC0; the [worked example](#worked-example)):
  a 32-band ZEISS LSM 880 lambda stack with three excited dyes. With LUMIC's tutorial references
  the output equals LUMIC called directly to the last bit of 32-bit floating point (0 of 6,786,048
  values differ). With references measured on the single-laser images of the same field, each
  component agreed with its dye's single-laser image at r 0.983 (DAPI), 0.901 (Oregon Green 488)
  and 0.967 (TMR). The 32 channel wavelengths reached the data check from the CZI file through
  Bio-Formats, complete and in order.
- **Guo et al. 2024 Pdot images** (Zenodo, MIT license): 8 stains in 8 emission channels, and 3
  stains under 3 lasers, against a SciPy reproduction of the authors' unmixing (the same
  nonnegative least-squares method as their MATLAB script): 0 of 33,554,432 and 0 of 12,582,912
  values differ. The authors subtract a background of 101-130 counts per channel first. Giving
  those values as the `offset` option on the raw files gives the same pixel values as unmixing
  copies with the background subtracted outside QuPath (same SHA-256 of the output values).
  Without it, dim stains came out up to 90 % too bright with the same pattern (r 0.99 or more).
- **A follicular lymphoma Vectra core** (Tsakiroglou, Mendeley Data, CC BY 4.0): 35 bands, 7
  stains plus autofluorescence, references from the single-stain library slides, against inForm's
  unmixing of the same core. The library slides were scanned at exposures up to 94 times
  different from the core's, filter cube by cube. With the exposures read from the `.im3` files
  and the references rescaled to the core's (the default), the seven stains agreed at r 0.98-1.00
  (CD8 0.983) and the relative residual was 0.081; with rescaling turned off
  (`exposures: 'ignore'`), CD8 was lost (r -0.02, 98.7 % zeros) and the residual was 0.203.
  Autofluorescence did not match inForm's with any reference tried (r 0.22).
- **PerkinElmer's 7-color lung cancer (LuCa) Vectra sample** ((c) PerkinElmer, CC-BY 4.0, from
  https://downloads.openmicroscopy.org/images/Vectra-QPTIFF/perkinelmer/):
  - *Pipeline accuracy:* a 32-band stack mixed from one field's vendor-unmixed components with
    FPbase curves, then unmixed with those same curves: abundances recovered to the noise limit
    (r 0.988-0.9996), identical to LUMIC called directly. It tests the extension itself; it says
    nothing about how good your references are.
  - *Reference routes:* annotation references and found spectra on that stack: the limits in
    tasks 1 and 3.
  - *More components than channels:* the 5-filter scan with all 8 components, as above under
    [Can the stains be told apart?](#concepts-identifiability).
  - *Scale:* the full 24,960 x 34,560, 5-filter slide scan with 4 references, in 9-14 minutes
    depending on the load of the computer, with clean cancels during the unmixing and during the
    pyramid. This was crosstalk correction with 4 of the panel's 8 components (relative residual
    0.25); per-stain accuracy was not measured on the whole slide. On one field, the four modeled
    stains agreed with the vendor's unmixing at r 0.59-0.93.

Sources: Camacho R, *Confocal spectral imaging of COS-7 cells at three signal-to-noise conditions
for fluorescence unmixing*, BioImage Archive, 2026, https://doi.org/10.6019/S-BIAD4448. Guo Z,
Poudel C, Sarfatis MC, et al., Highly multiplexed fluorescence microscopy with spectrally tunable
semiconducting polymer dots, *Science Advances* 10, eadk8829 (2024),
https://doi.org/10.1126/sciadv.adk8829; data: Poudel C, Guo Z, Vaughan J, *Linear Unmixing of
Spectral Crosstalk in Pdot-stained tissues*, Zenodo, 2024, https://doi.org/10.5281/zenodo.11100240.
Tsakiroglou AM, *Tumour Infiltrating Lymphocytes in Follicular Lymphoma*, Mendeley Data, 2020,
https://doi.org/10.17632/274xbhc5rx.2 (inForm component data); *... - additional data 4*, 2021,
https://doi.org/10.17632/p5yvtms2yx.1 (raw core); *... - Spectral library*, 2021,
https://doi.org/10.17632/2fz5gndzzf.1 (library slides).

</details>

<a id="troubleshooting"></a>
<details>
<summary><strong>Troubleshooting</strong></summary>

**"Run is off: ..."** under the buttons in Unmix Images always says why, for example "choose a
reference set.", "check the box to confirm you have read the warnings.", "the name must contain
{image}, or the new images would share one name.", "every selected image is refused by the data
check." or "a run is in progress (Extensions > Spectral Unmixing > Show run progress)." When **Preview...** or **Create
script...** is off, its tooltip gives the reason the same way.

**"the image has N channels but the reference set has M. References must have the same channels,
in the same order, as the image."** The reference set was made for another detector setup. Build
references on this image (annotations or curves with **This image's channels**).

**The environment does not build** ("Setup failed: ..."). It needs an internet connection, about
700 MB of disk at the location shown, and room in your home folder for the package downloader's
cache of downloaded packages (it stays there whatever the location preference says). Check the
disk space in both places, and proxies or firewalls on institutional networks. Use **Rebuild
environment** to start clean, or set another **Python environment location**. Send the Python
console text with a bug report. Messages you may see after "Setup failed: ":

- "pixi install failed (exit code N): ..." - a download or disk failure while the packages were
  installed. Check the connection and the disk space, then **Rebuild environment**.
- "Python could not import LUMIC: ..." - a half-built environment. Press **Rebuild environment**.
- "Cannot find the pixi binary. Try Extensions > Spectral Unmixing > Set up Python environment...
  > Rebuild environment." - the package installer was removed or its download was blocked. Press
  **Rebuild environment**; for blocked downloads, see *For IT* below.

**"GPU solver: requested but off: ..."** in the run log or run record. The GPU solver is turned on
but the run used LUMIC on the processor; the text after the colon says why. "the GPU environment is
not installed" or "was installed by another version of this extension": press **Install GPU
solver** (or **Reinstall GPU solver**) in **Set up Python environment...**; the extension never
downloads it on its own. "no NVIDIA card found": the driver's `nvidia-smi` lists no card. A CUDA or
CuPy error: update the NVIDIA driver, or pick another card in **GPU device (all Appose
extensions)**. "start-up check failed: GPU differs from LUMIC ...": the card's answer to a small
test problem did not match LUMIC's, so the card is not used; report it with the run log.

**For IT: what the environment build connects to.** Only the one-time build (and Rebuild) uses
the network: the package installer pixi is downloaded from its GitHub releases
(`github.com/prefix-dev/pixi`, which redirects to GitHub's download hosts) unless it is already
on the computer, then packages come from conda-forge (`conda.anaconda.org`) and PyPI (`pypi.org`,
`files.pythonhosted.org`), all over HTTPS. After that, unmixing runs offline; the only other
connection is **Download from FPbase...** (`www.fpbase.org`), which you start yourself. There is
no supported offline installer in 0.1.0.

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

**"One component per class needs a class on every annotation, and N of M have none."** Choose
**Automatic** (one component per annotation, named after it), or classify the annotations
(right-click an annotation > **Set classification**).

**"No reference set named ... here."** in Unmix Images: the name is misspelled or the set is in
another project. Choose one from the list, or build one with **Edit...**.

**"Open a project first: ..."** Unmixing and reference builds need an open project; create or open
one and add the image to it.

**"the output file path would be N characters long (limit 240)."** Windows limits path lengths.
Move the project to a shorter folder. Shortening the image name helps only while it is under 60
characters: the image and set names in the file name are cut to 60 and 30 characters.

**"...: already unmixed: PerkinElmer inForm component data (IsUnmixedComponent=True in the TIFF
description). Its channels are abundances, not detector bands; unmix the original acquisition
instead."** The file is an inForm export whose channels are already the stains, as 32-bit values.
Unmixing it again would treat abundances as light. Use the component file as it is, or unmix the
original acquisition. The same refusal names "an unmixed image made by this extension in run <run
ID>" when you select one of this extension's outputs.

**The unmixed image looks like the original.**
- Check its channel names (see *How to tell it from the original* in task 4): an unmixed image of
  a 5-channel scan can also have five channels.
- **Show one channel at a time** in **Brightness/Contrast**; QuPath shows every channel at once.
- With filter channels where each channel already holds mostly one stain, unmixing changes little.
  On the LuCa scan, the corrected DAPI agreed with the vendor's DAPI no better than the raw DAPI
  channel (r 0.93 against 0.94); the change shows where there is crosstalk, for example CD68 (r
  0.66 for the raw channel, 0.78 unmixed).
- References measured on regions that hold the same mixture as the rest of the tissue keep that
  mixture in the result (task 1, *Multiplexed tissue*).

**A stain comes out empty, or follows another stain, with references from control slides.** Check
the data check for I10 and W11. With I10 the references were rescaled to the image's exposures;
with W11, or with neither when the slides were scanned at other exposures than the sample, they
were not, and the unmixed values are wrong: record the missing exposures
([Exposures and offset](#exposures-offset)). On a Vectra core, references used at the library
slides' exposures turned CD8 into a channel of zeros and made CD21 follow CD8; rescaled to the
core's exposures (read from the `.im3` files), both agreed with inForm (r 0.98 and 0.99). When
neither side's exposures are known, the data check cannot see the problem; a relative residual
well above that of a good set is the only sign (0.20 against 0.08 there).

**"Not enough disk space for ..."** Free space in the project folder or unmix a region. The check
asks for the new image uncompressed (every pyramid level; lossless compression usually makes the
file smaller) plus the working files written while it is made, about a third of its
full-resolution level. The message gives both.

#### Errors in scripts

| Message | Cause | Fix |
|---|---|---|
| "Unknown option(s) ..." | An option key is misspelled | The message lists the known keys |
| "Option ... must be one of ..., not ..." | An option value is misspelled | Use a value from the options table |
| "A reference set named ... already exists. Choose another name, ..." | A `referencesFrom...` call ran again with the same name | Add `overwrite: true` to its options, or choose a new name |
| "No wavelengths found in this image's metadata or channel names. Use 'centers:...' or 'profile:980_32ch'." | Detector `'image'` on an image without wavelengths | Use `centers:` with one value per channel, or the profile |
| "detector 'image' needs an image." | No image open | Open the image first |
| "A reference set needs at least two components; this call made 1. ..." | One class (or one annotation) on one image | Measure two or more classes, pass `grouping: 'annotation'`, or combine single-stain images with `referencesFromImages` |
| "Two components are named ... (from ... and ...); names must differ. ..." | Annotations on different images share a class or name | Rename them, or pass `grouping: 'image'` |
| "... has no area annotations to measure." | An image given to `referencesFromImages` has no area annotations | Draw them on that image (or give its annotations in the map form) |
| "Open a project first: ..." | No project open | Open the project first |
| "Not in the project: ..." | A name in `imageNames` is misspelled, often after editing a generated script | Copy the names from the Project tab |
| "No image named ... in the project." | The same, in `referencesFromImages` | Copy the name from the Project tab |
| "rlIterations and rlTolerance need solver 'rl'" | Stop options without the Poisson solver | Add `solver: 'rl'`, or remove them |
| "Give either offset (values) or offsetClass (background annotations), not both" | Both offset options given | Keep one |
| "... has no area annotation of class ... to measure the offset on. ..." | `offsetClass` on an image without such an annotation; that image fails and the run goes on | Draw one on background in that image, or give `offset` values |
| "The reference set ... has changed since this script was made ..." | The set was saved again with other values after the script was generated | Use the run's copy (`unmixing/runs/<run ID>/references.json`) to repeat the original result, or remove `referencesSha256` from the options to use the current values |
| `NoSuchFileException` naming `unmixing/references/...`; from `check(...)`: "Could not read the reference set ...: cannot open ... (NoSuchFileException). Is it a LUMIC reference file?" | The reference set name is misspelled, or the set is in another project | Check the name in `<project>/unmixing/references/`; `check(...)` reports the path it tried |
| "Select at least one area annotation, or choose Whole image." | `region: 'annotations'` with nothing selected | Select area annotations, or add `regionClass` |
| "For several images, the region must be the annotations of a class (regionClass)." | `region: 'annotations'` in `unmixProject` without a class | Add `regionClass: '<class>'` |
| "output 'measurements' needs region 'annotations': ..." | `output: 'measurements'` alone | Add `region: 'annotations'` |

**A run is slow.** Unmix only the annotations you need, raise **Python processes** under Advanced
(most useful above six components), and look at the [Limitations](#limitations).

**Abundance looks wrong in bright areas.** Check the run's [saturation warning](#saturation-report)
and the data check for W6 (saturation) and the
`Residual` channel: high residual marks pixels the references cannot explain (a low residual does
not prove the references are complete; see Concepts).

**Filing a bug.** Issues: https://github.com/uw-loci/qupath-extension-unmixing/issues (questions
about the method itself: https://github.com/CCI-GU-Sweden/lumic/issues). **Issues are public.** In
**Run history...**, select the run and press **Copy without image names**, read the text, and
paste it into the issue. (**Copy details** and `run.txt` name every image, which in a clinical
setting can be an accession number, and the folders, which include your user name.) Attach the
saved Python console text after reading it too: it contains folder paths.

</details>

<a id="citing"></a>
<details>
<summary><strong>Citing</strong></summary>

- **LUMIC** (always): the Zenodo record of the version in your run record. For LUMIC 0.1.0: Gupta K, Vitale R, Camacho R. *Lumic: Linear Unmixing for Microscopy*, version 0.1.0. Zenodo, 2026. https://doi.org/10.5281/zenodo.24505172
- **FPbase**, when references came from fluorophore curves: Lambert TJ. FPbase: a community-editable fluorescent protein database. *Nature Methods* 16, 277-278 (2019). https://doi.org/10.1038/s41592-019-0352-8. FPbase also asks you to attribute the original authors of each spectrum you used; each protein's FPbase page names its primary reference.
- **QuPath**: Bankhead P, Loughrey MB, Fernández JA, et al. QuPath: Open source software for digital pathology image analysis. *Scientific Reports* 7, 16878 (2017). https://doi.org/10.1038/s41598-017-17204-5

- **Kumar et al.**, when you used the Poisson solver (Richardson-Lucy): Kumar A, et al. (13 authors, last author Manton JD). Multispectral live-cell imaging with uncompromised spatiotemporal resolution. *Nature Photonics* 19, 1146-1156 (2025). https://doi.org/10.1038/s41566-025-01745-7
- **This extension** (optional, for the workflow): Spectral Unmixing (LUMIC) for QuPath, version [x], LOCI, University of Wisconsin-Madison. https://github.com/uw-loci/qupath-extension-unmixing
- **Methods used for found spectra**, when you used Find in image: Ghaffari et al. 2019, Windig and Guilment 1991, Tauler 1995 (full references under [Concepts](#concepts)).

A methods paragraph to adapt (fill in the bracketed parts from `run.txt` and the reference set):

> Lambda stacks ([detector, number of channels, wavelength range]) were unmixed in QuPath
> [version] (Bankhead et al. 2017) with the Spectral Unmixing extension [version], which runs
> LUMIC [version] (Gupta, Vitale and Camacho 2026). Abundances were fit per pixel by nonnegative
> least squares against [number] reference spectra ([names]), [measured as the mean spectrum of
> single-dye regions on single-stain control slides / on the sample / integrated from FPbase emission curves (Lambert 2019; spectrum IDs [..],
> retrieved [date]) / found in the image with essential spectral pixels and SIMPLISMA (Ghaffari
> et al. 2019; Windig and Guilment 1991) and refined by MCR-ALS (Tauler 1995)] [or, with the Poisson
> solver: abundances were estimated per pixel as the Poisson maximum-likelihood solution by
> Richardson-Lucy iteration (Kumar et al. 2025), at most [1000] iterations, with this extension's
> per-pixel stop when a step changed a pixel's abundances by at most [0.0001] of their sum (or: a
> fixed [1000] iterations, rlTolerance 0)], with [L1]
> normalization, over [the whole image / annotations of class X]; [no offset was subtracted / an
> offset of N was subtracted / the median of background annotations was subtracted per channel];
> [the references were used as measured / the references were rescaled channel by channel to each
> image's exposure times (read from the image files)]. The run record ([run ID]) reports a
> relative residual of [value].

</details>

<a id="glossary"></a>
<details>
<summary><strong>Glossary</strong></summary>

| Term | Meaning |
|---|---|
| **Abundance** | How much of a component's signal the unmixing assigns to a pixel, on the scale set by the normalization (with L1: detected signal summed over channels). Not a dye concentration. Never negative. |
| **Abundance map** | An image channel holding one component's abundance at every pixel. |
| **Blind** | Unmixing without reference spectra: the mixing is estimated from the image alone. This extension does not do it; see [Other ways to unmix in QuPath](#other-ways). |
| **Candidate spectrum** | A spectrum found in the image itself as a possible component, before you accept it. |
| **Component** | One thing whose light you want to separate: a dye, a fluorescent protein, or autofluorescence. Each gets its own channel in the result. |
| **Data check** | The comparison of each image with the reference set and with the other images before a run. Lines are Refused, Warning or Note. |
| **Detector channel** | One narrow wavelength band recorded as one image channel. Also called a band. |
| **Detector offset** | The value a channel reads with no light (camera dark level, glow from the glass). Subtracted only when you give it. |
| **Distance from the nearest mix** | How far a reference is from the closest nonnegative mix of the other references, each scaled to length 1: 0 = some mix reproduces it exactly, 1 = nothing in common. |
| **Exposure-free** | A fluorophore curve, which has no exposure of its own; rescaled to the ratios between the image's channel exposures. |
| **Fingerprint** | A summary of everything that decides an unmixed image's pixels (source pixels, region, reference values, result-changing settings including the offset and exposure rescaling, versions). Equal fingerprints mean a rerun would give the same pixels. |
| **Lambda stack** | An image with one channel per detector band, covering the emission range. |
| **Linear channels** | Channels that are fixed weighted sums of the image's channels, computed by QuPath when shown (task 4b). Unconstrained, so unlike abundances they can be negative. |
| **Marker, stain** | In multiplexed tissue work, a dye attached to an antibody; one component each. |
| **MCR-ALS** | A method that improves rough spectra by fitting them to the image's own pixels. |
| **NaN** | "Not a number": an empty value, used for unresolved pixels when you choose **Leave them empty (NaN)**. |
| **Normalization** | How reference spectra are scaled before unmixing (None, L1, L2). Changes the scale of abundances; with more components than channels it can also change which component gets the light. |
| **Poisson solver** | The optional Richardson-Lucy fit that treats noise as photon counting (Kumar et al. 2025). |
| **Pseudo-inverse** | The matrix that turns a pixel's channel values into the least-squares amounts of each reference, with no limit on sign. Used as the weights of linear channels. |
| **Re-mix score** | Per component, how well its abundances come back when the run's own result is shuffled, mixed through the references and unmixed again. A ranking of the components, not an accuracy. |
| **Reference spectrum** | How bright one component is in each detector channel. A **reference set** (one file) holds one reference spectrum per component. |
| **Relative residual** | Over a region: the size of what the references leave unexplained divided by the size of the signal. |
| **Residual** | The part of a pixel's measured signal the reference spectra cannot explain. Near zero means a good fit. |
| **Run record** | The folder a run leaves in the project: settings, versions, a copy of the references, the data check, outcomes and a replay script. |
| **Solving** | Finding, for each pixel, the amount of each reference that best reproduces its channel values. |
| **Unresolved pixel** | A pixel the solver could not fit, or one with a non-finite value (such as NaN); written as 0 (default) or NaN and counted in the run record. |

</details>
