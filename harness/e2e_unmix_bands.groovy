/*
 * End-to-end check in a running QuPath (MCP driver: qupath_run_groovy, or the script editor).
 * 1. Make the data: python harness/make_test_image.py (in a Python with LUMIC; writes to the
 *    current directory), and point UNMIXING_TEST_DIR at that directory before starting QuPath.
 * 2. Run this script. It opens the image, adds one annotation per band and unmixes each in a
 *    background thread with the measurements output (UnmixingScripts.unmixAnnotation),
 *    appending results to e2e_progress.txt (DONE or FAILED at the end).
 *    For the new-image output, see unmix_image_checks.groovy (headless).
 * Expected (ground_truth.json): EGFP band 1000/0, mCherry band 0/2000, Mix band 600/900,
 * each within 0.1 %; measured 2026-11-29: 999.98/0.01, 0.01/2000.00, 600.01/900.00.
 */
import qupath.lib.roi.ROIs
import qupath.lib.objects.PathObjects
import qupath.lib.regions.ImagePlane
def dir = (System.getenv('UNMIXING_TEST_DIR') ?: '/tmp/unmixing-test') + '/'
def f = new File(dir + 'e2e_progress.txt'); f.text = ''
fx { qupath.lib.gui.QuPathGUI.getInstance().openImage(qupath.lib.gui.QuPathGUI.getInstance().getViewer(), dir + 'spectral_egfp_mcherry_32ch.ome.tif', false, false) }
def imageData = qupath.lib.gui.QuPathGUI.getInstance().getImageData()
def server = imageData.server
f << "image ${server.width}x${server.height} channels ${server.nChannels()} rgb ${server.isRGB()}\n"
def anns = [['EGFP band', 10, 90], ['mCherry band', 110, 190], ['Mix band', 210, 290]].collect { n, x0, x1 ->
    def a = PathObjects.createAnnotationObject(ROIs.createRectangleROI(x0, 10, x1 - x0, 100, ImagePlane.getDefaultPlane()))
    a.name = n; a }
imageData.hierarchy.addObjects(anns)
def cls = Thread.currentThread().contextClassLoader.loadClass('qupath.ext.unmixing.scripting.UnmixingScripts')
Thread.start('unmix-e2e') {
    try {
        anns.each { a ->
            def t0 = System.currentTimeMillis()
            def r = cls.unmixAnnotation(imageData, a, dir + 'refs_egfp_mcherry.json', [normalization: 'none'])
            f << "${a.name}: ${r} (${System.currentTimeMillis() - t0} ms)\n"
        }
        f << 'DONE\n'
    } catch (Throwable t) { f << 'FAILED ' + t + '\n' }
}
'started'
