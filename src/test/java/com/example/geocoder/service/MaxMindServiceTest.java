package com.example.geocoder.service;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MaxMindServiceTest {

    private static MaxMindService service;

    @BeforeAll
    static void setUp() throws Exception {
        service = new MaxMindService();
    }

    @Test
    void googleDnsResolvesToUsCoords() throws Exception {
        double[] coords = service.getLatLonFromIp("8.8.8.8");
        assertEquals(2, coords.length);
        assertTrue(coords[0] >= -90 && coords[0] <= 90, "lat in range");
        assertTrue(coords[1] >= -180 && coords[1] <= 180, "lon in range");
    }

    @Test
    void googleDnsCountryIsUs() throws Exception {
        String iso = service.getCountryIsoFromIp("8.8.8.8");
        assertEquals("US", iso);
    }

    @Test
    void googleDnsHasAsnOrg() throws Exception {
        String asn = service.getAsnOrgFromIp("8.8.8.8");
        assertNotNull(asn);
        assertTrue(asn.toLowerCase().contains("google"));
    }
}
