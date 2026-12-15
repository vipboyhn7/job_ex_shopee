FROM eclipse-temurin:25-jdk-noble AS build
WORKDIR /app
COPY gradlew settings.gradle build.gradle ./
COPY gradle ./gradle
COPY src/main ./src/main
ARG MAVEN_CENTRAL_MIRROR
RUN --mount=type=cache,target=/root/.gradle ./gradlew --no-daemon bootJar \
    && java -Djarmode=tools -jar build/libs/bot.jar extract --destination runtime

FROM eclipse-temurin:25-jre-noble
WORKDIR /app
ENV PLAYWRIGHT_BROWSERS_PATH=/ms-playwright PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1
RUN apt-get update && apt-get install -y --no-install-recommends libatomic1 novnc openbox websockify x11vnc xauth xvfb \
    && useradd --create-home bot && install -d -m 0700 -o bot -g bot /app/data
COPY --from=build /app/runtime/lib ./runtime/lib
RUN java -cp 'runtime/lib/*' com.microsoft.playwright.CLI install --with-deps chromium \
    && chmod -R a+rX /ms-playwright && rm -rf /var/lib/apt/lists/*
COPY --from=build /app/runtime/bot.jar ./runtime/bot.jar
COPY --chmod=755 docker-auth.sh /usr/local/bin/bot-docker-auth
USER bot
ENTRYPOINT ["java","-jar","runtime/bot.jar"]
