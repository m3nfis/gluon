package com.example.geocoder;

import org.junit.jupiter.params.provider.Arguments;

import java.util.stream.Stream;

/**
 * Shared fixtures for US, CA, ES, RO, JP, KR (Korea — ISO code, not "KO"), AU, CN, NG.
 * IPs were checked against the local GeoLite2 City DB; queries against the planet Photon index.
 */
public final class CountryCases {

    private CountryCases() {
    }

    /** IP → country, with a loose lat/lon box so a GeoLite reassignment still fails loudly. */
    public static Stream<Arguments> ipLookups() {
        return Stream.of(
                // country, ip, minLat, maxLat, minLon, maxLon
                Arguments.of("US", "73.162.140.1", 36.0, 39.0, -124.0, -121.0),
                Arguments.of("CA", "99.239.128.1", 42.0, 45.0, -81.0, -78.0),
                Arguments.of("CA", "24.48.0.1", 44.0, 47.0, -75.0, -72.0),
                Arguments.of("ES", "80.58.61.250", 39.0, 42.0, -5.0, -2.0),
                Arguments.of("ES", "88.26.224.1", 40.0, 43.0, 1.0, 4.0),
                Arguments.of("RO", "5.2.192.45", 45.5, 48.0, 22.5, 25.0),
                Arguments.of("RO", "86.120.136.1", 43.0, 46.0, 25.0, 28.0),
                Arguments.of("JP", "210.196.113.1", 34.5, 37.0, 138.5, 141.0),
                Arguments.of("KR", "210.220.163.82", 36.0, 39.0, 125.5, 128.5),
                Arguments.of("AU", "1.152.0.1", -39.0, -36.0, 144.0, 147.0),
                Arguments.of("CN", "202.96.134.133", 33.0, 37.0, 112.0, 116.0),
                Arguments.of("NG", "41.58.80.1", 5.0, 8.0, 2.0, 5.0)
        );
    }

    /**
     * IP-biased street queries. {@code nameNeedles} are alternatives: a hit matches if the
     * Photon {@code name} contains any of them (case-insensitive, Unicode).
     */
    public static Stream<Arguments> addressSuggest() {
        return Stream.of(
                Arguments.of("US", "73.162.140.1", "market st", new String[]{"Market Street"}),
                Arguments.of("US", "73.162.140.1", "market", new String[]{"Market Street"}),
                Arguments.of("CA", "99.239.128.1", "yonge", new String[]{"Yonge"}),
                Arguments.of("CA", "24.48.0.1", "sainte-catherine", new String[]{"Sainte-Catherine"}),
                Arguments.of("ES", "80.58.61.250", "gran via", new String[]{"Gran Vía", "Gran Via"}),
                Arguments.of("ES", "88.26.224.1", "pg gracia", new String[]{"Passeig de Gràcia", "Passeig de Gracia"}),
                Arguments.of("RO", "5.2.192.45", "bd eroilor", new String[]{"Bulevardul Eroilor"}),
                Arguments.of("RO", "86.120.136.1", "calea victoriei", new String[]{"Calea Victoriei"}),
                Arguments.of("JP", "210.196.113.1", "ginza", new String[]{"銀座", "Ginza"}),
                Arguments.of("JP", "210.196.113.1", "takeshita", new String[]{"竹下", "Takeshita"}),
                Arguments.of("KR", "210.220.163.82", "gangnam", new String[]{"강남", "Gangnam"}),
                Arguments.of("KR", "210.220.163.82", "teheran", new String[]{"테헤란", "Teheran"}),
                Arguments.of("AU", "1.152.0.1", "collins st", new String[]{"Collins Street"}),
                Arguments.of("AU", "203.2.218.1", "george st", new String[]{"George Street"}),
                Arguments.of("CN", "202.96.134.133", "wangfujing", new String[]{"王府井", "Wangfujing"}),
                Arguments.of("CN", "223.5.5.5", "nanjing", new String[]{"南京", "Nanjing"}),
                Arguments.of("NG", "41.58.80.1", "awolowo", new String[]{"Awolowo"}),
                Arguments.of("NG", "41.58.80.1", "broad street", new String[]{"Broad Street"})
        );
    }
}
