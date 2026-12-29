FROM maven:3.9-eclipse-temurin-17@sha256:1a352420f7aba21f5ad08df31bab55f74c013fb491f1ae8ab1dd7ff9ed698584 AS build
WORKDIR /app
COPY pom.xml .
# Cachujeme jen skutečné závislosti projektu (dependency:go-offline zbytečně
# stahuje celý strom pluginů a při změně pom.xml se může táhnout mnoho minut).
RUN mvn -B -Dmaven.artifact.threads=16 dependency:resolve
COPY src ./src
# Unit testy běží při buildu image (crash odhalí vadný obraz dřív, než se nasadí);
# integrační *.IT testy (Testcontainers) běží jen přes ./mvnw.sh verify.
RUN mvn -B -Dmaven.artifact.threads=16 package

FROM eclipse-temurin:17-jre@sha256:710c41adfe43db895d5cdc41b78f2b0764223c33c6042a990e4522c317097754
WORKDIR /app
RUN groupadd -g 10001 appuser \
    && useradd -g appuser -u 10001 -m appuser \
    && apt-get update && apt-get install -y --no-install-recommends wget \
    && rm -rf /var/lib/apt/lists/*
COPY --from=build /app/target/app.jar app.jar
# Doplní AppRole credentials z volumu vault-approle, pokud nejsou v env — viz entrypoint.sh
COPY entrypoint.sh /entrypoint.sh
RUN chmod +x /entrypoint.sh
USER appuser
EXPOSE 8080
ENTRYPOINT ["/entrypoint.sh"]
