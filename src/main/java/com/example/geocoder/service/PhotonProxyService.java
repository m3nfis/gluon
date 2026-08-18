package com.example.geocoder.service;

import com.example.geocoder.config.PhotonProperties;
import com.example.geocoder.service.MaxMindService.IpContext;
import com.example.geocoder.service.StreetTypeExpander.Expansion;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Turns an IP lookup into a Photon query. The IP supplies more than a focus point: its country
 * narrows the search and MaxMind's accuracy radius sizes a bounding box around the likely area.
 * Because a bounding box is a hard filter, a search that comes back thin is retried without it.
 */
@Service
public class PhotonProxyService {

    private static final Pattern HAS_DIGIT = Pattern.compile("\\d");
    private static final double KM_PER_DEGREE_LAT = 111.0;

    /** One outgoing Photon call plus its response, so /dev/test can show exactly what was sent. */
    public record PhotonCall(String url, Map<String, Object> params, int status, String body,
                             long elapsedMs, String strategy, int attempts, String queryExpansion) {
    }

    /**
     * Per-request overrides from the /dev/test panel. {@code null} fields keep the service defaults.
     * {@code locationBiasScale} of 0 means omit the parameter. {@code sendLatLon}/{@code sendBbox}
     * false drop those fields from the Photon query entirely.
     */
    public record PhotonQueryOptions(Boolean sendLatLon, Integer limit, Integer zoom,
                                     Double locationBiasScale, Boolean sendBbox) {
        public static PhotonQueryOptions defaults() {
            return new PhotonQueryOptions(null, null, null, null, null);
        }
    }

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private final PhotonProperties props;
    private final ObjectMapper objectMapper;
    private final StreetTypeExpander expander;

    public PhotonProxyService(PhotonProperties props, ObjectMapper objectMapper, StreetTypeExpander expander) {
        this.props = props;
        this.objectMapper = objectMapper;
        this.expander = expander;
    }

    public String getBaseUrl() {
        return props.getBaseUrl();
    }

    List<String> layersFor(String query) {
        List<String> layers = new ArrayList<>(props.getLayers());
        if (props.isHouseLayerWhenNumeric() && HAS_DIGIT.matcher(query).find() && !layers.contains("house")) {
            layers.add("house");
        }
        return layers;
    }

    /**
     * minLon,minLat,maxLon,maxLat around the IP, sized from MaxMind's accuracy radius.
     * Returns null when the IP is too vague to bound — a datacentre IP can resolve to a country
     * centroid with a 1000 km radius, and clamping that to a small box would rule out the very
     * city the user is in.
     */
    String bboxFor(IpContext ctx) {
        return bboxFor(ctx, props.getBbox().isEnabled());
    }

    String bboxFor(IpContext ctx, boolean sendBbox) {
        if (!sendBbox || ctx.accuracyRadiusKm() == null) {
            return null;
        }
        double km = ctx.accuracyRadiusKm() * props.getBbox().getMultiplier();
        if (km > props.getBbox().getMaxKm()) {
            return null;
        }
        km = Math.max(km, props.getBbox().getMinKm());
        double dLat = km / KM_PER_DEGREE_LAT;
        double dLon = km / (KM_PER_DEGREE_LAT * Math.max(Math.cos(Math.toRadians(ctx.lat())), 0.01));
        return String.format("%.5f,%.5f,%.5f,%.5f",
                ctx.lon() - dLon, ctx.lat() - dLat, ctx.lon() + dLon, ctx.lat() + dLat);
    }

    Map<String, Object> buildParams(String query, IpContext ctx, boolean withBbox) {
        return buildParams(query, ctx, withBbox, PhotonQueryOptions.defaults());
    }

    Map<String, Object> buildParams(String query, IpContext ctx, boolean withBbox,
                                    PhotonQueryOptions options) {
        PhotonQueryOptions opt = options == null ? PhotonQueryOptions.defaults() : options;
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("q", query);
        boolean sendLatLon = opt.sendLatLon() == null || opt.sendLatLon();
        if (sendLatLon) {
            params.put("lat", ctx.lat());
            params.put("lon", ctx.lon());
        }
        int limit = opt.limit() != null ? opt.limit() : props.getLimit();
        params.put("limit", Math.max(0, Math.min(100, limit)));
        if (sendLatLon) {
            int zoom = opt.zoom() != null ? opt.zoom() : props.getZoom();
            params.put("zoom", Math.max(0, Math.min(18, zoom)));
            double bias = opt.locationBiasScale() != null
                    ? opt.locationBiasScale()
                    : props.getLocationBiasScale();
            if (bias > 0) {
                params.put("location_bias_scale", bias);
            }
        }
        params.put("layer", layersFor(query));
        if (props.isCountryFilter() && ctx.countryIso() != null) {
            params.put("countrycode", ctx.countryIso());
        }
        if (withBbox) {
            boolean sendBbox = opt.sendBbox() != null ? opt.sendBbox() : props.getBbox().isEnabled();
            String bbox = bboxFor(ctx, sendBbox);
            if (bbox != null) {
                params.put("bbox", bbox);
            }
        }
        return params;
    }

    String buildUrl(Map<String, Object> params) {
        StringBuilder url = new StringBuilder(props.getBaseUrl()).append("/api/?");
        boolean first = true;
        for (Map.Entry<String, Object> e : params.entrySet()) {
            List<?> values = e.getValue() instanceof List<?> list ? list : List.of(e.getValue());
            for (Object value : values) {
                if (!first) {
                    url.append('&');
                }
                first = false;
                url.append(e.getKey()).append('=')
                   .append(URLEncoder.encode(String.valueOf(value), StandardCharsets.UTF_8));
            }
        }
        return url.toString();
    }

    /**
     * Widens the search one step at a time and stops as soon as a step finds something:
     * inside the IP's bounding box, then anywhere in the country, then — if the query was
     * rewritten — with the user's original wording, in case the expansion was the problem.
     */
    public PhotonCall searchPhoton(String query, IpContext ctx) throws Exception {
        return searchPhoton(query, ctx, PhotonQueryOptions.defaults());
    }

    public PhotonCall searchPhoton(String query, IpContext ctx, PhotonQueryOptions options) throws Exception {
        PhotonQueryOptions opt = options == null ? PhotonQueryOptions.defaults() : options;
        Expansion expansion = expander.expand(query, ctx.countryIso());
        boolean allowBbox = opt.sendBbox() == null ? props.getBbox().isEnabled() : opt.sendBbox();
        Map<String, Object> params = buildParams(expansion.query(), ctx, allowBbox, opt);
        boolean hadBbox = params.containsKey("bbox");

        int attempts = 1;
        PhotonCall call = execute(params, hadBbox ? "ip-bounded" : "ip-biased", attempts, expansion.note());
        if (isEnough(call)) {
            return call;
        }

        if (hadBbox) {
            call = execute(buildParams(expansion.query(), ctx, false, opt),
                    "relaxed (bounding box dropped, too few local matches)", ++attempts, expansion.note());
            if (isEnough(call)) {
                return call;
            }
        }

        if (expansion.changed()) {
            return execute(buildParams(expansion.original(), ctx, false, opt),
                    "original wording (expanded query found nothing)", ++attempts, expansion.note());
        }
        return call;
    }

    private boolean isEnough(PhotonCall call) {
        return featureCount(call.body()) >= props.getRelaxThreshold();
    }

    private PhotonCall execute(Map<String, Object> params, String strategy, int attempts, String expansion)
            throws Exception {
        String url = buildUrl(params);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();

        long start = System.nanoTime();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        if (response.statusCode() >= 400) {
            throw new IllegalStateException("Photon returned HTTP " + response.statusCode());
        }
        return new PhotonCall(url, params, response.statusCode(), response.body(), elapsedMs,
                strategy, attempts, expansion);
    }

    private int featureCount(String body) {
        try {
            JsonNode features = objectMapper.readTree(body).path("features");
            return features.isArray() ? features.size() : 0;
        } catch (Exception e) {
            return 0;
        }
    }
}
