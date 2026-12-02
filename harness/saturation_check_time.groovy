/*
 * Times the data check's saturation sample on a large image (M4), against the M2 method (one
 * downsampled read of the whole image, longest side 2048).
 * args: image
 * Prints NEW_SAMPLE seconds + what was read, OLD_READ seconds.
 */
import qupath.ext.unmixing.check.ImageFacts
import qupath.lib.images.servers.ImageServers
import qupath.lib.regions.RegionRequest

def server = ImageServers.buildServer(new File(args[0]).toURI())
println "IMAGE ${server.width}x${server.height}x${server.nChannels()} levels=${server.nResolutions()}"
def t0 = System.nanoTime()
def f = ImageFacts.read('img', null, server, true)
println String.format(Locale.ROOT, 'NEW_SAMPLE %.2f s saturated=%s sample=%s', (System.nanoTime() - t0) / 1e9, f.saturatedFraction(), f.saturationSample())
server.close()
server = ImageServers.buildServer(new File(args[0]).toURI())
t0 = System.nanoTime()
double d = Math.max(1.0, Math.max(server.width, server.height) / 2048.0)
def img = server.readRegion(RegionRequest.createInstance(server.path, d, 0, 0, server.width, server.height))
println String.format(Locale.ROOT, 'OLD_READ %.2f s (%dx%d)', (System.nanoTime() - t0) / 1e9, img.width, img.height)
server.close()
