FROM eclipse-temurin:25-jdk-noble AS build
WORKDIR /app
COPY gradlew settings.gradle build.gradle ./
COPY gradle ./gradle
COPY src/main ./src/main
ARG MAVEN_CENTRAL_MIRROR
RUN --mount=type=cache,target=/root/.gradle ./gradlew --no-daemon bootJar \
    && java -Djarmode=tools -jar build/libs/bot.jar extract --destination runtime

ARG TARGETARCH
# The Java driver bundle normally contains Node.js binaries for every supported OS and architecture.
RUN set -eu; \
    case "$TARGETARCH" in \
        amd64) platform=linux ;; \
        arm64) platform=linux-arm64 ;; \
        *) echo "Unsupported Playwright architecture: $TARGETARCH" >&2; exit 1 ;; \
    esac; \
    set -- /app/runtime/lib/driver-bundle-*.jar; \
    test "$#" -eq 1; \
    bundle="$1"; \
    staging=$(mktemp -d); \
    (cd "$staging" && jar --extract --file "$bundle" META-INF "driver/$platform/"); \
    test -f "$staging/driver/$platform/node"; \
    jar --create --no-manifest --file "$bundle" -C "$staging" .; \
    rm -rf "$staging"

FROM eclipse-temurin:25-jre-noble
WORKDIR /app
ENV PLAYWRIGHT_BROWSERS_PATH=/ms-playwright PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1
COPY --from=build /app/runtime/lib ./runtime/lib
# Serve the packaged noVNC static client through websockify, without noVNC's standalone server dependencies.
RUN set -eu; \
    apt-get update; \
    apt-get install -y --no-install-recommends libc6 libc-bin locales libatomic1 openbox websockify x11vnc xauth xvfb; \
    staging=$(mktemp -d); \
    chown _apt "$staging"; \
    (cd "$staging" && apt-get download novnc && dpkg-deb --extract ./*.deb .); \
    mv "$staging/usr/share/novnc" /usr/share/novnc; \
    mv "$staging/usr/share/doc/novnc" /usr/share/doc/novnc; \
    rm -rf "$staging"; \
    java -cp 'runtime/lib/*' com.microsoft.playwright.CLI install --with-deps --no-shell chromium; \
    for package in libc6 libc-bin locales; do \
        version=$(dpkg-query -W -f='${Version}' "$package"); \
        if ! dpkg --compare-versions "$version" ge 2.39-0ubuntu8.13; then \
            echo "$package $version does not include the Ubuntu Noble fix for CVE-2026-136270" >&2; \
            exit 1; \
        fi; \
    done; \
    chmod -R a+rX /ms-playwright; \
    rm -rf /var/lib/apt/lists/*; \
    useradd --create-home bot; \
    install -d -m 0700 -o bot -g bot /app/data
COPY --from=build /app/runtime/bot.jar ./runtime/bot.jar
COPY --chmod=755 docker-auth.sh /usr/local/bin/bot-docker-auth
USER bot
ENTRYPOINT ["java","-jar","runtime/bot.jar"]
