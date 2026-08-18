# Architecture

Setup, data refresh, and Docker: **[README.md](README.md)**. This file is why the API searches the way it does.

## What it is

Spring Boot facade (`geolocation-service`):

1. Resolve the client IP with local MaxMind GeoLite2 (City / Country / ASN).
2. Expand street-type abbreviations using that IP’s country.
3. Query a **self-hosted worldwide Photon** instance (never `photon.komoot.io`).
4. Return Photon GeoJSON (or a debug wrapper).

```mermaid
flowchart LR
  client[Client] --> api["Gluon :8080"]
  api --> mmdb["GeoLite2 .mmdb"]
  api --> expand[StreetTypeExpander]
  expand --> photon["Photon :2322"]
  photon --> os["Embedded OpenSearch\nplanet photon_data"]
```

## Stack

| Piece | Choice |
|-------|--------|
| API | Java 17, Spring Boot 3.3, `com.maxmind.geoip2` |
| Photon | Official 1.x JAR (Java 21+), schema **1.0**, embedded OpenSearch |
| Index | GraphHopper planet dump `photon-db-planet-1.0-latest.tar.bz2` (~62 GB compressed, ~90–95 GB live) |
| GeoLite | [P3TERX/GeoLite.mmdb](https://github.com/P3TERX/GeoLite.mmdb) via `scripts/update-geolite-db.sh` (gitignored) |
| Street table | Committed `street-abbreviations.json` from libpostal dictionaries |
| Source | GitHub [m3nfis/gluon](https://github.com/m3nfis/gluon) |
| Docker | `Dockerfile` (API; GeoLite at image build) + `Dockerfile.photon` (JAR only). Compose bind-mounts host `./photon-data` |

Photon `-data-dir` is the **parent** of `photon_data/` (`./photon-data` in this repo). Photon uses OpenSearch, not Elasticsearch.

## HTTP

| Endpoint | Behaviour |
|----------|-----------|
| `GET /api/v1/address-suggest?q=&ip=` | IP-scoped Photon GeoJSON |
| `…&debug=true` | `{ step1_ipResolution, step2_photonRequest, photonResponse }` |
| `sendLatLon`, `sendBbox`, `limit`, `zoom`, `locationBiasScale` | Dev overrides for `/dev/test`. `locationBiasScale=0` omits Photon’s bias param |
| `GET /api/v1/ip-lookup?ip=` | MaxMind only |
| `GET /api/v1/whoami` | Echo client IP |
| `GET /dev/test` | Accuracy / latency harness (`dev` and `staging` profiles) |

Knobs: `src/main/resources/application.yml` (`PHOTON_*`, `GEOCODER_EXPAND_STREET_TYPES`).

## Request pipeline

```
IP → IpContext (lat, lon, country, accuracy radius)
  → optional street-type expansion (country → language)
  → Photon /api  (layer=street, countrycode, lat/lon, zoom, location_bias_scale, bbox?)
  → if bbox returned nothing: retry without bbox
  → if expansion returned nothing: retry original query wording
  → GeoJSON
```

## Ranking

Photon blends **prominence** with **distance**. Defaults (`zoom=12`, `location_bias_scale=0.4`) let a famous far place beat a nearby street.

Measured on a Cluj-Napoca IP (`5.2.192.45`), `q=eroilor`:

| Setting | Top hit |
|---------|---------|
| Photon defaults | Eroilor metro, **București** — Cluj boulevard 4th |
| This service (`zoom=14`, `location_bias_scale=0.2`) | **Bulevardul Eroilor, Cluj-Napoca** |

Over 8 IP/query pairs (Cluj, Bucharest, Iași) the tuned values put the expected local street first in 7 cases vs 4 on Photon defaults. Override with `PHOTON_ZOOM` / `PHOTON_LOCATION_BIAS_SCALE`; `/dev/test` echoes what was sent.

## IP as search scope

`MaxMindService.IpContext` feeds Photon filters. The goal is “type **my** address”, so the IP constrains the search, not only the sort.

| MaxMind field | Photon param | Effect |
|---------------|--------------|--------|
| lat / lon | `lat`, `lon` + `zoom`, `location_bias_scale` | Distance bias (table above) |
| country ISO | `countrycode` | Stay inside the user’s country |
| accuracy radius | `bbox` | Short prefixes: `eroi` from Cluj → Bulevardul Eroilor, not a street 200 km away |
| — | `layer=street` (+ `house` when the query has a digit) | Form-usable hits. Photon parks POIs under `house` |

`bbox` is a hard filter: `accuracyRadiusKm × PHOTON_BBOX_MULTIPLIER` (default 3), floor `PHOTON_BBOX_MIN_KM` (25 km). Above `PHOTON_BBOX_MAX_KM` (200 km) no box — a datacentre/mobile IP can resolve to a country centroid with a 1000 km radius. If a bounded search returns fewer than `PHOTON_RELAX_THRESHOLD` hits (default 1 = empty), the box is dropped and the search retried. `/dev/test` shows `ip-bounded` vs `relaxed`.

## Street-type abbreviations

People type `bd eroilor`, not `bulevardul eroilor`. Prefix match already handles `str` / `cal`; clipped forms (`bd`, `b-dul`, `pta`, `sos`) miss.

`StreetTypeExpander` rewrites the street-type token **before** Photon, using the IP’s country → language. Position rules (RO/FR type-first, EN/DE type-last) plus a compound flag (`hauptstr` → `hauptstraße`) keep `st` as *strada* in Romania and *street* in the US, and stop `St John's Road` becoming `Street John's Road`. A trailing house number is skipped (`bd eroilor 5`).

| Typed | Searched |
|-------|----------|
| `bd eroilor` / `b-dul eroilor` | `bulevardul eroilor` |
| `pta unirii` | `piața unirii` |
| `sos oltenitei` | `șoseaua oltenitei` |
| `washington st` | `washington street` |
| `jl sudirman` | `jalan sudirman` |
| `hauptstr` | `hauptstraße` |

**Not Photon’s `-synonym-file`:** single-word only (`b-dul` cannot be expressed); index-wide, so RO `st`→strada collides with EN `st`→street; needs a Photon restart.

**Not libpostal/jpostal at runtime:** JNI plus a multi-GB model is too heavy for a suggest hop. `scripts/build-street-abbreviations.py` distils libpostal’s MIT `street_types` into committed JSON (~37 languages, ~227 countries, ~1,800 variants). No network on the request path. CJK/Thai-style unspaced writing is omitted (this rewriter tokenizes on whitespace).

If expansion finds nothing, one retry uses the user’s original wording. Toggle: `GEOCODER_EXPAND_STREET_TYPES=false`.

## Rejected after measurement

- **Postal code** — MaxMind’s code is coarse; Photon matches postcodes fuzzily (`postcode=400058&street=eroilor` hit Satu Mare and Buzău).
- **City via `/structured`** — a Bucharest street from a Cluj IP silently returns a Cluj square. Prefixes `er`–`eroil` return the city itself; `/api` locks the street from `eroi`.

Disable remaining filters with `PHOTON_COUNTRY_FILTER=false` / `PHOTON_BBOX_ENABLED=false`.

## Tests

| Test | Needs |
|------|--------|
| Unit (`PhotonProxyServiceTest`, `StreetTypeExpanderTest`, …) | No Photon |
| `MaxMindCountryCoverageTest` | Local GeoLite `.mmdb` |
| `AddressSuggestCountryTest` | Live Photon on `:2322` (skips if down). Fixtures in `CountryCases.java`: US, CA, ES, RO, JP, KR, AU, CN, NG |

Ranking tables above were first measured on a Romania-only index. Coverage tests now assume the **planet** dump.
