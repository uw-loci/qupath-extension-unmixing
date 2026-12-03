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
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import qupath.ext.unmixing.check.ImageFacts;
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
        Opts o = new Opts(options, "grouping", "brighterHalf", "skipSaturated", "overwrite", "withoutNames");
        Path target = target(project, name);
        AnnotationReferences.Options ao = new AnnotationReferences.Options(
                o.string("grouping", AnnotationReferences.GROUP_AUTO),
                o.bool("brighterHalf", false),
                o.bool("skipSaturated", true));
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
                            runner, imageData, imageName, entryId, annotations, ao, null, null);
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

    /** Saves the draft and records the file in the run. */
    private static Path save(ReferenceRuns.Run run, ScriptRunner runner, ReferenceDraft d, Path target, Opts o)
            throws IOException {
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

    private static String stripExtension(String name) {
        String n = name == null ? "image" : name;
        for (String ext : List.of(".ome.tiff", ".ome.tif", ".tiff", ".tif", ".czi", ".lif", ".nd2")) {
            if (n.toLowerCase(Locale.ROOT).endsWith(ext)) {
                return n.substring(0, n.length() - ext.length());
            }
        }
        return n;
    }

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
