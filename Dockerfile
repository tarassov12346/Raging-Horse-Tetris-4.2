# ==============================================================================
# Этап 1: Сборка игрового ядра
# ==============================================================================
FROM maven:3.9.6-eclipse-temurin-21 AS build
WORKDIR /app

COPY pom.xml ./
RUN mvn dependency:go-offline -B

COPY src ./src
RUN mvn clean package -DskipTests

# ==============================================================================
# Этап 2: Финальный рантайм (Playwright v1.30.0-focal + чистая Java 21)
# ==============================================================================
FROM mcr.microsoft.com/playwright:v1.30.0-focal
WORKDIR /app

ENV DEBIAN_FRONTEND=noninteractive

RUN apt-get update && apt-get install -y \
    zip \
    wget \
    curl \
    && rm -rf /var/lib/apt/lists/*

COPY --from=build /opt/java/openjdk /opt/java/openjdk

ENV JAVA_HOME=/opt/java/openjdk
ENV PATH=$JAVA_HOME/bin:$PATH

# Браузеры уже вшиты в базовый образ Playwright
ENV PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1

COPY --from=build /app/target/Raging-Horse-Tetris-4.2-0.0.1-SNAPSHOT.jar app.jar

RUN zip -d app.jar BOOT-INF/lib/slf4j-simple-*.jar || true

# Оставляем только каталог заглушек для первого матча (папка shots больше не нужна)
RUN mkdir -p /app/src/main/resources/static/mongoPrepareShots && \
    chmod -R 777 /app/src/main/resources/static

EXPOSE 8080 5701

# Убрали --shotsPath и несуществующий пакет sun.indigo.ch, заменили ZGC на G1GC для экономии RAM в Codespaces
ENTRYPOINT ["java", \
            "-XX:+UseContainerSupport", \
            "-XX:+UseG1GC", \
            "--add-modules", "java.se", \
            "--add-exports", "java.base/jdk.internal.ref=ALL-UNNAMED", \
            "--add-opens", "java.base/java.lang=ALL-UNNAMED", \
            "--add-opens", "java.base/sun.nio.ch=ALL-UNNAMED", \
            "--add-opens", "java.base/sun.nio.cs=ALL-UNNAMED", \
            "--add-opens", "java.base/sun.security.action=ALL-UNNAMED", \
            "--add-opens", "java.base/sun.util.calendar=ALL-UNNAMED", \
            "--add-opens", "java.management/sun.management=ALL-UNNAMED", \
            "--add-opens", "jdk.management/com.sun.management.internal=ALL-UNNAMED", \
            "-jar", "app.jar", \
            "--mongoPrepareShotsPath=/app/src/main/resources/static/mongoPrepareShots/"]
