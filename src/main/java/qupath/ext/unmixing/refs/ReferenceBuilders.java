/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.refs;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.unmixing.check.ImageFacts;
import qupath.ext.unmixing.inputs.OffsetSpec;
import qupath.ext.unmixing.run.RunRecord;
import qupath.ext.unmixing.run.UnmixingPaths;
import qupath.ext.unmixing.spectra.DetectorSpec;
import qupath.ext.unmixing.spectra.SpectrumCache;
import qupath.lib.images.ImageData;
import qupath.lib.objects.PathObject;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;

/** The three reference builders end to end: build, then save with LUMIC. Used by the facade. */
public final class ReferenceBuilders {

    private static final Logger logger = LoggerFactory.getLogger(ReferenceBuilders.class);

    private ReferenceBuilders() {}

    /** Builds from annotations and saves; see {@code UnmixingScripts.referencesFromAnnotations}. */
    public static Path fromAnnotations(
            ScriptRunner runner,
            Project<BufferedImage> project,
            ImageData<BufferedImage> imageData,
            Collection<PathObject> annotations,
            String name,
            Map<String, ?> options)
            throws IOException {
        UnmixingPaths.requireProject(project);
        Opts o = new Opts(
                options,
                "grouping",
                "brighterHalf",
                "skipSaturated",
                "overwrite",
                "withoutNames",
                "offset",
                "offsetClass");
        Path target = target(project, name);
        AnnotationReferences.Options ao = new AnnotationReferences.Options(
                o.string("grouping", AnnotationReferences.GROUP_AUTO),
                o.bool("brighterHalf", false),
                o.bool("skipSaturated", true),
                OffsetSpec.of(o.map().get("offset"), o.string("offsetClass", "")));
        ProjectImageEntry<BufferedImage> entry = project.getEntry(imageData);
        String imageName = imageName(entry, imageData);
        String entryId = entry == null ? null : entry.getID();
        return ReferenceRuns.record(
                project,
                RunRecord.KIND_REFERENCES_FROM_ANNOTATIONS,
                RunRecord.TRIGGER_SCRIPT,
                recorded(o, name),
                run -> {
                    ReferenceRuns.image(run, imageData, imageName, entryId);
                    ReferenceRuns.regions(run, annotations);
                    AnnotationReferences.Result r = AnnotationReferences.measure(
                            runner,
                            imageData,
                            imageName,
                            entryId,
                            entry == null ? null : entry.getMetadata(),
                            annotations,
                            ao,
                            null,
                            null);
                    for (ReferenceDraft.Component c : r.components()) {
                        c.putProvenance("skip_saturated", ao.skipSaturated());
                        c.putProvenance("brighter_half", ao.brighterHalf());
                    }
                    run.made(r.components());
                    ReferenceDraft d = new ReferenceDraft();
                    d.add(
                            r.components(),
                            ReferenceDraft.METHOD_ANNOTATIONS,
                            r.wavelengthsNm(),
                            null,
                            r.detectorProvenance(),
                            r.imageProvenance());
                    return save(run, runner, d, target, o);
                });
    }

    /**
     * Builds one set from annotations on several images (single-stain controls, for example),
     * the way the Reference Spectra window combines them: one measure run per image, then one
     * save run. See {@code UnmixingScripts.referencesFromImages}.
     *
     * @param byImage keys: a project image name, a {@link ProjectImageEntry} or an {@link
     *     ImageData}; values: the annotations to measure on that image, or null for every area
     *     annotation on it
     * @param current the open image, used for an entry key that names it (so unsaved annotations
     *     count); may be null
     */
    public static Path fromImages(
            ScriptRunner runner,
            Project<BufferedImage> project,
            Map<?, ? extends Collection<PathObject>> byImage,
            String name,
            Map<String, ?> options,
            ImageData<BufferedImage> current)
            throws IOException {
        UnmixingPaths.requireProject(project);
        Opts o = new Opts(
                options,
                "grouping",
                "brighterHalf",
                "skipSaturated",
                "overwrite",
                "withoutNames",
                "offset",
                "offsetClass");
        Path target = target(project, name);
        boolean overwrite = o.bool("overwrite", false);
        if (Files.exists(target) && !overwrite) {
            throw new FileAlreadyExistsException(
                    target.toString(),
                    null,
                    "A reference set named " + name.strip()
                            + " already exists. Choose another name, or pass overwrite: true.");
        }
        if (byImage == null || byImage.isEmpty()) {
            throw new IllegalArgumentException("Give at least one image with annotations.");
        }
        AnnotationReferences.Options ao = new AnnotationReferences.Options(
                o.string("grouping", AnnotationReferences.GROUP_AUTO),
                o.bool("brighterHalf", false),
                o.bool("skipSaturated", true),
                OffsetSpec.of(o.map().get("offset"), o.string("offsetClass", "")));
        // An unknown grouping is refused before any image is opened or measured.
        AnnotationReferences.resolveGrouping(ao.grouping(), List.of());
        List<ImageData<BufferedImage>> opened = new ArrayList<>();
        try {
            List<Source> sources = new ArrayList<>();
            for (Map.Entry<?, ? extends Collection<PathObject>> e : byImage.entrySet()) {
                sources.add(source(project, e.getKey(), e.getValue(), current, opened));
            }
            ReferenceDraft d = new ReferenceDraft();
            String firstImage = null;
            for (Source src : sources) {
                AnnotationReferences.Result r = ReferenceRuns.measureAnnotations(
                        project,
                        RunRecord.TRIGGER_SCRIPT,
                        runner,
                        src.data(),
                        src.imageName(),
                        src.entryId(),
                        src.areas(),
                        ao,
                        null,
                        null);
                if (d.nChannels() >= 0 && r.components().get(0).values().length != d.nChannels()) {
                    throw new IllegalArgumentException(String.format(
                            Locale.ROOT,
                            "%s has %d channels but %s has %d. Every image must have the same channels, in the "
                                    + "same order.",
                            src.imageName(),
                            r.components().get(0).values().length,
                            firstImage,
                            d.nChannels()));
                }
                d.add(
                        r.components(),
                        ReferenceDraft.METHOD_ANNOTATIONS,
                        r.wavelengthsNm(),
                        null,
                        r.detectorProvenance(),
                        r.imageProvenance());
                firstImage = firstImage == null ? src.imageName() : firstImage;
            }
            requireSavable(d);
            return ReferenceRuns.save(
                            project,
                            RunRecord.TRIGGER_SCRIPT,
                            runner,
                            d,
                            target,
                            overwrite,
                            o.bool("withoutNames", false),
                            Clock.systemUTC())
                    .path();
        } finally {
            for (ImageData<BufferedImage> data : opened) {
                try {
                    data.getServer().close();
                } catch (Exception e) {
                    logger.debug("Could not close {}: {}", data.getServer().getPath(), e.toString());
                }
            }
        }
    }

    /** One image of {@link #fromImages}: its data, names and the area annotations to measure. */
    private record Source(ImageData<BufferedImage> data, String imageName, String entryId, List<PathObject> areas) {}

    @SuppressWarnings("unchecked")
    private static Source source(
            Project<BufferedImage> project,
            Object key,
            Collection<PathObject> annotations,
            ImageData<BufferedImage> current,
            List<ImageData<BufferedImage>> opened)
            throws IOException {
        ImageData<BufferedImage> data;
        ProjectImageEntry<BufferedImage> entry;
        if (key instanceof ImageData<?> d) {
            data = (ImageData<BufferedImage>) d;
            entry = project.getEntry(data);
        } else {
            if (key instanceof ProjectImageEntry<?> pe) {
                entry = (ProjectImageEntry<BufferedImage>) pe;
            } else if (key instanceof CharSequence cs) {
                entry = entryNamed(project, cs.toString());
            } else {
                throw new IllegalArgumentException(
                        "Give each image as its project name, a project entry or an " + "ImageData, not "
                                + (key == null ? "null" : key.getClass().getSimpleName()) + ".");
            }
            if (current != null && entry.equals(project.getEntry(current))) {
                data = current;
            } else {
                data = entry.readImageData();
                opened.add(data);
            }
        }
        String imageName = imageName(entry, data);
        Collection<PathObject> given =
                annotations != null ? annotations : data.getHierarchy().getAnnotationObjects();
        List<PathObject> areas = new ArrayList<>();
        for (PathObject p : given) {
            if (p.isAnnotation() && p.getROI() != null && p.getROI().isArea()) {
                areas.add(p);
            }
        }
        if (areas.isEmpty()) {
            throw new IllegalArgumentException(imageName + " has no area annotations to measure.");
        }
        return new Source(data, imageName, entry == null ? null : entry.getID(), areas);
    }

    private static ProjectImageEntry<BufferedImage> entryNamed(Project<BufferedImage> project, String name) {
        List<ProjectImageEntry<BufferedImage>> found = project.getImageList().stream()
                .filter(e -> name.equals(e.getImageName()))
                .toList();
        if (found.isEmpty()) {
            throw new IllegalArgumentException("No image named " + name + " in the project.");
        }
        if (found.size() > 1) {
            throw new IllegalArgumentException(found.size() + " project images are named " + name
                    + "; give their project entries instead of the name.");
        }
        return found.get(0);
    }

    /**
     * Refuses a draft a script cannot save, in script wording (the window's wording refers to its
     * check boxes and table).
     */
    static void requireSavable(ReferenceDraft d) {
        List<ReferenceDraft.Component> inc = d.included();
        Map<String, ReferenceDraft.Component> seen = new java.util.HashMap<>();
        for (ReferenceDraft.Component c : inc) {
            String n = c.name() == null ? "" : c.name().strip();
            if (n.equalsIgnoreCase("Residual")) {
                throw new IllegalArgumentException("A component is named Residual, the name of the residual "
                        + "channel. Rename that annotation or class.");
            }
            ReferenceDraft.Component other = seen.putIfAbsent(n.toLowerCase(Locale.ROOT), c);
            if (other != null) {
                String a = imageOf(other);
                String b = imageOf(c);
                String from = a != null && b != null && !a.equals(b) ? " (from " + a + " and " + b + ")" : "";
                throw new IllegalArgumentException("Two components are named " + n + from + "; names must differ. "
                        + "Rename the annotations or classes, or pass grouping: 'image' to name each component "
                        + "after its image.");
            }
        }
        if (inc.size() < 2) {
            throw new IllegalArgumentException(String.format(
                    Locale.ROOT,
                    "A reference set needs at least two components; this call made %d. Measure annotations of "
                            + "two or more classes (or pass grouping: 'annotation'), or combine single-stain "
                            + "images with referencesFromImages.",
                    inc.size()));
        }
    }

    private static String imageOf(ReferenceDraft.Component c) {
        Object image = c.provenance().get(ReferenceDraft.KEY_IMAGE);
        Object n = image instanceof Map<?, ?> m ? m.get("name") : null;
        return n == null ? null : n.toString();
    }

    /** Saves the draft and records the file in the run. */
    private static Path save(ReferenceRuns.Run run, ScriptRunner runner, ReferenceDraft d, Path target, Opts o)
            throws IOException {
        requireSavable(d);
        var set = ReferenceWriter.save(
                runner, d, target, o.bool("overwrite", false), o.bool("withoutNames", false), Clock.systemUTC());
        run.saved(set);
        return set.path();
    }

    /** The options as given, plus the set name, for the run record. */
    private static Map<String, Object> recorded(Opts o, String name) {
        Map<String, Object> m = new java.util.LinkedHashMap<>(o.map());
        m.put("name", name);
        return m;
    }

    /** Builds from curves and saves; see {@code UnmixingScripts.referencesFromLibrary}. */
    public static Path fromLibrary(
            ScriptRunner runner,
            Project<BufferedImage> project,
            List<String> curves,
            String detector,
            String name,
            ImageData<BufferedImage> imageForDetector,
            Map<String, ?> options)
            throws IOException {
        UnmixingPaths.requireProject(project);
        Opts o = new Opts(options, "overwrite", "withoutNames");
        Path target = target(project, name);
        SpectrumCache cache = cache(project);
        List<SpectrumCache.Curve> resolved = resolveCurves(cache, curves);
        DetectorSpec spec = resolveDetector(detector, imageForDetector);
        Map<String, Object> rec = recorded(o, name);
        rec.put("curves", curves);
        rec.put("detector", detector);
        return ReferenceRuns.record(
                project, RunRecord.KIND_REFERENCES_FROM_LIBRARY, RunRecord.TRIGGER_SCRIPT, rec, run -> {
                    run.build().detector = spec.describe();
                    run.build().curves = resolved.stream()
                            .map(c -> c.displayName() + " (" + c.key() + ", " + c.note() + ")")
                            .toList();
                    ReferenceRuns.network(run, resolved);
                    LibraryReferences.Result r = LibraryReferences.sample(runner, resolved, spec);
                    run.made(r.components());
                    ReferenceDraft d = new ReferenceDraft();
                    d.add(
                            r.components(),
                            ReferenceDraft.METHOD_LIBRARY,
                            r.centersNm(),
                            r.bandsNm(),
                            r.detectorProvenance(),
                            null);
                    return save(run, runner, d, target, o);
                });
    }

    /** Finds, refines and saves; see {@code UnmixingScripts.referencesFromCandidates}. */
    @SuppressWarnings("unchecked")
    public static Path fromCandidates(
            ScriptRunner runner,
            Project<BufferedImage> project,
            ImageData<BufferedImage> imageData,
            Collection<PathObject> regions,
            int components,
            Map<String, ?> options)
            throws IOException {
        UnmixingPaths.requireProject(project);
        Opts o = new Opts(
                options,
                "name",
                "names",
                "samplePixels",
                "npc",
                "noisePercent",
                "maxIterations",
                "tolPercent",
                "mcrNorm",
                "seed",
                "refine",
                "overwrite",
                "withoutNames",
                "z",
                "t");
        ProjectImageEntry<BufferedImage> entry = project.getEntry(imageData);
        String imageName = imageName(entry, imageData);
        String name = o.string("name", "candidates " + UnmixingPaths.sanitize(stripExtension(imageName), 60, "image"));
        Path target = target(project, name);
        CandidateSearch.Settings d0 = CandidateSearch.Settings.defaults();
        CandidateSearch.Settings s = new CandidateSearch.Settings(
                o.integer("samplePixels", d0.samplePixels()),
                o.integer("npc", d0.npc()),
                o.number("noisePercent", d0.noisePercent()),
                o.integer("maxIterations", d0.maxIterations()),
                o.number("tolPercent", d0.tolPercent()),
                o.string("mcrNorm", d0.norm()),
                o.integer("seed", (int) d0.seed()));
        String entryId = entry == null ? null : entry.getID();
        Map<String, Object> rec = recorded(o, name);
        rec.put("components", components);
        return ReferenceRuns.record(project, RunRecord.KIND_CANDIDATE_SPECTRA, RunRecord.TRIGGER_SCRIPT, rec, run -> {
            ReferenceRuns.image(run, imageData, imageName, entryId);
            ReferenceRuns.regions(run, regions);
            CandidateSearch.Sample sample = CandidateSearch.samplePixels(
                    imageData.getServer(), regions, o.integer("z", 0), o.integer("t", 0), s.samplePixels(), s.seed());
            run.build().sample = sample.description() + ", " + sample.n() + " pixels";
            run.build().z = o.integer("z", 0);
            run.build().t = o.integer("t", 0);
            double[][] start = CandidateSearch.findCandidates(runner, sample, components, s);
            double[][] spectra = start;
            CandidateSearch.Refined refined = null;
            if (o.bool("refine", true)) {
                refined = CandidateSearch.refine(runner, sample, start, s, null);
                spectra = refined.spectra();
                run.build().result = refined.statusLine();
            }
            List<ReferenceDraft.Component> comps =
                    CandidateSearch.components(spectra, refined == null ? "candidate" : "mcr_als", sample, s, refined);
            Object names = o.raw("names");
            for (int i = 0; i < comps.size(); i++) {
                comps.get(i).setIncluded(true);
                if (names instanceof List<?> l && i < l.size()) {
                    comps.get(i).setName(String.valueOf(l.get(i)));
                } else {
                    comps.get(i).setName("Component " + (i + 1));
                }
            }
            run.made(comps);
            ImageFacts facts = ImageFacts.read(imageName, entryId, imageData.getServer(), false);
            ReferenceDraft d = new ReferenceDraft();
            d.add(
                    comps,
                    ReferenceDraft.METHOD_CANDIDATES,
                    facts.wavelengthsNm(),
                    null,
                    null,
                    ImageProvenance.of(facts, imageData.getServer(), o.integer("z", 0), o.integer("t", 0)));
            return save(run, runner, d, target, o);
        });
    }

    /**
     * Curves from facade strings: {@code bundled:EGFP}, {@code fpbase:205} (must be cached
     * already; scripts never download) or {@code csv:<path>} (added to the cache).
     */
    public static List<SpectrumCache.Curve> resolveCurves(SpectrumCache cache, List<String> curves) throws IOException {
        if (curves == null || curves.isEmpty()) {
            throw new IllegalArgumentException("Give at least one curve, e.g. 'bundled:EGFP'.");
        }
        List<SpectrumCache.Curve> out = new ArrayList<>();
        for (String c : curves) {
            int colon = c == null ? -1 : c.indexOf(':');
            if (colon < 0) {
                throw new IllegalArgumentException(
                        "Curve '" + c + "' needs a prefix: bundled:<name>, fpbase:<id> or csv:<path>.");
            }
            String kind = c.substring(0, colon).toLowerCase(Locale.ROOT);
            String value = c.substring(colon + 1).strip();
            switch (kind) {
                case "bundled" ->
                    out.add(SpectrumCache.bundled().stream()
                            .filter(b -> b.key().equalsIgnoreCase(value)
                                    || b.displayName().equalsIgnoreCase(value))
                            .findFirst()
                            .orElseThrow(() -> new IllegalArgumentException("LUMIC has no bundled curve " + value
                                    + ". Bundled: "
                                    + SpectrumCache.bundled().stream()
                                            .map(SpectrumCache.Curve::displayName)
                                            .toList())));
                case "fpbase" ->
                    out.add(cache.find("fpbase" + value.replaceAll("[^0-9]", ""))
                            .orElseThrow(() -> new IOException("FPbase spectrum " + value + " is not downloaded yet. "
                                    + "Download it once in Reference spectra (From fluorophore curves > Download "
                                    + "from FPbase...); scripts never connect to the internet.")));
                case "csv" -> out.add(cache.addUserCsv(Path.of(value)));
                default ->
                    throw new IllegalArgumentException(
                            "Curve '" + c + "': use bundled:<name>, fpbase:<id> or csv:<path>.");
            }
        }
        return out;
    }

    /**
     * {@code profile:980_32ch}, {@code image} (the image's channel wavelengths) or {@code
     * centers:500,510,...} (nm).
     */
    public static DetectorSpec resolveDetector(String detector, ImageData<BufferedImage> image) {
        String d = detector == null ? "" : detector.strip();
        if (d.startsWith("profile:")) {
            return DetectorSpec.profile(d.substring("profile:".length()).strip());
        }
        if (d.startsWith("centers:")) {
            String[] parts = d.substring("centers:".length()).split(",");
            double[] centers = new double[parts.length];
            for (int i = 0; i < parts.length; i++) {
                centers[i] = Double.parseDouble(parts[i].strip());
            }
            return DetectorSpec.centers(centers, DetectorSpec.SOURCE_TYPED);
        }
        if (d.equals("image")) {
            if (image == null) {
                throw new IllegalArgumentException("detector 'image' needs an image.");
            }
            ImageFacts facts =
                    ImageFacts.read(image.getServer().getMetadata().getName(), null, image.getServer(), false);
            if (facts.wavelengthsNm() == null) {
                throw new IllegalArgumentException("No wavelengths found in this image's metadata or channel names. "
                        + "Use 'centers:...' or 'profile:980_32ch'.");
            }
            return DetectorSpec.centers(facts.wavelengthsNm(), facts.wavelengthSource());
        }
        throw new IllegalArgumentException(
                "detector must be 'profile:980_32ch', 'image' or 'centers:<nm>,<nm>,...', not '" + detector + "'");
    }

    /** The project's curve cache ({@code unmixing/spectra-cache/}). */
    public static SpectrumCache cache(Project<?> project) {
        return new SpectrumCache(UnmixingPaths.forProject(project).spectraCache());
    }

    /** Where a set named {@code name} is saved: the project's {@code unmixing/references/<name>.json}. */
    public static Path target(Project<?> project, String name) {
        UnmixingPaths.requireProject(project);
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Name the reference set.");
        }
        String problem = ReferenceDraft.setNameProblem(name);
        if (problem != null) {
            throw new IllegalArgumentException(problem);
        }
        return UnmixingPaths.forProject(project).references().resolve(name.strip() + ".json");
    }

    private static String imageName(ProjectImageEntry<BufferedImage> entry, ImageData<BufferedImage> imageData) {
        return entry != null
                ? entry.getImageName()
                : imageData.getServer().getMetadata().getName();
    }

    /** The image name without its file extension ({@code .ome.tif} counts as one). */
    static String stripExtension(String name) {
        String n = name == null ? "image" : name;
        for (String ext : List.of(".ome.tiff", ".ome.tif", ".ome.zarr")) {
            if (n.toLowerCase(Locale.ROOT).endsWith(ext)) {
                return n.substring(0, n.length() - ext.length());
            }
        }
        java.util.regex.Matcher m = EXTENSION.matcher(n);
        return m.find() && m.start() > 0 ? n.substring(0, m.start()) : n;
    }

    private static final java.util.regex.Pattern EXTENSION =
            java.util.regex.Pattern.compile("\\.[A-Za-z][A-Za-z0-9]{1,5}$");

    /** Option map with a fixed key set: an unknown key is an error. */
    static final class Opts {
        private final Map<String, ?> map;

        Opts(Map<String, ?> map, String... allowed) {
            this.map = map == null ? Map.of() : map;
            Set<String> ok = Set.of(allowed);
            Set<String> bad = new TreeSet<>(this.map.keySet());
            bad.removeAll(ok);
            if (!bad.isEmpty()) {
                throw new IllegalArgumentException("Unknown option(s) " + bad + "; allowed: " + new TreeSet<>(ok));
            }
        }

        Object raw(String key) {
            return map.get(key);
        }

        Map<String, ?> map() {
            return map;
        }

        String string(String key, String def) {
            Object v = map.get(key);
            return v == null ? def : v.toString();
        }

        boolean bool(String key, boolean def) {
            Object v = map.get(key);
            if (v == null) {
                return def;
            }
            if (v instanceof Boolean b) {
                return b;
            }
            throw new IllegalArgumentException(key + " must be true or false, not " + v);
        }

        int integer(String key, int def) {
            Object v = map.get(key);
            if (v == null) {
                return def;
            }
            if (v instanceof Number n && n.doubleValue() == Math.rint(n.doubleValue())) {
                return n.intValue();
            }
            throw new IllegalArgumentException(key + " must be a whole number, not " + v);
        }

        double number(String key, double def) {
            Object v = map.get(key);
            if (v == null) {
                return def;
            }
            if (v instanceof Number n) {
                return n.doubleValue();
            }
            throw new IllegalArgumentException(key + " must be a number, not " + v);
        }
    }
}
