# syntax=docker/dockerfile:1

# ---- build stage: compile and package from source ----
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
# Cache dependencies first (only re-runs when the build files change).
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN ./mvnw -B -ntp -q dependency:go-offline
# Then build.
COPY src ./src
RUN ./mvnw -B -ntp -q -DskipTests package

# ---- run stage: slim JRE with a non-root user ----
FROM eclipse-temurin:21-jre AS run
WORKDIR /app
RUN useradd -r -u 1001 chrono
COPY --from=build /src/target/chronoforge-*.jar app.jar
USER chrono
EXPOSE 8080
# Virtual threads + container-aware heap sizing.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]
