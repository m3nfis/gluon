package com.example.geocoder.controller;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.text.Normalizer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Hits the real local Photon (planet index) through the API. Skips when nothing is
 * listening on :2322 so {@code mvn test} still works on a machine without the dump.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("dev")
class AddressSuggestCountryTest {

    @Autowired
    private TestRestTemplate rest;

    @BeforeAll
    static void requirePhoton() {
        assumeTrue(photonIsUp(), "Photon is not listening on http://127.0.0.1:2322 — start ./scripts/run-photon.sh");
    }

    @ParameterizedTest(name = "{0} ip={1} q={2}")
    @MethodSource("com.example.geocoder.CountryCases#addressSuggest")
    void suggestStaysInsideTheIpCountryAndHitsTheStreet(String country, String ip, String query,
                                                        String[] nameNeedles) {
        ResponseEntity<JsonNode> response = rest.getForEntity(
                "/api/v1/address-suggest?q={q}&ip={ip}&debug=true",
                JsonNode.class, query, ip);

        assertEquals(HttpStatus.OK, response.getStatusCode(), () -> String.valueOf(response.getBody()));
        JsonNode body = response.getBody();
        assertFalse(body == null || body.has("error"), () -> String.valueOf(body));

        assertEquals(country, body.path("step1_ipResolution").path("searchContext").path("countryIso").asText());
        assertEquals(country, body.path("step2_photonRequest").path("params").path("countrycode").asText());

        JsonNode features = body.path("photonResponse").path("features");
        assertTrue(features.isArray() && features.size() > 0,
                () -> country + " q=" + query + " returned no features: " + body.path("step2_photonRequest"));

        List<String> names = new ArrayList<>();
        for (JsonNode feature : features) {
            JsonNode props = feature.path("properties");
            assertEquals(country.toLowerCase(Locale.ROOT),
                    props.path("countrycode").asText().toLowerCase(Locale.ROOT),
                    () -> "foreign hit for " + country + " q=" + query + ": " + props.path("name").asText());
            names.add(props.path("name").asText(""));
        }

        boolean matched = names.stream().anyMatch(name -> containsAny(name, nameNeedles));
        assertTrue(matched,
                () -> country + " q=" + query + " expected one of " + String.join("|", nameNeedles)
                        + " but got " + names);
    }

    private static boolean photonIsUp() {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:2322/api/?q=test&limit=1"))
                    .timeout(Duration.ofSeconds(3))
                    .GET()
                    .build();
            HttpResponse<Void> response = HttpClient.newHttpClient()
                    .send(request, HttpResponse.BodyHandlers.discarding());
            return response.statusCode() >= 200 && response.statusCode() < 500;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean containsAny(String haystack, String[] needles) {
        String normalized = fold(haystack);
        for (String needle : needles) {
            if (normalized.contains(fold(needle))) {
                return true;
            }
        }
        return false;
    }

    private static String fold(String value) {
        return Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT);
    }
}
