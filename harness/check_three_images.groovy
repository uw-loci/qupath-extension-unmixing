/*
 * Data-check harness (M2): runs UnmixingScripts.check over a 3-image project built from
 * make_preflight_images.py output and asserts the only finding is E3 on the 31-channel image.
 *
 * args: projectDir referencesJson
 * Prints the report, one FACTS line per image, then CHECK_OK or CHECK_FAIL <reason>.
 * Run headless: tools/qp-harness/bin/qp-script harness/check_three_images.groovy <projectDir> <refs>
 */
import qupath.ext.unmixing.check.ImageFacts
import qupath.ext.unmixing.scripting.UnmixingScripts
import qupath.lib.projects.ProjectIO

def project = ProjectIO.loadProject(new File(args[0], 'project.qpproj'), java.awt.image.BufferedImage)
for (def entry : project.imageList) {
    def server = entry.serverBuilder.build()
    try {
        def f = ImageFacts.read(entry.imageName, entry.ID, server, true)
        def wl = f.wavelengthsNm()
        println "FACTS ${entry.imageName} channels=${f.nChannels()} type=${f.pixelType()} px=${f.pixelSizeUm()} " +
                "wavelengths=${wl == null ? 'none' : String.format(Locale.ROOT, '%.2f..%.2f', wl[0], wl[-1])} " +
                "source=${f.wavelengthSource()} saturated=${f.saturatedFraction()}"
    } finally {
        server.close()
    }
}
def report = UnmixingScripts.check(project, null, args[1])
println '--- report ---'
println report.toText()
println '--- rows ---'
report.rows().each { println "ROW ${it.code()} ${it.image()} ${it.severity()}" }
def problems = []
if (report.rows().size() != 1) problems << "expected 1 row, got ${report.rows().size()}"
def e3 = report.rows('E3')
if (e3.size() != 1 || e3[0].image() != 'c_31ch.ome.tif') problems << "E3 not on c_31ch.ome.tif only"
if (report.imagesToRun() != ['a_32ch_ome.ome.tif', 'b_32ch_names.ome.tif']) problems << "imagesToRun ${report.imagesToRun()}"
println(problems ? 'CHECK_FAIL ' + problems.join('; ') : 'CHECK_OK')
