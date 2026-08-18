package com.example.geocoder.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@ConfigurationProperties(prefix = "photon")
public class PhotonProperties {

    private String baseUrl = "http://localhost:2322";
    private int limit = 5;
    private int zoom = 14;
    private double locationBiasScale = 0.2;

    /** Layers to search. "street" alone keeps bus stops, parks and hostels out of an address form. */
    private List<String> layers = List.of("street");

    /** Photon's "house" layer also holds POIs, so only add it once the query looks like a house number. */
    private boolean houseLayerWhenNumeric = true;

    /** Restrict results to the country the IP resolves to. */
    private boolean countryFilter = true;

    /**
     * Retry without the bounding box when the bounded search returns fewer than this many results.
     * At 1 only an empty result costs a second round trip; a thin but local list is left alone.
     */
    private int relaxThreshold = 1;

    private Bbox bbox = new Bbox();

    public static class Bbox {
        /** Derive a bounding box from MaxMind's own accuracy radius for the IP. */
        private boolean enabled = true;
        /** MaxMind's radius covers the city centre; multiply it to reach the surrounding area. */
        private double multiplier = 3.0;
        private double minKm = 25.0;
        /** Past this the IP says too little to be worth bounding, so no box is applied at all. */
        private double maxKm = 200.0;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public double getMultiplier() {
            return multiplier;
        }

        public void setMultiplier(double multiplier) {
            this.multiplier = multiplier;
        }

        public double getMinKm() {
            return minKm;
        }

        public void setMinKm(double minKm) {
            this.minKm = minKm;
        }

        public double getMaxKm() {
            return maxKm;
        }

        public void setMaxKm(double maxKm) {
            this.maxKm = maxKm;
        }
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    public int getLimit() {
        return limit;
    }

    public void setLimit(int limit) {
        this.limit = limit;
    }

    public int getZoom() {
        return zoom;
    }

    public void setZoom(int zoom) {
        this.zoom = zoom;
    }

    public double getLocationBiasScale() {
        return locationBiasScale;
    }

    public void setLocationBiasScale(double locationBiasScale) {
        this.locationBiasScale = locationBiasScale;
    }

    public List<String> getLayers() {
        return layers;
    }

    public void setLayers(List<String> layers) {
        this.layers = layers;
    }

    public boolean isHouseLayerWhenNumeric() {
        return houseLayerWhenNumeric;
    }

    public void setHouseLayerWhenNumeric(boolean houseLayerWhenNumeric) {
        this.houseLayerWhenNumeric = houseLayerWhenNumeric;
    }

    public boolean isCountryFilter() {
        return countryFilter;
    }

    public void setCountryFilter(boolean countryFilter) {
        this.countryFilter = countryFilter;
    }

    public int getRelaxThreshold() {
        return relaxThreshold;
    }

    public void setRelaxThreshold(int relaxThreshold) {
        this.relaxThreshold = relaxThreshold;
    }

    public Bbox getBbox() {
        return bbox;
    }

    public void setBbox(Bbox bbox) {
        this.bbox = bbox;
    }
}
