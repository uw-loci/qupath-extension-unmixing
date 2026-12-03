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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** FPbase client against responses recorded from fpbase.org on 2026-12-02 (no network). */
class FpbaseClientTest {

    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-02T14:00:00Z"), ZoneOffset.UTC);

    /** Replies with one recorded file and keeps every request it was sent. */
    static final class Recorded implements FpbaseClient.Transport {
        final String reply;
        final List<String> bodies = new ArrayList<>();
        final List<URI> uris = new ArrayList<>();

        Recorded(String fixture) throws IOException {
            this.reply = fixture(fixture);
        }

        @Override
        public String post(URI uri, String jsonBody) {
            uris.add(uri);
            bodies.add(jsonBody);
            return reply;
        }
    }

    static String fixture(String name) throws IOException {
        try (InputStream in =
                FpbaseClientTest.class.getClassLoader().getResourceAsStream("qupath/ext/unmixing/fpbase/" + name)) {
            if (in == null) {
                throw new IOException("missing fixture " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void fetchSendsOnlyTheQueryAndTheId() throws IOException {
        Recorded t = new Recorded("spectrum_18_response.json");
        new FpbaseClient(t, CLOCK).fetchEmission(18);
        assertEquals(List.of(FpbaseClient.ENDPOINT), t.uris);
        assertEquals(
                List.of("{\"query\":\"query($id: Int!) { spectrum(id: $id) { id category subtype owner { name slug }"
                        + " data } }\",\"variables\":{\"id\":18}}"),
                t.bodies);
    }

    @Test
    void catalogRequestCarriesNoVariables() throws IOException {
        Recorded t = new Recorded("catalog_response.json");
        new FpbaseClient(t, CLOCK).catalog();
        assertEquals(
                List.of("{\"query\":\"{ spectra(subtype: \\\"EM\\\") { id category owner { name slug } } }\"}"),
                t.bodies);
    }

    @Test
    void endpointIsHttps() {
        assertEquals("https", FpbaseClient.ENDPOINT.getScheme());
        assertEquals("www.fpbase.org", FpbaseClient.ENDPOINT.getHost());
    }

    @Test
    void egfpIsParsed() throws IOException {
        FpbaseClient.Spectrum s = new FpbaseClient(new Recorded("spectrum_18_response.json"), CLOCK).fetchEmission(18);
        assertEquals(18, s.id());
        assertEquals("EGFP", s.name());
        assertEquals("protein", s.category());
        assertEquals("egfp_default", s.slug());
        assertEquals(238, s.wavelengthsNm().length);
        assertEquals(463.0, s.wavelengthsNm()[0]);
        assertEquals(700.0, s.wavelengthsNm()[237]);
        assertEquals(0.0027000000700354576, s.values()[0]);
        assertEquals("https://www.fpbase.org/spectra/?s=18", s.url());
        assertEquals("2026-12-02T14:00:00Z", s.retrievedUtc());
    }

    @Test
    void dapiIsADye() throws IOException {
        FpbaseClient.Spectrum s =
                new FpbaseClient(new Recorded("spectrum_223_response.json"), CLOCK).fetchEmission(223);
        assertEquals("DAPI", s.name());
        assertEquals("dye", s.category());
        assertEquals(384.0, s.wavelengthsNm()[0]);
        assertEquals(0.0, s.values()[0]);
    }

    @Test
    void excitationSpectrumIsRefused() throws IOException {
        IOException e = assertThrows(
                IOException.class,
                () -> new FpbaseClient(new Recorded("spectrum_17_ex_response.json"), CLOCK).fetchEmission(17));
        assertEquals("Spectrum EGFP, ID 17 is not an emission spectrum (FPbase subtype EX).", e.getMessage());
    }

    @Test
    void unknownIdIsReported() throws IOException {
        IOException e = assertThrows(
                IOException.class,
                () -> new FpbaseClient(new Recorded("spectrum_missing_response.json"), CLOCK).fetchEmission(999999999));
        assertEquals("fpbase.org has no spectrum with ID 999999999.", e.getMessage());
    }

    @Test
    void graphqlErrorIsReported() throws IOException {
        IOException e = assertThrows(
                IOException.class,
                () -> new FpbaseClient(new Recorded("graphql_error_response.json"), CLOCK).catalog());
        assertEquals("fpbase.org reported an error: String cannot represent a non string value: EM", e.getMessage());
    }

    @Test
    void transportFailureSurfacesItsReason() {
        FpbaseClient c = new FpbaseClient(
                (uri, body) -> {
                    throw new java.net.UnknownHostException("www.fpbase.org");
                },
                CLOCK);
        IOException e = assertThrows(IOException.class, () -> c.fetchEmission(18));
        assertEquals("No answer from fpbase.org (www.fpbase.org)", e.getMessage());
    }

    @Test
    void nonJsonAnswerIsReported() {
        FpbaseClient c = new FpbaseClient((uri, body) -> "<html>maintenance</html>", CLOCK);
        IOException e = assertThrows(IOException.class, c::catalog);
        assertEquals("fpbase.org sent an answer that is not JSON.", e.getMessage());
    }

    @Test
    void invalidDataIsRefused() {
        FpbaseClient c = new FpbaseClient(
                (uri, body) -> "{\"data\":{\"spectrum\":{\"id\":\"5\",\"category\":\"D\",\"subtype\":\"EM\","
                        + "\"owner\":{\"name\":\"Bad\",\"slug\":\"bad\"},\"data\":[[500,1],[499,2]]}}}",
                CLOCK);
        IOException e = assertThrows(IOException.class, () -> c.fetchEmission(5));
        assertEquals("Spectrum Bad, ID 5 from fpbase.org is not usable: wavelengths do not increase", e.getMessage());
    }

    @Test
    void catalogIsParsed() throws IOException {
        List<FpbaseClient.Entry> cat = new FpbaseClient(new Recorded("catalog_response.json"), CLOCK).catalog();
        assertEquals(8, cat.size());
        assertTrue(cat.contains(new FpbaseClient.Entry(223, "DAPI", "dye", "dapi-default")));
        assertTrue(cat.contains(new FpbaseClient.Entry(205, "Alexa Fluor 488", "dye", "alexa-fluor-488-default")));
        assertTrue(cat.contains(new FpbaseClient.Entry(18, "EGFP", "protein", "egfp_default")));
    }

    @Test
    void searchRanksPrefixThenContains() throws IOException {
        List<FpbaseClient.Entry> cat = new FpbaseClient(new Recorded("catalog_response.json"), CLOCK).catalog();
        List<Integer> egfp = FpbaseClient.search(cat, "  egfp ").stream()
                .map(FpbaseClient.Entry::id)
                .toList();
        assertEquals(List.of(18, 1555, 7298), egfp); // EGFP, mEGFP, PROSS-eGFP
        List<Integer> cherry = FpbaseClient.search(cat, "MCHERRY").stream()
                .map(FpbaseClient.Entry::id)
                .toList();
        assertEquals(List.of(80, 1451), cherry);
        assertEquals(List.of(), FpbaseClient.search(cat, " "));
    }

    @Test
    void searchPutsPrefixBeforeContains() {
        List<FpbaseClient.Entry> cat = List.of(
                new FpbaseClient.Entry(1, "AAlexa", "dye", "a"),
                new FpbaseClient.Entry(2, "Alexa Fluor 568", "dye", "b"),
                new FpbaseClient.Entry(3, "Alexa Fluor 488", "dye", "c"));
        assertArrayEquals(
                new int[] {3, 2, 1},
                FpbaseClient.search(cat, "alexa").stream()
                        .mapToInt(FpbaseClient.Entry::id)
                        .toArray());
    }
}
