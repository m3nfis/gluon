package com.example.geocoder.service;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MaxMindCountryCoverageTest {

    private static MaxMindService service;

    @BeforeAll
    static void setUp() throws Exception {
        service = new MaxMindService();
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("com.example.geocoder.CountryCases#ipLookups")
    void ipResolvesToTheExpectedCountryAndRegion(String country, String ip,
                                                 double minLat, double maxLat,
                                                 double minLon, double maxLon) throws Exception {
        MaxMindService.IpContext ctx = service.getContext(ip);

        assertEquals(country, ctx.countryIso(), () -> "country for " + ip);
        assertEquals(country, service.getCountryIsoFromIp(ip));
        assertTrue(ctx.lat() >= minLat && ctx.lat() <= maxLat,
                () -> country + " lat " + ctx.lat() + " outside " + minLat + ".." + maxLat);
        assertTrue(ctx.lon() >= minLon && ctx.lon() <= maxLon,
                () -> country + " lon " + ctx.lon() + " outside " + minLon + ".." + maxLon);
    }
}
