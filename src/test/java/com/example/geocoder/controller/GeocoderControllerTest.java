package com.example.geocoder.controller;

import com.example.geocoder.service.MaxMindService;
import com.example.geocoder.service.MaxMindService.IpContext;
import com.example.geocoder.service.PhotonProxyService;
import com.example.geocoder.service.PhotonProxyService.PhotonCall;
import com.example.geocoder.service.PhotonProxyService.PhotonQueryOptions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = GeocoderController.class)
class GeocoderControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private MaxMindService maxMindService;

    @MockBean
    private PhotonProxyService photonProxyService;

    private static final String GEOJSON = "{\"type\":\"FeatureCollection\",\"features\":[]}";

    private static final IpContext CONTEXT =
            new IpContext("8.8.8.8", 37.75, -97.82, 100, "US", "Wichita");

    private static PhotonCall photonCall() {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("q", "Main");
        params.put("lat", 37.75);
        params.put("lon", -97.82);
        params.put("limit", 5);
        return new PhotonCall("http://photon:2322/api/?q=Main&lat=37.75&lon=-97.82&limit=5",
                params, 200, GEOJSON, 12L, "ip-bounded", 1, null);
    }

    @Test
    void addressSuggestForwardsPhotonQueryToggles() throws Exception {
        when(maxMindService.getContext("8.8.8.8")).thenReturn(CONTEXT);
        when(photonProxyService.searchPhoton(eq("medias"), any(IpContext.class), any()))
                .thenReturn(photonCall());

        mockMvc.perform(get("/api/v1/address-suggest")
                        .param("q", "medias")
                        .param("ip", "8.8.8.8")
                        .param("sendLatLon", "false")
                        .param("sendBbox", "false")
                        .param("limit", "100")
                        .param("zoom", "10")
                        .param("locationBiasScale", "0"))
                .andExpect(status().isOk());

        ArgumentCaptor<PhotonQueryOptions> captor = ArgumentCaptor.forClass(PhotonQueryOptions.class);
        verify(photonProxyService).searchPhoton(eq("medias"), any(IpContext.class), captor.capture());
        PhotonQueryOptions opts = captor.getValue();
        assertEquals(Boolean.FALSE, opts.sendLatLon());
        assertEquals(Boolean.FALSE, opts.sendBbox());
        assertEquals(100, opts.limit());
        assertEquals(10, opts.zoom());
        assertEquals(0.0, opts.locationBiasScale());
    }

    @Test
    void addressSuggestReturnsPhotonPayload() throws Exception {
        when(maxMindService.getContext("8.8.8.8")).thenReturn(CONTEXT);
        when(photonProxyService.searchPhoton(eq("Main"), any(IpContext.class), any()))
                .thenReturn(photonCall());

        mockMvc.perform(get("/api/v1/address-suggest")
                        .param("q", "Main")
                        .param("ip", "8.8.8.8")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(content().json(GEOJSON));
    }

    @Test
    void debugModeWrapsBothStepsAroundPhotonResponse() throws Exception {
        Map<String, Object> resolved = new LinkedHashMap<>();
        resolved.put("ip", "8.8.8.8");
        when(maxMindService.getContext("8.8.8.8")).thenReturn(CONTEXT);
        when(maxMindService.getFullLookup("8.8.8.8")).thenReturn(resolved);
        when(photonProxyService.searchPhoton(eq("Main"), any(IpContext.class), any()))
                .thenReturn(photonCall());
        when(photonProxyService.getBaseUrl()).thenReturn("http://photon:2322");

        mockMvc.perform(get("/api/v1/address-suggest")
                        .param("q", "Main")
                        .param("ip", "8.8.8.8")
                        .param("debug", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.step1_ipResolution.input").value("8.8.8.8"))
                .andExpect(jsonPath("$.step1_ipResolution.biasLat").value(37.75))
                .andExpect(jsonPath("$.step1_ipResolution.resolved.ip").value("8.8.8.8"))
                .andExpect(jsonPath("$.step1_ipResolution.searchContext.countryIso").value("US"))
                .andExpect(jsonPath("$.step1_ipResolution.searchContext.accuracyRadiusKm").value(100))
                .andExpect(jsonPath("$.step2_photonRequest.strategy").value("ip-bounded"))
                .andExpect(jsonPath("$.step2_photonRequest.url")
                        .value("http://photon:2322/api/?q=Main&lat=37.75&lon=-97.82&limit=5"))
                .andExpect(jsonPath("$.step2_photonRequest.params.limit").value(5))
                .andExpect(jsonPath("$.step2_photonRequest.httpStatus").value(200))
                .andExpect(jsonPath("$.photonResponse.type").value("FeatureCollection"));
    }

    @Test
    void ipLookupReturnsBiasMetadata() throws Exception {
        when(maxMindService.getLatLonFromIp("8.8.8.8")).thenReturn(new double[]{37.75, -97.82});
        when(maxMindService.getCountryIsoFromIp("8.8.8.8")).thenReturn("US");
        when(maxMindService.getAsnOrgFromIp("8.8.8.8")).thenReturn("GOOGLE");

        mockMvc.perform(get("/api/v1/ip-lookup").param("ip", "8.8.8.8"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ip").value("8.8.8.8"))
                .andExpect(jsonPath("$.lat").value(37.75))
                .andExpect(jsonPath("$.lon").value(-97.82))
                .andExpect(jsonPath("$.country").value("US"))
                .andExpect(jsonPath("$.asnOrg").value("GOOGLE"));
    }

    @Test
    void addressSuggestReturns500OnFailure() throws Exception {
        when(maxMindService.getContext(anyString())).thenThrow(new IllegalStateException("boom"));

        mockMvc.perform(get("/api/v1/address-suggest")
                        .param("q", "x")
                        .param("ip", "1.1.1.1"))
                .andExpect(status().isInternalServerError())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Geocoding lookup failed")));
    }

    @Test
    void whoamiEchoesForwardedIp() throws Exception {
        mockMvc.perform(get("/api/v1/whoami").header("X-Forwarded-For", "203.0.113.9, 10.0.0.1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ip").value("203.0.113.9"));
    }
}
