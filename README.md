# Gluon

IP-biased address suggest: MaxMind GeoLite2 turns a client IP into a lat/lon/country, then a **self-hosted** [Photon](https://github.com/komoot/photon) instance (worldwide OpenStreetMap index) returns street suggestions.

This repo never talks to `photon.komoot.io` at runtime. Public Photon is a demo, not a dependency.

Maven artifact: `geolocation-service`.

---

## What you are downloading

| Data | Script | Size | Git? |
|------|--------|------|------|
| GeoLite2 City / Country / ASN (`.mmdb`) | `scripts/update-geolite-db.sh` | ~80 MB | **Ignored.** Fetched locally or baked into the Docker image at build time. |
| Street-type abbreviations JSON | `scripts/build-street-abbreviations.py` | ~100 KB | **Committed.** Rebuild only when you want a newer libpostal dictionary. |
| Photon 1.x JAR | `scripts/download-photon-jar.sh` | ~94 MB | Ignored (lives under `photon-data/`). |
| GraphHopper **planet** dump | `scripts/update-photon-db.sh` | **~62 GB** compressed, **~90–95 GB** extracted | **Ignored.** This is the slow, huge step. |

Plan on **~160 GB free disk** for dump + extracted index (more while swapping in a new dump). Photon’s own docs recommend an **SSD/NVMe** and **64 GB RAM** for planet; this repo defaults to an 8 GB Java heap (`PHOTON_HEAP=8g`), which works on smaller machines but will be slower under load.

Layout on disk after setup:

```
photon-data/                          # gitignored, default PHOTON_DATA_DIR
  photon-1.3.0.jar
  photon_data/                        # live OpenSearch index (~90 GB)
  cache/
    photon-db-planet-1.0-latest.tar.bz2
    dump-manifest
    extracted.md5

src/main/resources/
  GeoLite2-City.mmdb                  # gitignored
  GeoLite2-Country.mmdb
  GeoLite2-ASN.mmdb
  street-abbreviations.json           # committed
```

`-data-dir` for Photon is the **parent** of `photon_data/` (see [Photon usage](https://github.com/komoot/photon/blob/master/docs/usage.md)).

---

## Prerequisites

- **Java 17+** for this service (`scripts/run-dev.sh` prefers 17, then 21)
- **Java 21+** for Photon (`scripts/run-photon.sh` requires 21)
- Maven 3.9+
- `curl`, `bzip2` (install `pbzip2` or `lbzip2` if you can — extract is much faster)
- Python 3 only if you regenerate street abbreviations
- Docker / Docker Compose **or** nerdctl, only if you want the container path

macOS with Homebrew:

```bash
brew install maven pbzip2
# Temurin 17 and 21: https://adoptium.net/ or `brew install temurin@17 temurin@21`
```

---

## First-time setup (native)

Do these in order. Steps 1 and 3 need network. Step 4 is optional.

### 1. GeoLite2 databases

No MaxMind account. Files come from [P3TERX/GeoLite.mmdb](https://github.com/P3TERX/GeoLite.mmdb):

```bash
chmod +x scripts/*.sh
./scripts/update-geolite-db.sh src/main/resources
```

`run-dev.sh` runs this automatically if `GeoLite2-City.mmdb` is missing.

### 2. Street abbreviations (already in git)

`src/main/resources/street-abbreviations.json` is generated from [libpostal](https://github.com/openvenues/libpostal) `street_types` dictionaries (MIT) and **is committed**. You do **not** need this to run.

Rebuild after a libpostal dictionary change (needs network to GitHub):

```bash
python3 scripts/build-street-abbreviations.py
```

Nothing is fetched at request time. Disable the rewriter with `GEOCODER_EXPAND_STREET_TYPES=false`.

### 3. Photon JAR + worldwide planet dump

This is the multi-hour, ~62 GB download.

```bash
# GeoLite + JAR + planet dump + extract (skips work that is already done)
./scripts/update-geodata.sh
```

Or the pieces:

```bash
./scripts/download-photon-jar.sh
./scripts/update-photon-db.sh
```

GraphHopper publishes weekly planet dumps at [download1.graphhopper.com/public](https://download1.graphhopper.com/public/) (`photon-db-planet-1.0-latest.tar.bz2`, Photon **1.x / schema 1.0**). They **do not** publish dump diffs ([forum](https://discuss.graphhopper.com/t/download-only-incremental-changes-of-photon-db-file/9266)). True OSM-minute updates need a Nominatim planet + Photon `update`, which this project does not run.

`update-photon-db.sh` will:

1. Compare the remote `.md5` to the last successful download and **skip** the 62 GB transfer if it matches
2. Resume a partial file with `curl -C -`
3. Unpack into a staging directory and **atomically swap** `photon_data` (never unpack on top of a live index)

Stop Photon before a swap that actually extracts a new dump, then start it again.

### 4. Run locally (two processes)

```bash
./scripts/run-photon.sh    # http://127.0.0.1:2322  (data: ./photon-data)
./scripts/run-dev.sh       # http://localhost:8080   (profile `dev`)
```

Dev UI: [http://localhost:8080/dev/test](http://localhost:8080/dev/test)

If port 8080 is taken: `SERVER_PORT=8081 ./scripts/run-dev.sh`

| Variable | Default |
|----------|---------|
| `PHOTON_DATA_DIR` | `<repo>/photon-data` |
| `PHOTON_JAR` | `$PHOTON_DATA_DIR/photon-1.3.0.jar` |
| `PHOTON_PORT` | `2322` |
| `PHOTON_HEAP` | `8g` |
| `PHOTON_DUMP_URL` | planet `photon-db-planet-1.0-latest.tar.bz2` |
| `PHOTON_BASE_URL` | `http://localhost:2322` (the API client) |

---

## Updating data later

| What | How often | Command | Notes |
|------|-----------|---------|--------|
| GeoLite2 `.mmdb` | Weekly is plenty | `./scripts/update-geolite-db.sh src/main/resources` | Uses `curl -z` so an unchanged remote is skipped. Restart the API after update. Docker images bake GeoLite in at **image build**, so rebuild the app image to pick up a new DB. |
| Street abbreviations | When libpostal dictionaries change | `python3 scripts/build-street-abbreviations.py` | Commit the JSON if you want others to get the new table. Restart the API. |
| Photon JAR | When you want a new 1.x | `./scripts/download-photon-jar.sh --force` | Keep JAR major in sync with dump schema **1.0**. |
| Photon planet index | GraphHopper dumps are weekly | **Stop Photon**, then `./scripts/update-photon-db.sh`, then start Photon | No incremental dump. Unchanged MD5 → no download. New dump → full ~62 GB fetch + extract + atomic swap. You need roughly **another 95 GB free** during the swap. `--force` re-downloads even if MD5 matches. `--discard-archive` deletes the tar.bz2 after extract to reclaim ~62 GB. |

All three data jobs in one go (still skip-if-unchanged for GeoLite and the planet MD5):

```bash
# Stop Photon first if you expect a new dump extract
./scripts/update-geodata.sh
```

---

## Docker (fast start **after** the planet is on disk)

Compose does **not** download the 62 GB dump. Bind-mount the host directory `./photon-data` (must already contain extracted `photon_data/`). First-time data still comes from `./scripts/update-geodata.sh` on the host.

The app image **does** download GeoLite2 during `docker build`. Street abbreviations come from the committed JSON. Photon’s JAR is fetched into `Dockerfile.photon` (~94 MB), not the 90 GB index.

`.dockerignore` excludes `photon-data/` so `docker build` does not send 150 GB of context.

```bash
# 1. Once, on the host (hours, ~160 GB)
./scripts/update-geodata.sh

# 2. Stack: Photon :2322 + API :8080
docker compose up --build
# Rancher Desktop / nerdctl:
# nerdctl compose -f docker-compose.yml up --build
```

- Photon listens on `0.0.0.0:2322` **inside** the container (required; native `run-photon.sh` stays on localhost).
- Heap: `PHOTON_JAVA_OPTS=-Xmx8g docker compose up --build` (default is `-Xmx8g`).
- API talks to Photon at `http://photon:2322`.
- Compatibility filename: `docker compose -f docker-compose.staging.yml up --build` is the same stack.

Rebuild the **app** image when you want newer GeoLite files. Refresh Photon by updating `./photon-data` on the host (stop the `photon` service, run `update-photon-db.sh`, start it again). Do not unpack a dump on top of a live `photon_data`.

App-only, Photon already on the host:

```bash
docker build -t gluon:local .
docker run --rm -p 8080:8080 \
  --add-host=host.docker.internal:host-gateway \
  -e PHOTON_BASE_URL=http://host.docker.internal:2322 \
  gluon:local
```

---

## HTTP API

| Endpoint | Purpose |
|----------|---------|
| `GET /api/v1/address-suggest?q=…&ip=…` | IP-biased Photon suggestions (raw GeoJSON) |
| `…&debug=true` | Same, wrapped in a two-step trace: `step1_ipResolution`, `step2_photonRequest`, `photonResponse` |
| `GET /api/v1/ip-lookup?ip=…` | MaxMind lat/lon/country/ASN only |
| `GET /api/v1/whoami` | Echo client IP (`X-Forwarded-For` / remote) |
| `GET /dev/test` | Developer accuracy + latency harness |

Env: `PHOTON_BASE_URL`, `SPRING_PROFILES_ACTIVE`, `SERVER_PORT`, plus the `PHOTON_*` / `GEOCODER_*` knobs in `src/main/resources/application.yml`.

---

## Tests

```bash
mvn test
```

`AddressSuggestCountryTest` hits live Photon on `:2322` and **skips** if nothing is listening. Unit tests do not need the planet DB.

---

## Result ranking

Photon blends a place's prominence with its distance from the bias point. On its defaults (`zoom=12`, `location_bias_scale=0.4`) a prominent far-away place outranks a nearby street — searching `eroilor` from a Cluj-Napoca IP returns the Bucharest metro station first, with Bulevardul Eroilor in Cluj only 4th.

This service defaults to `zoom=14` and `location_bias_scale=0.2`, which puts the IP-local street first without discarding prominence entirely. Override with `PHOTON_ZOOM` / `PHOTON_LOCATION_BIAS_SCALE` (and `PHOTON_LIMIT` for result count); both are echoed in the `/dev/test` "fed to Photon" panel.

## Search context from the IP

The IP lookup supplies more than a focus point. Every suggest call turns the MaxMind record into search scope:

| MaxMind field | Photon parameter | Effect |
| --- | --- | --- |
| latitude / longitude | `lat`, `lon` | Focus point for the distance bias |
| country ISO code | `countrycode` | Keeps results inside the user's country |
| location accuracy radius | `bbox` | Bounding box around the plausible area |
| — | `layer=street` | Addresses only, so bus stops, parks and hostels drop out |

The `layer` filter does the most work: Photon's `house` layer holds POIs as well as address points, so it is only added once the query contains a digit and the user is clearly typing a house number.

The bounding box is a hard filter, sized as `accuracyRadiusKm x PHOTON_BBOX_MULTIPLIER` (default 3) with a floor of `PHOTON_BBOX_MIN_KM` (25 km). Above `PHOTON_BBOX_MAX_KM` (200 km) no box is applied at all: a datacentre or mobile IP can resolve to a country centroid with a 1000 km radius, and clamping that to a small box would rule out the very city the user is in. It mainly helps short prefixes: from a Cluj IP, `eroi` finds Bulevardul Eroilor instead of a street in a village 200 km away. When a bounded search comes back with fewer than `PHOTON_RELAX_THRESHOLD` results (default 1, i.e. empty), the box is dropped and the search retried, so someone filling in an address outside their IP's city still gets hits. The `/dev/test` panel names the strategy used (`ip-bounded` or `relaxed`) and the number of calls.

## Street-type abbreviations

People type `bd eroilor`, not `bulevardul eroilor`. Photon matches prefixes, so abbreviations that start the full word already work (`str` finds Strada, `cal` finds Calea), but clipped forms that share no prefix return nothing at all: `bd`, `bdul`, `b-dul`, `pta`, `sos`.

Before searching, the service rewrites the street type into the word OpenStreetMap stores, picking the language from the country the IP resolved to:

| Typed | Searched | Result |
| --- | --- | --- |
| `bd eroilor` / `b-dul eroilor` / `blvd eroilor` | `bulevardul eroilor` | Bulevardul Eroilor, Cluj-Napoca |
| `pta unirii` | `piața unirii` | Piața Unirii, Cluj-Napoca |
| `sos oltenitei` | `șoseaua oltenitei` | Șoseaua Olteniței, București |
| `washington st` | `washington street` | (English index) |
| `jl sudirman` / `jln ampang` | `jalan sudirman` / `jalan ampang` | Indonesia / Malaysia |
| `hauptstr` | `hauptstraße` | (German index; compound languages glue the type to the name) |

Each language has a position rule — Romanian and French put the type first, English and German last — so the rewrite only touches a token in the street-type slot, skipping over a trailing house number (`bd eroilor 5`). That rule is also what keeps English `St John's Road` from being read as `Street John's Road`, the ambiguity Photon's own synonym docs warn about, and it lets the same abbreviation mean different things per country: `st` is *strada* in Romania and *street* in the US.

The table lives in `src/main/resources/street-abbreviations.json` (37 languages, 227 countries, ~1,800 variants), generated from [libpostal](https://github.com/openvenues/libpostal)'s MIT-licensed `street_types` dictionaries by `scripts/build-street-abbreviations.py`. The generator maps each MaxMind country code onto one or more of those languages (so Peruvian `av` expands as Spanish, Singaporean `jln` as Malay, Andorran `pg` as Catalan) and drops single-letter variants (libpostal maps `d` to *drive* and `r` to *road*, which match far too much mid-typing) plus any variant claimed by two street types. CJK, Thai, and similar unspaced writing systems are omitted — this rewriter tokenizes on whitespace — and those countries are left unmapped rather than guessed. Re-run the script to pick up upstream changes; nothing is fetched at runtime. Disable the whole feature with `GEOCODER_EXPAND_STREET_TYPES=false`.

If an expanded query finds nothing, the service retries once with the user's original wording, so a bad expansion can never leave the form with no suggestions.

Two MaxMind fields are deliberately unused: the **postal code** is a coarse representative code and matches fuzzily in Photon (`400058` + `eroilor` returns streets in Satu Mare and Buzău), and feeding the **city name** into Photon's `/structured` endpoint constrains results so hard that a street from another city silently returns an unrelated street from the IP's city. Both filters can be toggled off with `PHOTON_COUNTRY_FILTER=false` and `PHOTON_BBOX_ENABLED=false`.
