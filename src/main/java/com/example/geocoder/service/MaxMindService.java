package com.example.geocoder.service;

import com.maxmind.geoip2.DatabaseReader;
import com.maxmind.geoip2.model.AsnResponse;
import com.maxmind.geoip2.model.CityResponse;
import com.maxmind.geoip2.model.CountryResponse;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class MaxMindService {

    /**
     * The subset of the IP lookup that is useful as search context: where to bias, how far
     * MaxMind thinks that guess reaches, and which country to stay inside.
     */
    public record IpContext(String ip, double lat, double lon, Integer accuracyRadiusKm,
                            String countryIso, String cityName) {
    }

    private static final String KEY_DATABASE = "database";
    private static final String KEY_AVAILABLE = "available";
    private static final String KEY_ERROR = "error";

    private final DatabaseReader cityReader;
    private final DatabaseReader countryReader;
    private final DatabaseReader asnReader;

    public MaxMindService() throws Exception {
        this.cityReader = buildReader("GeoLite2-City.mmdb");
        this.countryReader = tryBuildReader("GeoLite2-Country.mmdb");
        this.asnReader = tryBuildReader("GeoLite2-ASN.mmdb");
    }

    private DatabaseReader buildReader(String resourceName) throws Exception {
        InputStream dbStream = getClass().getClassLoader().getResourceAsStream(resourceName);
        if (dbStream == null) {
            throw new IllegalStateException(resourceName + " not found in resources! "
                    + "Run scripts/update-geolite-db.sh (P3TERX/GeoLite.mmdb mirror).");
        }
        return new DatabaseReader.Builder(dbStream).build();
    }

    private DatabaseReader tryBuildReader(String resourceName) {
        try {
            InputStream dbStream = getClass().getClassLoader().getResourceAsStream(resourceName);
            if (dbStream == null) {
                return null;
            }
            return new DatabaseReader.Builder(dbStream).build();
        } catch (Exception e) {
            return null;
        }
    }

    public double[] getLatLonFromIp(String ipAddress) throws Exception {
        InetAddress ip = InetAddress.getByName(ipAddress);
        CityResponse response = cityReader.city(ip);
        Double lat = response.getLocation().getLatitude();
        Double lon = response.getLocation().getLongitude();
        if (lat == null || lon == null) {
            throw new IllegalStateException("No coordinates for IP: " + ipAddress);
        }
        return new double[]{lat, lon};
    }

    public String getCountryIsoFromIp(String ipAddress) throws Exception {
        if (countryReader == null) {
            return null;
        }
        InetAddress ip = InetAddress.getByName(ipAddress);
        CountryResponse response = countryReader.country(ip);
        return response.getCountry().getIsoCode();
    }

    public String getAsnOrgFromIp(String ipAddress) throws Exception {
        if (asnReader == null) {
            return null;
        }
        InetAddress ip = InetAddress.getByName(ipAddress);
        AsnResponse response = asnReader.asn(ip);
        return response.getAutonomousSystemOrganization();
    }

    public IpContext getContext(String ipAddress) throws Exception {
        InetAddress ip = InetAddress.getByName(ipAddress);
        CityResponse response = cityReader.city(ip);
        Double lat = response.getLocation().getLatitude();
        Double lon = response.getLocation().getLongitude();
        if (lat == null || lon == null) {
            throw new IllegalStateException("No coordinates for IP: " + ipAddress);
        }
        String countryIso = response.getCountry().getIsoCode();
        if (countryIso == null) {
            countryIso = getCountryIsoFromIp(ipAddress);
        }
        return new IpContext(ipAddress, lat, lon,
                response.getLocation().getAccuracyRadius(),
                countryIso,
                response.getCity().getName());
    }

    /**
     * Everything the local .mmdb files know about an IP, for the /dev/test debug panel.
     * Optional databases and absent fields are reported instead of throwing, so a partial
     * answer is still inspectable.
     */
    public Map<String, Object> getFullLookup(String ipAddress) throws Exception {
        InetAddress ip = InetAddress.getByName(ipAddress);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ip", ipAddress);
        out.put("resolvedAddress", ip.getHostAddress());
        out.put("city", cityDetails(ip));
        out.put("country", countryDetails(ip));
        out.put("asn", asnDetails(ip));
        return out;
    }

    private Map<String, Object> cityDetails(InetAddress ip) {
        Map<String, Object> city = new LinkedHashMap<>();
        city.put(KEY_DATABASE, "GeoLite2-City.mmdb");
        try {
            CityResponse r = cityReader.city(ip);

            Map<String, Object> location = new LinkedHashMap<>();
            location.put("latitude", r.getLocation().getLatitude());
            location.put("longitude", r.getLocation().getLongitude());
            location.put("accuracyRadiusKm", r.getLocation().getAccuracyRadius());
            location.put("timeZone", r.getLocation().getTimeZone());
            city.put("location", location);

            city.put("cityName", r.getCity().getName());
            city.put("postalCode", r.getPostal().getCode());
            city.put("countryIso", r.getCountry().getIsoCode());
            city.put("countryName", r.getCountry().getName());
            city.put("continent", r.getContinent().getName());
            city.put("registeredCountryIso", r.getRegisteredCountry().getIsoCode());
            city.put("network", String.valueOf(r.getTraits().getNetwork()));

            List<Map<String, Object>> subdivisions = new ArrayList<>();
            r.getSubdivisions().forEach(s -> {
                Map<String, Object> sub = new LinkedHashMap<>();
                sub.put("isoCode", s.getIsoCode());
                sub.put("name", s.getName());
                subdivisions.add(sub);
            });
            city.put("subdivisions", subdivisions);
        } catch (Exception e) {
            city.put(KEY_ERROR, e.getMessage());
        }
        return city;
    }

    private Map<String, Object> countryDetails(InetAddress ip) {
        Map<String, Object> country = new LinkedHashMap<>();
        country.put(KEY_DATABASE, "GeoLite2-Country.mmdb");
        if (countryReader == null) {
            country.put(KEY_AVAILABLE, false);
            return country;
        }
        country.put(KEY_AVAILABLE, true);
        try {
            CountryResponse r = countryReader.country(ip);
            country.put("isoCode", r.getCountry().getIsoCode());
            country.put("name", r.getCountry().getName());
            country.put("continent", r.getContinent().getName());
            country.put("isInEuropeanUnion", r.getCountry().isInEuropeanUnion());
        } catch (Exception e) {
            country.put(KEY_ERROR, e.getMessage());
        }
        return country;
    }

    private Map<String, Object> asnDetails(InetAddress ip) {
        Map<String, Object> asn = new LinkedHashMap<>();
        asn.put(KEY_DATABASE, "GeoLite2-ASN.mmdb");
        if (asnReader == null) {
            asn.put(KEY_AVAILABLE, false);
            return asn;
        }
        asn.put(KEY_AVAILABLE, true);
        try {
            AsnResponse r = asnReader.asn(ip);
            asn.put("number", r.getAutonomousSystemNumber());
            asn.put("organization", r.getAutonomousSystemOrganization());
            asn.put("network", String.valueOf(r.getNetwork()));
        } catch (Exception e) {
            asn.put(KEY_ERROR, e.getMessage());
        }
        return asn;
    }

    @PreDestroy
    public void close() throws Exception {
        cityReader.close();
        if (countryReader != null) {
            countryReader.close();
        }
        if (asnReader != null) {
            asnReader.close();
        }
    }
}
