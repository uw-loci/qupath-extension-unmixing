/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.spectra;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Reads emission spectra from FPbase's public GraphQL endpoint over HTTPS. Only an explicit
 * user action calls it. A request carries the query and, for one spectrum, its numeric ID;
 * nothing about the user, the image or the project.
 */
public final class FpbaseClient {

    /** The only address this client contacts. */
    public static final URI ENDPOINT = URI.create("https://www.fpbase.org/graphql/");

    /** Address of a spectrum in FPbase's spectra viewer, for provenance. */
    static final String SPECTRUM_URL = "https://www.fpbase.org/spectra/?s=%d";

    static final String CATALOG_QUERY = "{ spectra(subtype: \"EM\") { id category owner { name slug } } }";
    static final String SPECTRUM_QUERY =
            "query($id: Int!) { spectrum(id: $id) { id category subtype owner { name slug } data } }";

    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final Gson GSON =
            new com.google.gson.GsonBuilder().disableHtmlEscaping().create();

    /** Sends one JSON body to a URI and returns the response body. */
    public interface Transport {
        String post(URI uri, String jsonBody) throws IOException;
    }

    /** One emission spectrum in FPbase's list. */
    public record Entry(int id, String name, String category, String slug) {}

    /** One downloaded emission curve. */
    public record Spectrum(
            int id,
            String name,
            String category,
            String slug,
            double[] wavelengthsNm,
            double[] values,
            String url,
            String retrievedUtc) {

        @Override
        public boolean equals(Object o) {
            return o instanceof Spectrum s
                    && id == s.id
                    && Objects.equals(name, s.name)
                    && Objects.equals(category, s.category)
                    && Objects.equals(slug, s.slug)
                    && Arrays.equals(wavelengthsNm, s.wavelengthsNm)
                    && Arrays.equals(values, s.values)
                    && Objects.equals(url, s.url)
                    && Objects.equals(retrievedUtc, s.retrievedUtc);
        }

        @Override
        public int hashCode() {
            return Objects.hash(id, name, Arrays.hashCode(wavelengthsNm), Arrays.hashCode(values), retrievedUtc);
        }

        @Override
        public String toString() {
            return "Spectrum[" + id + " " + name + ", " + wavelengthsNm.length + " samples]";
        }
    }

    private final Transport transport;
    private final Clock clock;

    /** @param transport sends requests; tests pass recorded responses */
    public FpbaseClient(Transport transport) {
        this(transport, Clock.systemUTC());
    }

    FpbaseClient(Transport transport, Clock clock) {
        this.transport = Objects.requireNonNull(transport);
        this.clock = Objects.requireNonNull(clock);
    }

    /** @return a client using the JDK's HTTP client: HTTPS only, no redirects, 30 s timeouts */
    public static FpbaseClient create() {
        HttpClient http = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(TIMEOUT)
                .build();
        String userAgent = "qupath-extension-unmixing/" + version();
        return new FpbaseClient((uri, body) -> {
            if (!"https".equalsIgnoreCase(uri.getScheme())) {
                throw new IOException("Refusing a non-HTTPS address: " + uri);
            }
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(TIMEOUT)
                    .header("Content-Type", "application/json")
                    .header("User-Agent", userAgent)
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response;
            try {
                response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while contacting " + uri.getHost(), e);
            }
            if (response.statusCode() != 200) {
                throw new IOException(uri.getHost() + " answered HTTP " + response.statusCode());
            }
            return response.body();
        });
    }

    /** @return every emission spectrum FPbase lists (proteins and dyes) */
    public List<Entry> catalog() throws IOException {
        JsonObject data = send(CATALOG_QUERY, null);
        JsonElement spectra = data.get("spectra");
        if (spectra == null || !spectra.isJsonArray()) {
            throw new IOException("fpbase.org sent an unexpected answer (no spectra list).");
        }
        List<Entry> out = new ArrayList<>();
        for (JsonElement e : spectra.getAsJsonArray()) {
            JsonObject o = e.getAsJsonObject();
            JsonObject owner = object(o, "owner");
            if (owner == null || string(owner, "name") == null) {
                continue;
            }
            out.add(new Entry(
                    Integer.parseInt(string(o, "id")),
                    string(owner, "name"),
                    categoryWord(string(o, "category")),
                    string(owner, "slug")));
        }
        return out;
    }

    /**
     * Entries whose name matches {@code text}, ignoring case: names starting with it, then names
     * containing it; alphabetical within each group, so an exact name comes first.
     */
    public static List<Entry> search(List<Entry> catalog, String text) {
        String t = text == null ? "" : text.strip().toLowerCase(Locale.ROOT);
        if (t.isEmpty()) {
            return List.of();
        }
        List<Entry> prefix = new ArrayList<>();
        List<Entry> contains = new ArrayList<>();
        for (Entry e : catalog) {
            String n = e.name().toLowerCase(Locale.ROOT);
            if (n.startsWith(t)) {
                prefix.add(e);
            } else if (n.contains(t)) {
                contains.add(e);
            }
        }
        var byName = java.util.Comparator.comparing((Entry e) -> e.name().toLowerCase(Locale.ROOT))
                .thenComparingInt(Entry::id);
        prefix.sort(byName);
        contains.sort(byName);
        List<Entry> out = new ArrayList<>(prefix);
        out.addAll(contains);
        return out;
    }

    /**
     * Downloads one emission spectrum. The request body holds the query and this ID only.
     *
     * @throws IOException on a network failure, an unknown ID, a spectrum that is not an
     *     emission spectrum, or invalid data
     */
    public Spectrum fetchEmission(int id) throws IOException {
        JsonObject data = send(SPECTRUM_QUERY, Map.of("id", id));
        JsonObject s = object(data, "spectrum");
        if (s == null) {
            throw new IOException("fpbase.org has no spectrum with ID " + id + ".");
        }
        JsonObject owner = object(s, "owner");
        String name = owner == null ? null : string(owner, "name");
        String label = name == null ? "ID " + id : name + ", ID " + id;
        String subtype = string(s, "subtype");
        if (!"EM".equals(subtype)) {
            throw new IOException(
                    "Spectrum " + label + " is not an emission spectrum (FPbase subtype " + subtype + ").");
        }
        JsonElement points = s.get("data");
        if (points == null || !points.isJsonArray()) {
            throw new IOException("Spectrum " + label + " has no data.");
        }
        JsonArray arr = points.getAsJsonArray();
        double[] w = new double[arr.size()];
        double[] v = new double[arr.size()];
        try {
            for (int i = 0; i < arr.size(); i++) {
                JsonArray p = arr.get(i).getAsJsonArray();
                w[i] = p.get(0).getAsDouble();
                v[i] = p.get(1).getAsDouble();
            }
        } catch (RuntimeException e) {
            throw new IOException("Spectrum " + label + " has malformed data points.", e);
        }
        String problem = SpectrumCache.curveProblem(w, v);
        if (problem != null) {
            throw new IOException("Spectrum " + label + " from fpbase.org is not usable: " + problem);
        }
        return new Spectrum(
                id,
                name == null ? "Spectrum " + id : name,
                categoryWord(string(s, "category")),
                owner == null ? null : string(owner, "slug"),
                w,
                v,
                String.format(Locale.ROOT, SPECTRUM_URL, id),
                Instant.now(clock).truncatedTo(ChronoUnit.SECONDS).toString());
    }

    /** The exact request body for a query (with optional variables). */
    static String body(String query, Map<String, Object> variables) {
        JsonObject o = new JsonObject();
        o.addProperty("query", query);
        if (variables != null) {
            o.add("variables", GSON.toJsonTree(variables));
        }
        return GSON.toJson(o);
    }

    private JsonObject send(String query, Map<String, Object> variables) throws IOException {
        String response;
        try {
            response = transport.post(ENDPOINT, body(query, variables));
        } catch (IOException e) {
            String why = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            throw new IOException("No answer from fpbase.org (" + why + ")", e);
        }
        JsonObject root;
        try {
            root = JsonParser.parseString(response == null ? "" : response).getAsJsonObject();
        } catch (JsonParseException | IllegalStateException e) {
            throw new IOException("fpbase.org sent an answer that is not JSON.", e);
        }
        JsonElement errors = root.get("errors");
        if (errors != null && errors.isJsonArray() && !errors.getAsJsonArray().isEmpty()) {
            JsonElement first = errors.getAsJsonArray().get(0);
            String msg = first.isJsonObject() ? string(first.getAsJsonObject(), "message") : null;
            throw new IOException("fpbase.org reported an error: " + (msg == null ? first.toString() : msg));
        }
        JsonObject data = object(root, "data");
        if (data == null) {
            throw new IOException("fpbase.org sent an unexpected answer (no data).");
        }
        return data;
    }

    static String categoryWord(String code) {
        if (code == null) {
            return "unknown";
        }
        return switch (code) {
            case "P" -> "protein";
            case "D" -> "dye";
            case "F" -> "filter";
            case "L" -> "light";
            case "C" -> "camera";
            default -> code.toLowerCase(Locale.ROOT);
        };
    }

    private static JsonObject object(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    private static String string(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }

    private static String version() {
        String v = FpbaseClient.class.getPackage() == null
                ? null
                : FpbaseClient.class.getPackage().getImplementationVersion();
        return v == null || v.isBlank() ? "dev" : v;
    }
}
