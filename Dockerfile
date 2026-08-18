# App image only. Photon planet data is not included — see docker-compose.yml.
# GeoLite2 .mmdb files are downloaded here at build time (not copied from the host).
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
ENV PHOTON_BASE_URL=http://photon:2322
ENTRYPOINT ["java", "-jar", "app.jar"]
