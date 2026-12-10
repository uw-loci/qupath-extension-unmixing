/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing;

/** Attribution for LUMIC, the library that does the unmixing. Shown in the UI and the docs. */
public final class LumicCredits {

    /** The LUMIC release the bundled environment installs. */
    public static final String LUMIC_VERSION = "0.1.0";

    public static final String CITATION = "Gupta K, Vitale R, Camacho R. Lumic: Linear Unmixing for Microscopy, "
            + "version 0.1.0. Zenodo, 2026. https://doi.org/10.5281/zenodo.24505172";

    public static final String REPOSITORY = "https://github.com/CCI-GU-Sweden/lumic";
    public static final String DOCUMENTATION = "https://cci-gu-sweden.github.io/lumic/";
    public static final String DOI_URL = "https://doi.org/10.5281/zenodo.24505172";
    public static final String EXTENSION_REPOSITORY = "https://github.com/uw-loci/qupath-extension-unmixing";
    public static final String USER_GUIDE = EXTENSION_REPOSITORY + "/blob/main/documentation/user-guide.md";

    /** QuPath, which hosts the extension and reads and writes every image. */
    public static final String QUPATH_CITATION = "Bankhead P, Loughrey MB, Fernandez JA, et al. QuPath: Open "
            + "source software for digital pathology image analysis. Scientific Reports 7, 16878 (2017). "
            + "doi:10.1038/s41598-017-17204-5";

    /** The research-use statement shown in the About text and the README. */
    public static final String RESEARCH_USE = "For research use only. This extension and LUMIC have not been "
            + "validated for clinical or diagnostic use; do not use their results to make decisions about "
            + "patient care.";

    /** FPbase, the source of every fluorophore curve (LUMIC's bundled ones and downloads). */
    public static final String FPBASE_CITATION = "Lambert TJ. FPbase: a community-editable fluorescent protein "
            + "database. Nature Methods 16, 277-278 (2019). doi:10.1038/s41592-019-0352-8";

    /** The Poisson solver's method (Richardson-Lucy spectral unmixing), checked at Crossref. */
    public static final String RL_CITATION = "Kumar A, et al. Multispectral live-cell imaging with uncompromised "
            + "spatiotemporal resolution. Nature Photonics 19, 1146-1156 (2025). doi:10.1038/s41566-025-01745-7";

    /** The same, short, for records and image metadata. */
    public static final String RL_SHORT_CITATION =
            "Kumar et al., Nature Photonics 19:1146-1156 (2025), doi:10.1038/s41566-025-01745-7";

    /** Plain text for the About dialog. */
    public static final String ABOUT_TEXT = "This extension runs LUMIC (Linear Unmixing for Microscopy) "
            + LUMIC_VERSION + " inside QuPath. LUMIC does all of the unmixing; this extension moves pixels "
            + "and reference spectra between QuPath and LUMIC, measures annotation spectra, checks the data "
            + "before a run, computes the residual channel, and records each run. Two optional solvers are "
            + "the exceptions, both off by default: the GPU solver, the extension's own port of LUMIC's method "
            + "to NVIDIA graphics cards, checked against LUMIC on every tile; and the Poisson solver "
            + "(Richardson-Lucy), the extension's own implementation of the method of " + RL_CITATION
            + ".\n\n"
            + "LUMIC was developed at the Centre for Cellular Imaging (CCI), University of Gothenburg, "
            + "by Rafael Camacho, Ketan Gupta, Raffaele Vitale and contributors (Noemi Bosio, "
            + "Julia Fernandez-Rodriguez, Simon Leclerc). It is released under the MIT license.\n\n"
            + "If you use it in a publication, please cite LUMIC (the CCI team asks for the Zenodo record "
            + "of the version you used):\n\n"
            + CITATION + "\n\n"
            + "Fluorophore curves come from FPbase (fpbase.org). If you use them, cite: " + FPBASE_CITATION + "\n\n"
            + "The extension runs inside QuPath; please cite it too: " + QUPATH_CITATION + "\n\n"
            + RESEARCH_USE + "\n\n"
            + "LUMIC: " + REPOSITORY + "\n"
            + "LUMIC documentation: " + DOCUMENTATION + "\n"
            + "This extension: " + EXTENSION_REPOSITORY + "\n"
            + "User guide: " + USER_GUIDE;

    private LumicCredits() {}
}
