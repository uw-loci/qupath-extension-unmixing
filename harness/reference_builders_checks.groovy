/*
 * M5 checks in a real QuPath with real LUMIC (headless): the three reference builders, each
 * through the UnmixingScripts facade, and each set then used by Unmix images end to end.
 *   tools/qp-harness/bin/qp-script harness/reference_builders_checks.groovy <mode> <projectDir> <image> <truthRefs.json>
 *
 * The shadow jar must be installed in ~/QuPath/v0.7/extensions/.
 *
 * modes (each prints <MODE>_OK or <MODE>_FAIL with the reasons)
 *   annotations  harness bands image: references from one annotation per band (classes EGFP,
 *                mCherry), cosine to the truth > 0.9999, then unmix with them (none): EGFP band
 *                1 / 0, mCherry band 0 / 1, Mix 0.6 / 0.45 within 0.1 %.
 *   library      bundled EGFP + mCherry on the 980_32ch profile: values, wavelengths and bands
 *                equal the harness references exactly; unmix with them: 1000 / 2000 / 600+900.
 *                Also downloads FPbase spectrum 223 (DAPI) into the project's cache (live fetch).
 *   offline      run under `unshare -rn` after `library` on the same project (not rebuilt):
 *                bundled + cached FPbase curves still build a set; a download fails plainly.
 *   candidates   candidates_3c_32ch image: references from the whole image (3 components),
 *                best cosine to each true spectrum > 0.99; unmix with them; npc 9 refused.
 *   cancel       a candidate search with 8 dimensions on 200000 pixels, canceled after 3 s:
 *                the search fails at once and only its process is restarted (new PID).
 */
import qupath.ext.unmixing.refs.CandidateSearch
import qupath.ext.unmixing.refs.ScriptRunner
import qupath.ext.unmixing.run.UnmixingPaths
import qupath.ext.unmixing.scripting.UnmixingScripts
import qupath.ext.unmixing.service.ApposeUnmixingService
import qupath.ext.unmixing.spectra.FpbaseClient
import qupath.ext.unmixing.spectra.ReferenceSet
import qupath.ext.unmixing.spectra.SpectrumCache
import qupath.ext.unmixing.ui.ReferenceSpectraWindow
import qupath.lib.images.ImageData
import qupath.lib.images.servers.ImageServers
import qupath.lib.objects.PathObjects
import qupath.lib.objects.classes.PathClass
import qupath.lib.projects.Projects
import qupath.lib.regions.ImagePlane
import qupath.lib.regions.RegionRequest
import qupath.lib.roi.ROIs
import qupath.lib.scripting.QP

import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path

def (mode, projArg, imageArg, truthArg) = args.toList()
def problems = []
def tag = mode.toUpperCase(Locale.ROOT)

def projDir = new File(projArg)
def project
def entry
if (mode == 'offline') {
    project = qupath.lib.projects.ProjectIO.loadProject(new File(projDir, 'project.qpproj'), BufferedImage)
    entry = project.imageList[0]
} else {
    if (projDir.exists()) projDir.deleteDir()
    projDir.mkdirs()
    project = Projects.createProject(projDir, BufferedImage)
    def server = ImageServers.buildServer(new File(imageArg).toURI())
    entry = project.addImage(server.builder)
    entry.imageName = new File(imageArg).name
    def data = new ImageData<BufferedImage>(server)
    data.imageType = ImageData.ImageType.FLUORESCENCE
    entry.saveImageData(data)
    project.syncChanges()
}
def imageData = entry.readImageData()
QP.setBatchProjectAndImage(project, imageData)
def svc = ApposeUnmixingService.instance
if (!svc.isAvailable()) svc.initialize { println "[setup] $it" }
def truth = ReferenceSet.read(Path.of(truthArg))
def paths = UnmixingPaths.forProject(project)

def cosine = { double[] a, double[] b ->
    double ab = 0, aa = 0, bb = 0
    for (int i = 0; i < a.length; i++) { ab += a[i] * b[i]; aa += a[i] * a[i]; bb += b[i] * b[i] }
    ab / Math.sqrt(aa * bb)
}
// Mean of each output channel over a 40 x 40 box in the middle of a band.
def bandMeans = { outEntry, int x0 ->
    def s = outEntry.serverBuilder.build()
    def img = s.readRegion(RegionRequest.createInstance(s.path, 1.0, x0, 40, 40, 40))
    def r = img.raster
    def means = (0..<s.nChannels()).collect { c ->
        double sum = 0
        for (y in 0..<40) for (x in 0..<40) sum += r.getSampleDouble(x, y, c)
        sum / 1600
    }
    s.close()
    means
}
def unmixAndCheck = { String refsName, List expected, double scale ->
    def outcome = UnmixingScripts.unmixEntry(project, entry, imageData, refsName, [normalization: 'none', workers: 1], [])
    println "UNMIX ${refsName}: ${outcome.status()} -> ${outcome.outputEntryName()}"
    if (!outcome.isComplete()) { problems << "unmix with $refsName: ${outcome.status()} ${outcome.message()}"; return }
    def out = project.imageList.find { it.ID == outcome.outputEntryId() }
    [[30, 0], [130, 1], [230, 2]].each { x0, band ->
        def m = bandMeans(out, x0)
        def want = expected[band]
        println String.format(Locale.ROOT, "  band %d: %s (want %s)", band, m.take(2).collect { String.format(Locale.ROOT, '%.4f', it) }, want)
        for (k in 0..1) {
            double err = Math.abs(m[k] - want[k]) / scale
            if (err > 0.001) problems << String.format(Locale.ROOT, "band %d component %d: %.5f, want %s", band, k, m[k], want[k])
        }
    }
}

try {
    if (mode == 'annotations') {
        def anns = [['EGFP', 10, 90], ['mCherry', 110, 190]].collect { cls, x0, x1 ->
            PathObjects.createAnnotationObject(ROIs.createRectangleROI(x0, 10, x1 - x0, 100, ImagePlane.defaultPlane),
                    PathClass.fromString(cls))
        }
        imageData.hierarchy.addObjects(anns)
        def file = UnmixingScripts.referencesFromAnnotations(imageData, anns, 'from_annotations', null)
        def set = ReferenceSet.read(Path.of(file))
        println "SET $file names=${set.names()} method=${set.provenance().get('method')} sha=${set.sha256().take(12)}"
        println "ROW0 provenance: ${set.rowProvenance(0)}"
        set.names().eachWithIndex { n, i ->
            int j = truth.names().indexOf(n)
            double c = cosine(set.values()[i], truth.values()[j])
            println String.format(Locale.ROOT, "COSINE %s %.8f", n, c)
            if (!(c > 0.9999)) problems << "cosine $n = $c"
        }
        // References are band means: 1000 x EGFP and 2000 x mCherry, so abundances are 1 and 1.
        unmixAndCheck('from_annotations', [[1, 0], [0, 1], [0.6, 0.45]], 1.0)
    } else if (mode == 'library') {
        def file = UnmixingScripts.referencesFromLibrary(['bundled:EGFP', 'bundled:mCherry'], 'profile:980_32ch',
                'from_library', null, null)
        def set = ReferenceSet.read(Path.of(file))
        println "SET $file names=${set.names()} method=${set.provenance().get('method')} detector=${set.provenance().get('detector')}"
        int unequal = 0
        for (i in 0..1) for (c in 0..<32) if (set.values()[i][c] != truth.values()[i][c]) unequal++
        boolean wl = Arrays.equals(set.wavelengthsNm(), truth.wavelengthsNm())
        boolean bands = Arrays.deepEquals(set.detectionBandsNm(), truth.detectionBandsNm())
        println "EXACT values unequal=${unequal} of 64, wavelengths equal=${wl}, bands equal=${bands}"
        if (unequal != 0 || !wl || !bands) problems << "library set differs from the harness references"
        println "ROW1 provenance: ${set.rowProvenance(1)}"
        unmixAndCheck('from_library', [[1000, 0], [0, 2000], [600, 900]], 2000.0)
        def cache = new SpectrumCache(paths.spectraCache())
        def t0 = System.currentTimeMillis()
        def dapi = cache.storeFpbase(FpbaseClient.create().fetchEmission(223))
        println "LIVE fetch 223 in ${System.currentTimeMillis() - t0} ms -> ${dapi.key()} ${dapi.displayName()} ${dapi.provenance()}"
    } else if (mode == 'offline') {
        def ok = false
        try { new URL('https://www.fpbase.org/').openStream().close(); ok = true } catch (Exception e) { println "NETWORK down: ${e}" }
        if (ok) problems << 'the network is reachable; run this mode under unshare -rn'
        def file = UnmixingScripts.referencesFromLibrary(['bundled:EGFP', 'fpbase:223'], 'profile:980_32ch',
                'offline_set', null, [overwrite: true])
        def set = ReferenceSet.read(Path.of(file))
        println "OFFLINE SET ${set.names()} from ${file}; row 1 source=${set.rowProvenance(1).get('source')} url=${set.rowProvenance(1).get('url')}"
        try {
            FpbaseClient.create().fetchEmission(18)
            problems << 'a download succeeded offline'
        } catch (IOException e) {
            println "DOWNLOAD message: " + ReferenceSpectraWindow.downloadError('EGFP', e)
        }
    } else if (mode == 'candidates') {
        def file = UnmixingScripts.referencesFromCandidates(imageData, [], 3,
                [name: 'from_candidates', names: ['C1', 'C2', 'C3'], samplePixels: 50000])
        def set = ReferenceSet.read(Path.of(file))
        println "SET $file method=${set.provenance().get('method')} mcr=${set.rowProvenance(0).get('mcr')}"
        truth.names().eachWithIndex { n, j ->
            double best = (0..<set.nComponents()).collect { cosine(set.values()[it], truth.values()[j]) }.max()
            println String.format(Locale.ROOT, "BEST COSINE %s %.6f", n, best)
            if (!(best > 0.99)) problems << "best cosine for $n = $best"
        }
        def outcome = UnmixingScripts.unmixEntry(project, entry, imageData, 'from_candidates', [workers: 1], [])
        println "UNMIX from_candidates: ${outcome.status()} -> ${outcome.outputEntryName()}"
        if (!outcome.isComplete()) problems << "unmix with candidates: ${outcome.message()}"
        try {
            UnmixingScripts.referencesFromCandidates(imageData, [], 3, [name: 'npc9', npc: 9])
            problems << 'npc 9 was accepted'
        } catch (IllegalArgumentException e) {
            println "NPC9 refused: ${e.message}"
        }
    } else if (mode == 'cancel') {
        def runner = ScriptRunner.python(svc)
        def s = new CandidateSearch.Settings(200000, 8, 1.0, 50, 0.1, 'L1', 0)
        def sample = CandidateSearch.samplePixels(imageData.server, [], 0, 0, 200000, 0)
        def pidBefore = svc.workers()[0].pid()
        def error = null
        def t0 = 0L
        def t = Thread.start('cancel-candidates') {
            try { CandidateSearch.findCandidates(runner, sample, 3, s) } catch (Throwable e) { error = e }
        }
        Thread.sleep(3000)
        if (!t.alive) problems << "the search finished in under 3 s (${error}); nothing to cancel"
        t0 = System.currentTimeMillis()
        int restarted = svc.restartBusyFor(t)
        t.join(30000)
        def returned = System.currentTimeMillis() - t0
        def pidAfter = pidBefore
        for (int i = 0; i < 100 && pidAfter == pidBefore; i++) { Thread.sleep(200); pidAfter = svc.workers()[0].pid() }
        println "CANCEL restarted=${restarted} returned in ${returned} ms error=${error?.class?.simpleName}: ${error?.message} PID ${pidBefore} -> ${pidAfter}"
        if (restarted != 1) problems << "restarted $restarted"
        if (t.alive) problems << 'the search did not return'
        if (error == null) problems << 'the search did not fail'
        if (pidAfter == pidBefore) problems << 'PID unchanged'
        def after
        try {
            after = runner.run('region_spectrum', [image: qupath.ext.unmixing.service.ApposeArrays.allocate(org.apposed.appose.NDArray.DType.FLOAT32, 2, 2, 2),
                mask: qupath.ext.unmixing.service.ApposeArrays.allocate(org.apposed.appose.NDArray.DType.UINT8, 2, 2),
                type_max: -1d, skip_saturated: true, brighter_half: false], null)
        } catch (IOException e) {
            after = e.message
        }
        println "AFTER cancel the restarted process answers: ${after}"
        if (!String.valueOf(after).contains('no pixels')) problems << "no answer after the restart: ${after}"
    }
} catch (Throwable e) {
    e.printStackTrace()
    problems << "${e.class.simpleName}: ${e.message}"
}
println(problems ? "${tag}_FAIL " + problems.join('; ') : "${tag}_OK")
svc.shutdown()
