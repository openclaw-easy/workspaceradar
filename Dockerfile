# The whole product as one image: the React bundle is served by the Spring Boot jar from the
# same origin as the API and the OAuth callback, which is what the session cookie
# (__Host-, SameSite=Lax) and SameOriginWriteFilter assume. See infra/aws/README.md.
#
#   docker build -t licence-reclamation .

# ---- 1. frontend bundle --------------------------------------------------------------------
FROM node:22-bookworm-slim AS frontend
WORKDIR /src/frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/ ./
RUN npm run build

# ---- 2. the jar, with that bundle in it -----------------------------------------------------
FROM eclipse-temurin:21-jdk AS backend
WORKDIR /src/backend
# Wrapper and build scripts first, so dependency downloads cache across source-only changes.
COPY backend/gradlew backend/settings.gradle.kts backend/build.gradle.kts ./
COPY backend/gradle ./gradle
RUN ./gradlew --no-daemon -q dependencies > /dev/null
COPY backend/src ./src
COPY --from=frontend /src/frontend/dist /src/frontend/dist
# The bundle is already built above: skip the npm step, keep the copy into the jar.
RUN ./gradlew --no-daemon bootJar -x buildFrontend \
 && find build/libs -name '*.jar' ! -name '*-plain.jar' -exec cp {} /app.jar \; \
 && jar tf /app.jar | grep -q '^BOOT-INF/classes/static/index.html$'

# ---- 3. runtime ----------------------------------------------------------------------------
FROM eclipse-temurin:21-jre
RUN groupadd --system app && useradd --system --gid app --home /app app
COPY --from=backend /app.jar /app/app.jar
USER app
EXPOSE 8080
# Container memory, not host memory, sizes the heap.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
