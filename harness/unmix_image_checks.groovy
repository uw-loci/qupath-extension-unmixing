/*
 * M3 checks in a real QuPath with real LUMIC (headless):
 *   tools/qp-harness/bin/qp-script harness/unmix_image_checks.groovy <mode> <projectDir> <image> <refs.json> <workers> [normalization]
 *
 * The shadow jar must be installed in ~/QuPath/v0.7/extensions/ (qp-script runs the installed copy).
 * Each run deletes and rebuilds <projectDir> with one image and the reference set in
 * unmixing/references/.
 *
 * modes
 *   e2e     unmix the whole image; with <image dir>/ground_truth.json (harness/make_test_image.py)
 *           compare every band's pixels with the truth (0.1 %), then check annotations, metadata
 *           keys, the run folder and that every tile was computed once. Prints E2E_OK or E2E_FAIL.
 *   time    unmix and print one TIMING line (seconds, tiles, processes).
 *   cancel  start, cancel once half the tiles are done, then check: canceled status, no temporary
 *           or output file, no entry, and new PIDs for the processes that were busy. Prints
 *           CANCEL_OK or CANCEL_FAIL.
 *   cancel-quit  cancel at half, then return at once, so QuPath exits while the busy processes
 *           are still being stopped. Prints the PIDs; the caller checks none outlives QuPath.
 */
import qupath.ext.unmixing.analysis.UnmixedEntry
import qupath.ext.unmixing.run.RunLog
import qupath.ext.unmixing.run.RunRecord
import qupath.ext.unmixing.run.UnmixingPaths
import qupath.ext.unmixing.scripting.UnmixingScripts
import qupath.ext.unmixing.service.ApposeUnmixingService
import qupath.lib.images.ImageData
import qupath.lib.images.servers.ImageServers
import qupath.lib.objects.PathObjects
import qupath.lib.projects.Projects
import qupath.lib.regions.ImagePlane
import qupath.lib.regions.RegionRequest
import qupath.lib.roi.ROIs

import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path

def (mode, projArg, imageArg, refsArg, workersArg) = args.toList()
def norm = args.size() > 5 ? args[5] : 'none'
def problems = []

def projDir = new File(projArg)
if (projDir.exists()) projDir.deleteDir()
projDir.mkdirs()
def project = Projects.createProject(projDir, BufferedImage)
def refsDir = projDir.toPath().resolve('unmixing/references')
Files.createDirectories(refsDir)
def refsName = new File(refsArg).name
Files.copy(Path.of(refsArg), refsDir.resolve(refsName))
def server = ImageServers.buildServer(new File(imageArg).toURI())
def entry = project.addImage(server.builder)
entry.imageName = new File(imageArg).name
def imageData = new ImageData<BufferedImage>(server)
imageData.imageType = ImageData.ImageType.FLUORESCENCE
def anns = []
if (server.width == 300) { // the harness bands image
    anns = [['EGFP band', 10, 90], ['mCherry band', 110, 190], ['Mix band', 210, 290]].collect { n, x0, x1 ->
        def a = PathObjects.createAnnotationObject(ROIs.createRectangleROI(x0, 10, x1 - x0, 100, ImagePlane.defaultPlane))
        a.name = n
        a
    }
} else {
    anns = [PathObjects.createAnnotationObject(ROIs.createRectangleROI(100, 100, 400, 400, ImagePlane.defaultPlane))]
}
imageData.hierarchy.addObjects(anns)
entry.saveImageData(imageData)
project.syncChanges()

def svc = ApposeUnmixingService.instance
if (!svc.isAvailable()) svc.initialize { println "[setup] $it" }
def options = [normalization: norm, workers: workersArg as int]
def job = UnmixingScripts.createJob(project, entry, imageData, refsName, options, [], null)
def paths = UnmixingPaths.forProject(project)
println "RUN ${job.runId()} mode=$mode image=${entry.imageName} ${server.width}x${server.height}x${server.nChannels()} refs=$refsName workers=$workersArg norm=$norm"

if (mode == 'cancel' || mode == 'cancel-quit') {
    def outcome = null
    def error = null
    def t = Thread.start('cancel-check-run') {
        try { outcome = job.run() } catch (Throwable e) { error = e }
    }
    while (job.server() == null || job.progress().tilesDone() < job.server().tileCount() / 2) {
        if (!t.alive) break
        Thread.sleep(200)
    }
    def before = svc.workers().collectEntries { [(it.index()): it.pid()] }
    def doneAtCancel = job.progress().tilesDone()
    println "CANCEL at ${doneAtCancel} of ${job.server()?.tileCount()} tiles; PIDs before ${before}"
    def t0 = System.currentTimeMillis()
    job.cancel()
    t.join(120000)
    println "CANCEL returned in ${System.currentTimeMillis() - t0} ms: ${outcome ?: error}"
    if (mode == 'cancel-quit') {
        println 'QUIT_AFTER_CANCEL'
        return
    }
    // Restarted processes rejoin once their new process has started; the extra ones are stopped
    // by shrinkToCore at the end of the run, so slot 0 is the one to compare.
    def after = [:]
    for (int i = 0; i < 100; i++) {
        after = svc.workers().collectEntries { [(it.index()): it.pid()] }
        if (after[0] != null && after[0] > 0 && after[0] != before[0]) break
        Thread.sleep(300)
    }
    println "PIDs after ${after}"
    if (outcome?.status() != 'canceled') problems << "status ${outcome?.status()} error ${error}"
    if (after[0] == before[0]) problems << "slot 0 PID unchanged (${before[0]})"
    if (Files.exists(paths.tempRun(job.runId()))) problems << 'temporary folder left'
    def imgs = Files.exists(paths.images()) ? Files.list(paths.images()).withCloseable { it.count() } : 0
    if (imgs != 0) problems << "$imgs file(s) in unmixing/images"
    if (project.imageList.size() != 1) problems << 'an entry was added'
    def rec = RunRecord.read(paths.runJson(job.runId()))
    if (rec.status != 'canceled') problems << "record status ${rec.status}"
    if (RunLog.readIndex(paths)[-1][4] != 'canceled') problems << 'index.tsv row not canceled'
    println "RECORD status=${rec.status} image=${rec.images[0].status} tilesComputed=${job.server()?.tilesComputed()}"
    println(problems ? 'CANCEL_FAIL ' + problems.join('; ') : 'CANCEL_OK')
    return
}

def t0 = System.nanoTime()
def outcome = job.run()
def seconds = (System.nanoTime() - t0) / 1e9
def s = job.server()
println "OUTCOME ${outcome}"
println String.format(Locale.ROOT, 'TIMING image=%s size=%dx%d K=%d workers=%d seconds=%.1f tiles=%d computed=%d us_per_px=%.2f',
        entry.imageName, server.width, server.height, s.nChannels() - 1, job.progress().workers(), seconds,
        s.tileCount(), s.tilesComputed(), seconds * 1e6 / (server.width * server.height))
if (s.tilesComputed() != s.tileCount()) problems << "computed ${s.tilesComputed()} tiles for ${s.tileCount()}"
if (mode == 'time') {
    println(problems ? 'TIME_FAIL ' + problems.join('; ') : 'TIME_OK')
    return
}

// e2e
def out = project.imageList.find { UnmixedEntry.isOutput(it) }
if (out == null) { println 'E2E_FAIL no output entry'; return }
def od = out.readImageData()
def os = od.server
println "ENTRY '${out.imageName}' channels=${(0..<os.nChannels()).collect { os.getChannel(it).name }} levels=${os.nResolutions()}"
def truthFile = new File(new File(imageArg).parentFile, 'ground_truth.json')
if (truthFile.exists()) {
    def truth = new groovy.json.JsonSlurper().parse(truthFile)
    def img = os.readRegion(RegionRequest.createInstance(os.path, 1, 0, 0, os.width, os.height))
    def r = img.raster
    truth.bands.each { b ->
        def total = (b.EGFP as double) + (b.mCherry as double)
        ['EGFP', 'mCherry'].eachWithIndex { name, k ->
            double worst = 0
            double sum = 0
            int n = 0
            for (int y = 0; y < os.height; y++) {
                for (int x = (b.x[0] as int); x < (b.x[1] as int); x++) {
                    double v = r.getSampleDouble(x, y, k)
                    worst = Math.max(worst, Math.abs(v - (b[name] as double)))
                    sum += v
                    n++
                }
            }
            println String.format(Locale.ROOT, 'BAND x=%s %s truth=%.0f mean=%.3f worst_abs_err=%.4f (%.4f %% of %.0f)',
                    b.x, name, b[name] as double, sum / n, worst, 100 * worst / total, total)
            if (worst > 0.001 * total) problems << "band ${b.x} ${name} off by ${worst}"
        }
    }
}
if (od.hierarchy.annotationObjects.size() != imageData.hierarchy.annotationObjects.size())
    problems << "annotations ${od.hierarchy.annotationObjects.size()} vs ${imageData.hierarchy.annotationObjects.size()}"
['Unmixing kind', 'Unmixing source image', 'Unmixing source entry ID', 'Unmixing reference set', 'Unmixing references',
 'Unmixing references SHA-256', 'Unmixing run', 'Unmixing LUMIC', 'Unmixing normalization', 'Unmixing residual',
 'Unmixed with'].each { k ->
    if (!out.metadata[k]) problems << "metadata ${k} missing"
}
println "METADATA ${out.metadata.findAll { it.key.startsWith('Unmix') }}"
def id = outcome.runId()
[paths.runJson(id), paths.runText(id), paths.runLog(id), paths.runReferencesCopy(id), paths.rerunScript(id), paths.indexTsv()].each { p ->
    if (!Files.isRegularFile(p)) problems << "missing ${p}"
}
if (RunLog.readIndex(paths)[-1][0] != id) problems << 'index.tsv has no row for this run'
def rec = RunRecord.read(paths.runJson(id))
println "RECORD status=${rec.status} lumic=${rec.software.lumic} tiles=${rec.images[0].tiles} solved=${rec.images[0].solvedPixels} rel_residual=${rec.images[0].relativeResidual}"
println "RUN_FOLDER ${paths.runDir(id)}"
println(problems ? 'E2E_FAIL ' + problems.join('; ') : 'E2E_OK')
