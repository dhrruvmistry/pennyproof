# docker build --target server .   one of the five real servers
# docker build --target live .     the website with its simulated clusters
FROM node:22-alpine AS web
WORKDIR /web
COPY web/package.json web/package-lock.json ./
RUN npm ci
COPY web ./
ARG VITE_LIVE_URL
RUN npm run build

FROM eclipse-temurin:21-jdk AS java
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle gradle
COPY core core
COPY sim sim
COPY server server
COPY live live
RUN ./gradlew --no-daemon -q :server:installDist :live:installDist

FROM eclipse-temurin:21-jre AS base
RUN useradd --system --uid 10001 penny && mkdir /data && chown penny /data
WORKDIR /app
USER penny
ENV JAVA_OPTS="-XX:MaxRAMPercentage=70"

FROM base AS server
COPY --from=java /src/server/build/install/server .
VOLUME /data
ENTRYPOINT ["bin/server"]

FROM base AS live
COPY --from=java /src/live/build/install/live .
COPY --from=web /web/dist web
ENV WEB_DIR=/app/web PORT=7070
EXPOSE 7070
ENTRYPOINT ["bin/live"]
