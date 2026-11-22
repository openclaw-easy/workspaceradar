# The whole product as one image: the React bundle is served by the Spring Boot jar from the
# same origin as the API and the OAuth callback, which is what the session cookie
# (__Host-, SameSite=Lax) and SameOriginWriteFilter assume. See infra/aws/README.md.
#
#   docker build -t licence-reclamation .
#
# Base images come from AWS's mirror of the Docker official images (public.ecr.aws/docker/library),
# not Docker Hub: same images, no Docker Hub pull-rate limits on a deploy, and Docker Hub pulls
# hung outright on the machine this was first built on. Anonymous pulls from public.ecr.aws are
# throttled per address too, so the deploy script and CI retry a failed build with the same images
# from mirror.gcr.io and then docker.io, substituting the registry on the fly; keep the FROM lines
# literal so Dependabot can read them.

# ---- 1. frontend bundle --------------------------------------------------------------------
FROM public.ecr.aws/docker/library/node:22-bookworm-slim AS frontend
WORKDIR /src/frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/ ./
RUN npm run build

# ---- 2. the jar, with that bundle in it -----------------------------------------------------
FROM public.ecr.aws/docker/library/eclipse-temurin:21-jdk AS backend
WORKDIR /src/backend
# Wrapper and build scripts first, so dependency downloads cache across source-only changes.
COPY backend/gradlew backend/settings.gradle.kts backend/build.gradle.kts ./
COPY backend/gradle ./gradle
RUN ./gradlew --no-daemon -q dependencies > /dev/null
COPY backend/src ./src
# The legal pages are rendered from docs/legal, which processResources copies in as ../docs/legal.
COPY docs/legal /src/docs/legal
COPY --from=frontend /src/frontend/dist /src/frontend/dist
# The bundle is already built above: skip the npm step, keep the copy into the jar.
# 2 GB for Gradle and the Kotlin compiler: Gradle's 512 MB default ran out compiling the backend on 2026-11-22
# (OutOfMemoryError in compileKotlin, twice, under amd64 emulation on the deploying Mac).
RUN ./gradlew --no-daemon -Dorg.gradle.jvmargs=-Xmx2g -Pkotlin.daemon.jvmargs=-Xmx2g bootJar -x buildFrontend \
 && find build/libs -name '*.jar' ! -name '*-plain.jar' -exec cp {} /app.jar \; \
 && jar tf /app.jar | grep -q '^BOOT-INF/classes/static/index.html$' \
 && jar tf /app.jar | grep -q '^BOOT-INF/classes/legal/privacy-policy.md$'

# ---- 3. runtime ----------------------------------------------------------------------------
FROM public.ecr.aws/docker/library/eclipse-temurin:21-jre
# uid/gid 999 pinned: the Lightsail host's data/sessions directory (docker-compose.yml) is owned by it,
# so a base-image change that shifted the next free system id must not silently lock the app out.
RUN groupadd --system --gid 999 app && useradd --system --uid 999 --gid app --home /app app
COPY --from=backend /app.jar /app/app.jar
USER app
EXPOSE 8080
# Container memory, not host memory, sizes the heap. 65%, not 75%: in a ~1 GB container (the
# 1100 MB limit on Lightsail, the 1024 MB Fargate task) that leaves ~360 MB for what lives outside
# the heap (metaspace, thread stacks, code cache, direct buffers, GC structures), which otherwise
# gets the container OOM-killed with no Java OutOfMemoryError to log.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=65 -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
