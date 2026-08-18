# Unified Geocoder API: Complete Project & Implementation Plan

**Setup, data refresh, and Docker live in [README.md](README.md).** This file is the original product plan. Some container snippets below still mention `nerdctl` and an empty Photon volume — use `docker compose up --build` with host `./photon-data` instead.

This document outlines the complete end-to-end plan for building, configuring, and deploying a unified Java microservice. The service resolves an incoming user IP address to geographical coordinates using MaxMind GeoLite2 `.mmdb` databases (fetched from [P3TERX/GeoLite.mmdb](https://github.com/P3TERX/GeoLite.mmdb)), and proxies a search-as-you-type query to a local Photon instance for fast, localized address suggestions.

---

## 1. Acquiring Data & Dependencies

### A. GeoLite2 MMDB Databases (P3TERX / GeoLite.mmdb)

No MaxMind account signup is required. The [P3TERX/GeoLite.mmdb](https://github.com/P3TERX/GeoLite.mmdb) repository automatically fetches and hosts the latest `.mmdb` files. Download them directly with `wget` or `curl` into the project (or onto servers at deploy time).

**GeoLite2 City** (required for lat/lon bias):

```bash
wget https://raw.githubusercontent.com/P3TERX/GeoLite.mmdb/download/GeoLite2-City.mmdb
```

**GeoLite2 Country** (optional — country-level enrichment):

```bash
wget https://raw.githubusercontent.com/P3TERX/GeoLite.mmdb/download/GeoLite2-Country.mmdb
```

**GeoLite2 ASN** (optional — ISP / network enrichment):

```bash
wget https://raw.githubusercontent.com/P3TERX/GeoLite.mmdb/download/GeoLite2-ASN.mmdb
```

**Place files:** Move the downloaded `.mmdb` files into `src/main/resources/` (at minimum `GeoLite2-City.mmdb` for IP → coordinates).

**Refresh:** Use the auto-update script in task **1.C** (cron / CI) instead of running `wget` by hand.

### B. Photon OpenStreetMap (OSM) Data

Photon is **self-hosted** — the public `photon.komoot.io` API is only ever a temporary smoke-test target, never a runtime dependency.

Dumps are published by GraphHopper at [download1.graphhopper.com/public](https://download1.graphhopper.com/public), versioned per Photon release. Two shapes exist:

| Kind | File | Use |
|------|------|-----|
| Ready-made DB | `photon-db-planet-<ver>-latest.tar.bz2` | Unpack and serve directly — planet only, 62–101 GB compressed |
| JSONL dump | `photon-dump-<region>-<ver>-latest.jsonl.zst` | Regional; import once with `photon import` |

Regional JSONL dumps are the practical choice for dev machines — Romania is ~106 MB compressed and imports in minutes, versus a planet DB that needs hundreds of GB of disk.

```bash
# handled automatically by scripts/run-photon.sh — shown here for reference
curl -fL -O https://download1.graphhopper.com/public/europe/romania/photon-dump-romania-1.0-latest.jsonl.zst
zstd --stdout -d photon-dump-romania-1.0-latest.jsonl.zst \
  | java -jar photon-1.3.0.jar import -import-file - -data-dir /path/to/photon-data
```

> The `-1.0-` in the filename is the **database schema version**, which covers the Photon 1.x line (we run 1.3.0). Pick the file matching your Photon version, not the newest one.

Photon 1.x embeds OpenSearch, so no separate Elasticsearch/OpenSearch install is needed. See task **3.A** for running it.

### C. Task — Create `scripts/update-geolite-db.sh` (auto-update)

**Goal:** Add a shell script that downloads the latest GeoLite2 `.mmdb` files from P3TERX into a configurable target directory, with atomic replace and basic integrity checks so cron/CI can refresh DBs safely.

**Deliverable:** `scripts/update-geolite-db.sh`

```bash
#!/usr/bin/env bash
# scripts/update-geolite-db.sh — refresh GeoLite2 .mmdb files from P3TERX/GeoLite.mmdb
set -euo pipefail

DEST_DIR="${1:-src/main/resources}"
BASE_URL="https://raw.githubusercontent.com/P3TERX/GeoLite.mmdb/download"
FILES=(
  "GeoLite2-City.mmdb"
  "GeoLite2-Country.mmdb"
  "GeoLite2-ASN.mmdb"
)

mkdir -p "$DEST_DIR"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

download_one() {
  local file="$1"
  local url="${BASE_URL}/${file}"
  local tmp="${TMP_DIR}/${file}"
  local dest="${DEST_DIR}/${file}"

  echo "Downloading ${file}..."
  if command -v curl >/dev/null 2>&1; then
    curl -fsSL -o "$tmp" "$url"
  else
    wget -q -O "$tmp" "$url"
  fi

  # Reject empty / tiny downloads (likely HTML error pages)
  local size
  size="$(wc -c < "$tmp" | tr -d ' ')"
  if [[ "$size" -lt 1000000 ]]; then
    echo "ERROR: ${file} looks too small (${size} bytes) — aborting" >&2
    exit 1
  fi

  mv -f "$tmp" "$dest"
  echo "Updated ${dest} (${size} bytes)"
}

for f in "${FILES[@]}"; do
  download_one "$f"
done

echo "GeoLite2 databases updated in ${DEST_DIR}"
```

**Make executable & first run:**

```bash
chmod +x scripts/update-geolite-db.sh
./scripts/update-geolite-db.sh src/main/resources
```

**Schedule (local / server cron — weekly recommended):**

```bash
# crontab -e
0 3 * * 1 /path/to/geolocation-service/scripts/update-geolite-db.sh /path/to/data/geolite >> /var/log/geolite-update.log 2>&1
```

**Wire into GitLab CI** (prefer script over inline `wget`):

```yaml
before_script:
  - chmod +x scripts/update-geolite-db.sh
  - ./scripts/update-geolite-db.sh src/main/resources
```

> **Note:** If the JVM loads `.mmdb` from the classpath at startup, a running process will keep the old DB until restart. For production, either download into an external data dir and reload, or restart the service after cron updates.

---

## 2. Architecture & Tech Stack Overview

* **Architecture Pattern:** Option A - Facade Microservice (Java API wrapping IP geolocation and proxying to local Photon geocoder).
* **Language & Framework:** Java 17+ with Spring Boot.
* **IP Geolocation Data:** GeoLite2 City / Country / ASN `.mmdb` files from [P3TERX/GeoLite.mmdb](https://github.com/P3TERX/GeoLite.mmdb).
* **IP Geolocation Library:** `com.maxmind.geoip2:geoip2` SDK (reads local `.mmdb` files).
* **Geocoding Engine:** Standalone Photon server running locally on port `2322`.
* **Container Engine (Local):** **Rancher Desktop** (`containerd` + `nerdctl`) — installed on all developer machines; day-to-day Photon + optional local image runs.
* **Container Image (Staging):** Docker image built from repo `Dockerfile`, pushed via GitLab CI, pulled on staging servers (no Rancher required) — see side-task **§3**.
* **Version Control:** Git with **Git LFS** (Large File Storage) for tracking the `.mmdb` binary files — *or* download at build/deploy time via `scripts/update-geolite-db.sh` (preferred if you want always-fresh DBs without LFS).
* **DB refresh:** `scripts/update-geolite-db.sh` (cron + CI) — see task **1.C**.
* **Dev tooling:** `/dev/test` HTML harness for accuracy + latency — see task **4.4**.
* **CI/CD:** GitLab CI/CD pipeline (JAR build + Docker image push for staging).

---

## 3. Local Setup — self-hosted Photon

Photon must run locally. Two supported routes:

### 3.A Native JAR (no container) — `scripts/run-photon.sh`

Photon 1.x embeds OpenSearch, so the built JAR is a complete, self-contained geocoder. This is the fallback whenever Rancher's containerd socket is unavailable, and the fastest route on a dev machine.

```bash
git clone https://github.com/komoot/photon.git && cd photon && ./gradlew build   # produces target/photon-<ver>.jar (needs Java 21+)
./scripts/run-photon.sh    # downloads + imports the dump on first run, then serves :2322
```

Overridable via env: `PHOTON_JAR`, `PHOTON_DATA_DIR`, `PHOTON_PORT`, `PHOTON_HEAP`, `PHOTON_DUMP_URL`.

### 3.B Container via Rancher Desktop

#### Step 1: Configure Rancher Desktop
1. Install [Rancher Desktop](https://rancherdesktop.io/).
2. Open **Settings** > **Container Engine** and select **containerd**.
3. *(Apple Silicon Macs)*: Under Virtual Machine settings, ensure Virtualization Engine is set to **VZ** and File Sharing is set to **VirtioFS**.
4. Apply settings and restart Rancher Desktop.

#### Step 2: Launch Photon via `nerdctl`
Run the Photon container using `nerdctl` (the standard CLI tool bundled with containerd in Rancher Desktop):

```bash
nerdctl run -d   --name photon-server   -p 2322:2322   -v /your/path/to/photon_data:/photon/photon_data   rtuszik/photon-docker:latest   -data-dir /photon/photon_data
```
The Photon server is now available locally at `http://localhost:2322`.

> If `nerdctl` reports `cannot access containerd socket /run/k3s/containerd/containerd.sock`, Rancher's VM/container engine is not fully up — use route **3.A** instead of waiting on it.

> **Local vs staging:** All developers run containers locally via **Rancher Desktop** (`nerdctl`). Staging servers do **not** require Rancher — they pull a published Docker image (side-task below).

### Side-task — Docker image for staging deploys

**Goal:** Package the Spring Boot geocoder microservice as a portable Docker image so it can be pulled and run on other **staging** servers for shared testing, while everyday local work stays on Rancher Desktop.

**Scope split:**

| Environment | Runtime | How |
|-------------|---------|-----|
| **Local (all devs)** | Rancher Desktop + `nerdctl` | Run Photon + app as today (§3); optional: `nerdctl build` / `nerdctl run` the same Dockerfile for parity |
| **Staging** | Docker Engine / whatever the host provides | Pull image from registry → `docker run` (or compose) — no Rancher required |

**Deliverables:**
1. `Dockerfile` (multi-stage: Maven build → slim JRE runtime)
2. Optional `docker-compose.staging.yml` (app + Photon, or app alone if Photon is already on the host)
3. GitLab CI job to build & push the image to the staging registry
4. Short runbook: tag, pull, env vars, ports, GeoLite DB refresh

**Dockerfile blueprint:**

```dockerfile
# ---- build ----
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /app
COPY pom.xml .
COPY src ./src
COPY scripts ./scripts
RUN chmod +x scripts/update-geolite-db.sh \
 && ./scripts/update-geolite-db.sh src/main/resources \
 && mvn -q clean package -DskipTests

# ---- runtime ----
FROM eclipse-temurin:17-jre-jammy
WORKDIR /app
COPY --from=build /app/target/*.jar app.jar
EXPOSE 8080
ENV SPRING_PROFILES_ACTIVE=staging
# Photon URL configurable so staging can point at a co-located or remote Photon
ENV PHOTON_BASE_URL=http://photon:2322
ENTRYPOINT ["java", "-jar", "app.jar"]
```

**Local build/run with Rancher (`nerdctl`) — same image, local engine:**

```bash
nerdctl build -t geolocation-service:local .
nerdctl run --rm -p 8080:8080 \
  --add-host=host.docker.internal:host-gateway \
  -e PHOTON_BASE_URL=http://host.docker.internal:2322 \
  -e SPRING_PROFILES_ACTIVE=dev \
  geolocation-service:local
```

**Staging deploy (plain Docker on the remote host):**

```bash
docker pull registry.example.com/geolocation-service:staging
docker run -d --name geolocation-service \
  -p 8080:8080 \
  -e SPRING_PROFILES_ACTIVE=staging \
  -e PHOTON_BASE_URL=http://photon:2322 \
  --restart unless-stopped \
  registry.example.com/geolocation-service:staging
```

**Optional staging compose** (`docker-compose.staging.yml`) — app + Photon when the staging box has neither:

```yaml
services:
  geolocation-service:
    image: registry.example.com/geolocation-service:staging
    ports:
      - "8080:8080"
    environment:
      SPRING_PROFILES_ACTIVE: staging
      PHOTON_BASE_URL: http://photon:2322
    depends_on:
      - photon

  photon:
    image: rtuszik/photon-docker:latest
    ports:
      - "2322:2322"
    volumes:
      - photon_data:/photon/photon_data
    command: ["-data-dir", "/photon/photon_data"]

volumes:
  photon_data:
```

**CI — build & push image** (extend §5):

```yaml
stages:
  - build
  - image
  - release

docker_image_job:
  stage: image
  image: docker:24
  services:
    - docker:24-dind
  script:
    - docker build -t $CI_REGISTRY_IMAGE:$CI_COMMIT_SHORT_SHA -t $CI_REGISTRY_IMAGE:staging .
    - docker push $CI_REGISTRY_IMAGE:$CI_COMMIT_SHORT_SHA
    - docker push $CI_REGISTRY_IMAGE:staging
  only:
    - main
```

**Acceptance criteria:**
1. Devs keep using Rancher Desktop locally; no requirement to install Docker Desktop.
2. The same `Dockerfile` builds via `nerdctl` locally and via CI for staging.
3. Staging host can `docker pull` + `docker run` (or compose) without Rancher.
4. `/dev/test` remains available under the `dev` / `staging` profile for accuracy + latency checks on staging.
5. `PHOTON_BASE_URL` (or equivalent) is externalized — not hard-coded to `localhost`.

**Out of scope for this side-task:** production HA, K8s manifests, Photon data dump automation on staging (document volume mount / one-time dump separately).

---

## 4. Java Microservice Implementation Blueprint

### Step 1: Fetch GeoLite2 Databases

**Option A — Commit via Git LFS** (stable offline builds):

```bash
mkdir -p src/main/resources
cd src/main/resources
wget https://raw.githubusercontent.com/P3TERX/GeoLite.mmdb/download/GeoLite2-City.mmdb
wget https://raw.githubusercontent.com/P3TERX/GeoLite.mmdb/download/GeoLite2-Country.mmdb
wget https://raw.githubusercontent.com/P3TERX/GeoLite.mmdb/download/GeoLite2-ASN.mmdb
cd ../../..

git lfs install
git lfs track "*.mmdb"
git add .gitattributes src/main/resources/*.mmdb
```

**Option B — Download at build time** (always fresh; no LFS):

```bash
mkdir -p src/main/resources
wget -O src/main/resources/GeoLite2-City.mmdb \
  https://raw.githubusercontent.com/P3TERX/GeoLite.mmdb/download/GeoLite2-City.mmdb
wget -O src/main/resources/GeoLite2-Country.mmdb \
  https://raw.githubusercontent.com/P3TERX/GeoLite.mmdb/download/GeoLite2-Country.mmdb
wget -O src/main/resources/GeoLite2-ASN.mmdb \
  https://raw.githubusercontent.com/P3TERX/GeoLite.mmdb/download/GeoLite2-ASN.mmdb
```

### Step 2: Maven Dependencies (`pom.xml`)
```xml
<dependencies>
    <!-- Spring Boot Web -->
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-web</artifactId>
    </dependency>

    <!-- MaxMind GeoIP2 SDK (reads local GeoLite2 .mmdb files) -->
    <dependency>
        <groupId>com.maxmind.geoip2</groupId>
        <artifactId>geoip2</artifactId>
        <version>4.2.0</version>
    </dependency>
</dependencies>
```

### Step 3: Application Code Components

#### 1. MaxMind Geolocation Service
```java
package com.example.geocoder.service;

import com.maxmind.geoip2.DatabaseReader;
import com.maxmind.geoip2.model.AsnResponse;
import com.maxmind.geoip2.model.CityResponse;
import com.maxmind.geoip2.model.CountryResponse;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.net.InetAddress;

@Service
public class MaxMindService {

    private final DatabaseReader cityReader;
    private final DatabaseReader countryReader; // optional
    private final DatabaseReader asnReader;     // optional

    public MaxMindService() throws Exception {
        this.cityReader = buildReader("GeoLite2-City.mmdb");
        this.countryReader = tryBuildReader("GeoLite2-Country.mmdb");
        this.asnReader = tryBuildReader("GeoLite2-ASN.mmdb");
    }

    private DatabaseReader buildReader(String resourceName) throws Exception {
        InputStream dbStream = getClass().getClassLoader().getResourceAsStream(resourceName);
        if (dbStream == null) {
            throw new IllegalStateException(resourceName + " not found in resources! "
                + "Download from https://github.com/P3TERX/GeoLite.mmdb");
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
        return new double[]{
            response.getLocation().getLatitude(),
            response.getLocation().getLongitude()
        };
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
}
```

#### 2. Photon Proxy Service
```java
package com.example.geocoder.service;

import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;

@Service
public class PhotonProxyService {

    private final HttpClient httpClient = HttpClient.newHttpClient();

    public String searchPhoton(String query, double lat, double lon) throws Exception {
        String encodedQuery = URLEncoder.encode(query, StandardCharsets.UTF_8);
        String photonUrl = String.format(
            "http://localhost:2322/api/?q=%s&lat=%s&lon=%s&limit=5",
            encodedQuery, lat, lon
        );

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(photonUrl))
            .GET()
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        return response.body();
    }
}
```

#### 3. Unified REST Controller
```java
package com.example.geocoder.controller;

import com.example.geocoder.service.MaxMindService;
import com.example.geocoder.service.PhotonProxyService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class GeocoderController {

    private final MaxMindService maxMindService;
    private final PhotonProxyService photonProxyService;

    public GeocoderController(MaxMindService maxMindService, PhotonProxyService photonProxyService) {
        this.maxMindService = maxMindService;
        this.photonProxyService = photonProxyService;
    }

    @GetMapping("/api/v1/address-suggest")
    public ResponseEntity<String> suggestAddress(@RequestParam("q") String query, @RequestParam("ip") String ip) {
        try {
            double[] coords = maxMindService.getLatLonFromIp(ip);
            String result = photonProxyService.searchPhoton(query, coords[0], coords[1]);
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body("{\"error\": \"Geocoding lookup failed: " + e.getMessage() + "\"}");
        }
    }
}
```

#### 4. Task — Developer Test Webpage (`GET /dev/test`)

**Goal:** When the server is running, expose a single developer-centric HTML page that exercises `GET /api/v1/address-suggest` so we can judge **accuracy** (full response payloads) and **speed** (latency) without Postman/curl.

**Deliverables:**
- Controller route that serves the page (e.g. `GET /dev/test` → `classpath:/static/dev-test.html`, or a `@Controller` returning a Thymeleaf/static view).
- Static page under `src/main/resources/static/dev-test.html` (vanilla HTML/JS is enough — no SPA framework).
- Client-side calls to `/api/v1/address-suggest` with debounced partial typing.

**Page layout (developer-centric, not product UI):**

| Area | Purpose |
|------|---------|
| **Query textbox** | Type partial address text; fire suggest on input (debounce ~200–300ms) |
| **IP textbox** | Override client IP (default: leave blank → page can send a sample IP, or a small `/api/v1/whoami` helper that echoes `X-Forwarded-For` / remote addr) |
| **Partial results** | Compact suggestion list (label / city / country) for quick visual scan |
| **Debug panel** | One entry per request, with a collapsible per pipeline stage: **Step 1 — IP resolver** (full MaxMind City/Country/ASN payload), **Step 2 — fed to Photon** (exact URL + params + HTTP status + upstream latency), **Step 3 — Photon response** (full GeoJSON) |

The page requests `…&debug=true`, which wraps the raw GeoJSON as `{ step1_ipResolution, step2_photonRequest, photonResponse }`. Without the flag the endpoint still returns plain Photon GeoJSON, so API consumers are unaffected.
| **Timing strip** | Per-request latency (`performance.now()` round-trip ms) + last-N average; show HTTP status |

**Blueprint — serve the page:**

```java
package com.example.geocoder.controller;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class DevTestController {

    @GetMapping("/dev/test")
    public String testPage() {
        return "forward:/dev-test.html";
    }
}
```

**Blueprint — page behaviour (sketch for `static/dev-test.html`):**

```html
<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="UTF-8" />
  <title>Geocoder Dev Test</title>
  <style>
    body { font-family: ui-monospace, monospace; margin: 1.5rem; max-width: 960px; }
    label { display: block; margin-top: 0.75rem; font-size: 0.85rem; }
    input { width: 100%; padding: 0.5rem; box-sizing: border-box; }
    #timing { margin: 0.75rem 0; color: #333; }
    #partial { list-style: none; padding: 0; }
    #partial li { padding: 0.4rem 0; border-bottom: 1px solid #ddd; cursor: default; }
    details { margin-top: 0.5rem; background: #f6f6f6; padding: 0.5rem; }
    pre { white-space: pre-wrap; word-break: break-word; font-size: 0.75rem; }
  </style>
</head>
<body>
  <h1>Address Suggest — Dev Test</h1>
  <p>Hits <code>/api/v1/address-suggest</code>. Use for accuracy + speed checks.</p>

  <label>IP (bias)</label>
  <input id="ip" value="82.76.12.34" />

  <label>Query (partial)</label>
  <input id="q" placeholder="Start typing an address…" autofocus />

  <div id="timing">Latency: —</div>

  <h2>Partial results</h2>
  <ul id="partial"></ul>

  <h2>Debug — full responses</h2>
  <div id="debug"></div>

  <script>
    const qEl = document.getElementById('q');
    const ipEl = document.getElementById('ip');
    const partialEl = document.getElementById('partial');
    const debugEl = document.getElementById('debug');
    const timingEl = document.getElementById('timing');
    const latencies = [];
    let timer;

    async function runSearch() {
      const q = qEl.value.trim();
      const ip = ipEl.value.trim();
      if (!q || !ip) return;

      const t0 = performance.now();
      const res = await fetch(`/api/v1/address-suggest?q=${encodeURIComponent(q)}&ip=${encodeURIComponent(ip)}`);
      const ms = Math.round(performance.now() - t0);
      latencies.push(ms);
      const avg = Math.round(latencies.slice(-10).reduce((a, b) => a + b, 0) / Math.min(latencies.length, 10));
      timingEl.textContent = `Latency: ${ms} ms (last) · avg(last ${Math.min(latencies.length, 10)}): ${avg} ms · HTTP ${res.status}`;

      const body = await res.text();
      let geo;
      try { geo = JSON.parse(body); } catch { geo = null; }

      // Compact partial list
      partialEl.innerHTML = '';
      (geo?.features || []).forEach((f, i) => {
        const p = f.properties || {};
        const li = document.createElement('li');
        li.textContent = `#${i + 1} ${p.name || ''} — ${p.city || p.county || ''} ${p.country || ''} (${p.countrycode || ''})`;
        partialEl.appendChild(li);
      });

      // Full debug entry (newest on top)
      const details = document.createElement('details');
      details.open = true;
      const summary = document.createElement('summary');
      summary.textContent = `${new Date().toISOString()} · q="${q}" · ${ms} ms · ${res.status}`;
      const pre = document.createElement('pre');
      pre.textContent = body;
      details.append(summary, pre);
      debugEl.prepend(details);
    }

    qEl.addEventListener('input', () => {
      clearTimeout(timer);
      timer = setTimeout(runSearch, 250);
    });
  </script>
</body>
</html>
```

**Acceptance criteria:**
1. With the Spring Boot app up, open `http://localhost:8080/dev/test` and type in the query box.
2. Partial results update as you type; each request appends a debug block with the **full** JSON body.
3. Latency (ms) is visible per request and as a short rolling average.
4. Page is for local/dev use only — do not expose `/dev/**` in production (gate with Spring profile `dev` or omit from prod packaging).

**Open question — country flags for easier UI?**

Should the partial-results list show **country flags** next to each suggestion (e.g. from Photon’s `countrycode` / ISO2 → emoji flag or a small flag CDN) to make accuracy scanning faster?

- **Recommended default:** Yes — render emoji flags from `countrycode` (zero dependency, e.g. `RO` → 🇷🇴) in the partial list only; keep the debug panel as raw JSON.
- Confirm before implementation if you prefer emoji vs. image sprites / flag CDN.

---

## 5. GitLab CI/CD Pipeline (`.gitlab-ci.yml`)

Download fresh GeoLite2 databases from P3TERX at build time, compile the JAR, and (for staging) build/push the Docker image from the side-task in **§3**:

```yaml
image: maven:3.8.5-openjdk-17

stages:
  - build
  - image
  - release

build_job:
  stage: build
  before_script:
    - chmod +x scripts/update-geolite-db.sh
    - ./scripts/update-geolite-db.sh src/main/resources
  script:
    - mvn clean package -DskipTests
  artifacts:
    paths:
      - target/*.jar
    expire_in: 1 week

docker_image_job:
  stage: image
  image: docker:24
  services:
    - docker:24-dind
  script:
    - docker build -t $CI_REGISTRY_IMAGE:$CI_COMMIT_SHORT_SHA -t $CI_REGISTRY_IMAGE:staging .
    - docker login -u $CI_REGISTRY_USER -p $CI_REGISTRY_PASSWORD $CI_REGISTRY
    - docker push $CI_REGISTRY_IMAGE:$CI_COMMIT_SHORT_SHA
    - docker push $CI_REGISTRY_IMAGE:staging
  only:
    - main

release_job:
  stage: release
  script:
    - echo "Packaging and deploying executable microservice JAR / notify staging to pull :staging image..."
  only:
    - main
```

> If you prefer Git LFS instead of CI download, set `GIT_LFS_SKIP_SMUDGE: "0"` and skip the update script in `build_job` (image build still refreshes DBs inside the Dockerfile).

---

## 6. Summary of Execution Sequence

1. Client sends request: `GET /api/v1/address-suggest?q=Strada&ip=82.76.12.34`.
2. Controller triggers `MaxMindService.getLatLonFromIp("82.76.12.34")` using local `GeoLite2-City.mmdb` (from P3TERX) to retrieve coordinates `[lat, lon]`.
3. Service triggers `PhotonProxyService.searchPhoton("Strada", lat, lon)` calling Photon (`localhost:2322` locally, or `PHOTON_BASE_URL` in containers).
4. Photon searches local OpenStreetMap Elasticsearch index with coordinate bias.
5. Unified GeoJSON results are returned to the frontend.

Optional enrichment (same IP): Country ISO via `GeoLite2-Country.mmdb`, ASN/org via `GeoLite2-ASN.mmdb`.

### Ranking: passing coordinates is not enough

Photon scores results by blending **prominence** with **distance** from the bias point, so correct coordinates alone do not guarantee a local first hit. Verified against the self-hosted RO index:

| Setting | `q=eroilor` from a Cluj-Napoca IP (`5.2.192.45`) |
|---------|--------------------------------------------------|
| Photon defaults (`zoom=12`, `location_bias_scale=0.4`) | #1 Eroilor metro station, **București** — the Cluj boulevard lands 4th |
| This service (`zoom=14`, `location_bias_scale=0.2`) | #1 **Bulevardul Eroilor, Cluj-Napoca** |

Measured over 8 IP/query pairs across Cluj, Bucharest and Iași, the tuned values put the expected local street first in 7 cases versus 4 on Photon's defaults. Both are configurable (`PHOTON_ZOOM`, `PHOTON_LOCATION_BIAS_SCALE`) and are echoed in the `/dev/test` debug panel, so re-tuning is a config change rather than a code change.

### The IP defines the search scope, not just a point

The product goal is helping someone type **their own** address into a form, so the IP record is used as scope rather than as a single bias coordinate. `MaxMindService.IpContext` carries the coordinates, the country code and MaxMind's own accuracy radius into `PhotonProxyService`, which maps them onto Photon filters:

| MaxMind field | Photon parameter | Verified effect (self-hosted RO index) |
|---------------|------------------|-----------------------------------------|
| lat / lon | `lat`, `lon` + `zoom`, `location_bias_scale` | Distance bias, tuned as above |
| country ISO | `countrycode` | Keeps a cross-border index from leaking foreign streets |
| accuracy radius (5 km for the Cluj IP, 100 km for a Bucharest one) | `bbox` | Fixes short prefixes: `eroi` from Cluj returns Bulevardul Eroilor instead of a street in Sântana, 200 km away |
| — | `layer=street` (+ `house` when the query has a digit) | Removes the noise a form can't use: the `unirii` top hit stops being a bus stop in Măgurele and becomes Bulevardul Unirii, București |

The `layer` filter turned out to be the single biggest quality win, and it is also why `house` is conditional: Photon files POIs (bus stops, hostels, offices) under the `house` layer, so including it unconditionally reintroduces exactly the noise the filter removes.

Because `bbox` is a hard filter, `searchPhoton` runs a strict-then-relaxed sequence: if the bounded query returns fewer than `PHOTON_RELAX_THRESHOLD` results (default 1 — i.e. nothing at all), the box is dropped and the query is retried, so a user whose address is outside their IP's area still gets results. The strategy and attempt count are reported in the `/dev/test` panel.

### Street-type abbreviations

Nobody types `bulevardul eroilor` into a form. Photon's prefix matching covers abbreviations that begin the full word, but the clipped forms fail outright — measured against the RO index before the fix:

| Typed | Photon alone | With expansion |
|-------|--------------|----------------|
| `bd eroilor`, `bd. eroilor`, `bdul eroilor` | no results | Bulevardul Eroilor, Cluj-Napoca |
| `b-dul eroilor` | Fundătura Eroilor, Beceni | Bulevardul Eroilor, Cluj-Napoca |
| `pta unirii` | no results | Piața Unirii, Cluj-Napoca |
| `sos oltenitei` | unrelated streets | Șoseaua Olteniței, București |
| `str memorandumului`, `cal turzii`, `ale peana` | already correct (prefix match) | unchanged |

`StreetTypeExpander` rewrites the street-type token before the query reaches Photon, choosing the language from the IP's country — the same MaxMind context that supplies the bias and the bounding box. Each language carries a position rule (Romanian/French/Spanish put the type first, English/German last) plus a compound flag for Germanic languages where the type is glued to the name (`hauptstr` → `hauptstraße`). The position rule is what makes `st` mean *strada* in Romania and *street* in the US, and what keeps English `St John's Road` from becoming `Street John's Road` — the exact ambiguity Photon's synonym documentation warns about. A trailing house number is skipped so `bd eroilor 5` still expands.

**Why not Photon's `-synonym-file`:** it is limited to single-word terms, so `b-dul` and `p-ta` cannot be expressed; it applies to the whole index rather than per country, so Romanian `st`→strada would collide with English `st`→street; and changing it needs a server restart. Query-time expansion in the service is per-request, locale-aware, unit-testable, and visible in the `/dev/test` panel.

**Why not libpostal/jpostal:** the right answer for full address parsing, but it is a JNI native library with a multi-gigabyte model — far too heavy for a suggest hop. Instead the build script `scripts/build-street-abbreviations.py` distils libpostal's MIT-licensed `street_types` dictionaries into a committed JSON (37 languages, 227 countries, ~1,800 variants), dropping single-letter variants and variants claimed by two street types. No runtime dependency, and a re-run picks up upstream changes.

Expansion is the last thing tried in reverse: if the expanded query returns nothing, the final attempt re-runs the user's original wording, so a wrong expansion cannot empty the dropdown. Toggle with `GEOCODER_EXPAND_STREET_TYPES=false`.

Verified end-to-end against the RO index for Romanian; other languages are covered by unit tests only, since the local index holds Romania alone.

**Rejected after measurement:**

- **Postal code** — MaxMind returns a coarse representative code and Photon matches postcodes fuzzily: `postcode=400058&street=eroilor` returned streets in Satu Mare and Buzău.
- **City name via `/structured`** — the most accurate option for a fully typed street (`city=Cluj-Napoca&street=eroilor` returns Bulevardul Eroilor, Cluj-Napoca as the top three), but the city acts as a near-hard filter, so a Bucharest street searched from a Cluj IP silently returns Piața Avram Iancu in Cluj rather than nothing. It is also poor at search-as-you-type: prefixes `er` through `eroil` return the city itself instead of streets, while `/api` locks onto the right street from `eroi`.

**Dev check:** Open `http://localhost:8080/dev/test`, type a partial address, inspect the compact list + full JSON debug panel and latency strip (task **4.4**).

**Staging check:** Pull `…/geolocation-service:staging` on a staging host (side-task **§3**); open `/dev/test` there. Local work stays on Rancher Desktop.
