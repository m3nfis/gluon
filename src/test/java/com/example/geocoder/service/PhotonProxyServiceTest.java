package com.example.geocoder.service;

import com.example.geocoder.config.PhotonProperties;
import com.example.geocoder.service.MaxMindService.IpContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PhotonProxyServiceTest {

    private static final IpContext CLUJ =
            new IpContext("5.2.192.45", 46.7656, 23.5945, 5, "RO", "Cluj-Napoca");

    private PhotonProxyService service(PhotonProperties props) {
        ObjectMapper objectMapper = new ObjectMapper();
        return new PhotonProxyService(props, objectMapper, new StreetTypeExpander(objectMapper, true));
    }

    private PhotonProxyService service() {
        return service(new PhotonProperties());
    }

    @Test
    void streetLayerOnlyUntilTheQueryHasAHouseNumber() {
        assertEquals(List.of("street"), service().layersFor("bulevardul eroilor"));
        assertEquals(List.of("street", "house"), service().layersFor("bulevardul eroilor 5"));
    }

    @Test
    void bboxIsSizedFromTheAccuracyRadiusAndFloored() {
        // 5 km radius x3 is below the 25 km floor, so the floor applies: ~0.225 deg of latitude.
        String bbox = service().bboxFor(CLUJ);

        String[] parts = bbox.split(",");
        assertEquals(4, parts.length);
        assertEquals(46.5404, Double.parseDouble(parts[1]), 0.001);
        assertEquals(46.9908, Double.parseDouble(parts[3]), 0.001);
    }

    @Test
    void vagueIpGetsNoBoxRatherThanAClampedOne() {
        // A datacentre IP resolving to a country centroid: 1000 km x3 is past the 200 km ceiling,
        // so bounding it would exclude wherever the user actually is.
        IpContext vague = new IpContext("8.8.8.8", 37.751, -97.822, 1000, "US", null);
        assertNull(service().bboxFor(vague));

        Map<String, Object> params = service().buildParams("main street", vague, true);
        assertFalse(params.containsKey("bbox"));
        assertEquals("US", params.get("countrycode"));
    }

    @Test
    void bboxIsSkippedWhenDisabledOrRadiusUnknown() {
        PhotonProperties off = new PhotonProperties();
        off.getBbox().setEnabled(false);
        assertNull(service(off).bboxFor(CLUJ));

        IpContext noRadius = new IpContext("1.1.1.1", 1.0, 2.0, null, "RO", null);
        assertNull(service().bboxFor(noRadius));
    }

    @Test
    void queryCarriesBiasCountryAndLayerContext() {
        Map<String, Object> params = service().buildParams("eroilor", CLUJ, true);

        assertEquals("eroilor", params.get("q"));
        assertEquals(46.7656, params.get("lat"));
        assertEquals(14, params.get("zoom"));
        assertEquals(0.2, params.get("location_bias_scale"));
        assertEquals(List.of("street"), params.get("layer"));
        assertEquals("RO", params.get("countrycode"));
        assertTrue(params.containsKey("bbox"));
    }

    @Test
    void latLonCanBeOmittedFromThePhotonQuery() {
        var opt = new PhotonProxyService.PhotonQueryOptions(false, 5, 14, 0.2, true);
        Map<String, Object> params = service().buildParams("eroilor", CLUJ, true, opt);

        assertFalse(params.containsKey("lat"));
        assertFalse(params.containsKey("lon"));
        assertFalse(params.containsKey("zoom"));
        assertFalse(params.containsKey("location_bias_scale"));
        assertEquals(5, params.get("limit"));
        assertTrue(params.containsKey("bbox"));
    }

    @Test
    void zeroBiasScaleIsDroppedAndLimitIsClamped() {
        var opt = new PhotonProxyService.PhotonQueryOptions(true, 250, 14, 0.0, true);
        Map<String, Object> params = service().buildParams("eroilor", CLUJ, true, opt);

        assertEquals(100, params.get("limit"));
        assertFalse(params.containsKey("location_bias_scale"));
        assertEquals(46.7656, params.get("lat"));
    }

    @Test
    void bboxToggleDropsTheBoxEvenWhenTheIpIsLocal() {
        var opt = new PhotonProxyService.PhotonQueryOptions(true, 5, 14, 0.2, false);
        Map<String, Object> params = service().buildParams("eroilor", CLUJ, true, opt);

        assertFalse(params.containsKey("bbox"));
        assertEquals(46.7656, params.get("lat"));
    }

    @Test
    void relaxedQueryDropsOnlyTheBoundingBox() {
        Map<String, Object> params = service().buildParams("eroilor", CLUJ, false);

        assertFalse(params.containsKey("bbox"));
        assertEquals("RO", params.get("countrycode"));
        assertEquals(List.of("street"), params.get("layer"));
    }

    @Test
    void countryFilterCanBeTurnedOff() {
        PhotonProperties props = new PhotonProperties();
        props.setCountryFilter(false);

        assertFalse(service(props).buildParams("eroilor", CLUJ, false).containsKey("countrycode"));
    }

    @Test
    void emptyBoundedResultIsRetriedWithoutTheBoundingBox() throws Exception {
        List<String> seen = new ArrayList<>();
        try (FakePhoton photon = FakePhoton.start(seen, uri -> uri.contains("bbox=") ? 0 : 2)) {
            PhotonProperties props = new PhotonProperties();
            props.setBaseUrl(photon.baseUrl());

            var call = service(props).searchPhoton("calea victoriei", CLUJ);

            assertEquals(2, call.attempts());
            assertTrue(call.strategy().startsWith("relaxed"), call.strategy());
            assertEquals(2, seen.size());
            assertTrue(seen.get(0).contains("bbox="));
            assertFalse(seen.get(1).contains("bbox="));
        }
    }

    @Test
    void boundedResultWithHitsCostsASingleCall() throws Exception {
        List<String> seen = new ArrayList<>();
        try (FakePhoton photon = FakePhoton.start(seen, uri -> 3)) {
            PhotonProperties props = new PhotonProperties();
            props.setBaseUrl(photon.baseUrl());

            var call = service(props).searchPhoton("eroilor", CLUJ);

            assertEquals(1, call.attempts());
            assertEquals("ip-bounded", call.strategy());
            assertEquals(1, seen.size());
        }
    }

    /** Minimal stand-in for Photon that reports a caller-chosen number of features. */
    private static final class FakePhoton implements AutoCloseable {
        private final HttpServer server;

        private FakePhoton(HttpServer server) {
            this.server = server;
        }

        static FakePhoton start(List<String> seen, ToIntFunction<String> featureCount) throws IOException {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/", exchange -> {
                String query = exchange.getRequestURI().toString();
                seen.add(query);
                String features = IntStream.range(0, featureCount.applyAsInt(query))
                        .mapToObj(i -> "{\"properties\":{\"name\":\"street " + i + "\"}}")
                        .collect(Collectors.joining(","));
                byte[] body = ("{\"type\":\"FeatureCollection\",\"features\":[" + features + "]}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.start();
            return new FakePhoton(server);
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    @Test
    void repeatedLayerParamsAreExpandedInTheUrl() {
        String url = service().buildUrl(service().buildParams("eroilor 5", CLUJ, false));

        assertTrue(url.startsWith("http://localhost:2322/api/?"), url);
        assertTrue(url.contains("layer=street&layer=house"), url);
        assertTrue(url.contains("q=eroilor+5"), url);
        assertTrue(url.contains("countrycode=RO"), url);
    }
}
