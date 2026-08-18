package com.example.geocoder.controller;

import com.example.geocoder.service.MaxMindService;
import com.example.geocoder.service.MaxMindService.IpContext;
import com.example.geocoder.service.PhotonProxyService;
import com.example.geocoder.service.PhotonProxyService.PhotonCall;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
public class GeocoderController {

    private final MaxMindService maxMindService;
    private final PhotonProxyService photonProxyService;
    private final ObjectMapper objectMapper;

    public GeocoderController(MaxMindService maxMindService,
                              PhotonProxyService photonProxyService,
                              ObjectMapper objectMapper) {
        this.maxMindService = maxMindService;
        this.photonProxyService = photonProxyService;
        this.objectMapper = objectMapper;
    }

    /**
     * Photon GeoJSON, biased by the IP's coordinates. With {@code debug=true} the raw GeoJSON is
     * wrapped in a two-step trace: the full IP resolution, then the exact Photon request.
     */
    @GetMapping(value = "/api/v1/address-suggest", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> suggestAddress(
            @RequestParam("q") String query,
            @RequestParam("ip") String ip,
            @RequestParam(value = "debug", defaultValue = "false") boolean debug,
            @RequestParam(value = "sendLatLon", required = false) Boolean sendLatLon,
            @RequestParam(value = "limit", required = false) Integer limit,
            @RequestParam(value = "zoom", required = false) Integer zoom,
            @RequestParam(value = "locationBiasScale", required = false) Double locationBiasScale,
            @RequestParam(value = "sendBbox", required = false) Boolean sendBbox) {
        try {
            long ipStart = System.nanoTime();
            IpContext context = maxMindService.getContext(ip);
            long ipElapsedMs = (System.nanoTime() - ipStart) / 1_000_000;

            PhotonCall call = photonProxyService.searchPhoton(query, context,
                    new PhotonProxyService.PhotonQueryOptions(
                            sendLatLon, limit, zoom, locationBiasScale, sendBbox));
            if (!debug) {
                return ResponseEntity.ok(call.body());
            }

            Map<String, Object> ipStep = new LinkedHashMap<>();
            ipStep.put("input", ip);
            ipStep.put("elapsedMs", ipElapsedMs);
            ipStep.put("biasLat", context.lat());
            ipStep.put("biasLon", context.lon());
            ipStep.put("searchContext", context);
            ipStep.put("resolved", maxMindService.getFullLookup(ip));

            Map<String, Object> photonStep = new LinkedHashMap<>();
            photonStep.put("baseUrl", photonProxyService.getBaseUrl());
            photonStep.put("strategy", call.strategy());
            photonStep.put("attempts", call.attempts());
            photonStep.put("queryExpansion", call.queryExpansion());
            photonStep.put("url", call.url());
            photonStep.put("params", call.params());
            photonStep.put("httpStatus", call.status());
            photonStep.put("elapsedMs", call.elapsedMs());

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("step1_ipResolution", ipStep);
            body.put("step2_photonRequest", photonStep);
            body.put("photonResponse", objectMapper.readTree(call.body()));
            return ResponseEntity.ok(objectMapper.writeValueAsString(body));
        } catch (Exception e) {
            String safe = e.getMessage() == null ? "unknown error" : e.getMessage().replace("\"", "'");
            return ResponseEntity.internalServerError()
                    .body("{\"error\": \"Geocoding lookup failed: " + safe + "\"}");
        }
    }

    /** Debug helper: resolve IP bias metadata without calling Photon. */
    @GetMapping(value = "/api/v1/ip-lookup", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> ipLookup(@RequestParam("ip") String ip) {
        try {
            double[] coords = maxMindService.getLatLonFromIp(ip);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("ip", ip);
            body.put("lat", coords[0]);
            body.put("lon", coords[1]);
            body.put("country", maxMindService.getCountryIsoFromIp(ip));
            body.put("asnOrg", maxMindService.getAsnOrgFromIp(ip));
            return ResponseEntity.ok(body);
        } catch (Exception e) {
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("error", e.getMessage());
            return ResponseEntity.internalServerError().body(err);
        }
    }

    /** Echo client IP for the /dev/test harness (X-Forwarded-For or remote addr). */
    @GetMapping(value = "/api/v1/whoami", produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, String> whoami(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        String ip = (forwarded != null && !forwarded.isBlank())
                ? forwarded.split(",")[0].trim()
                : request.getRemoteAddr();
        Map<String, String> body = new LinkedHashMap<>();
        body.put("ip", ip);
        return body;
    }
}
