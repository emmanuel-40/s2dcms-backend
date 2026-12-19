# Build stage
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /app
COPY pom.xml .
COPY src ./src
RUN mvn clean package -DskipTests

# Run stage
FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /app/target/*.jar app.jar
EXPOSE 8080
# Pin the container clock to UTC. Timestamps are written with LocalDateTime.now(); without this the
# value depends on the host's TZ, and it is then mis-serialised as local time by Jackson (see
# JacksonUtcConfig). Fixing the clock here makes the stored value UTC everywhere, deterministically.
ENV TZ=UTC
#
# Container sizing. Render's free tier provides 512MB RAM and a 0.1 shared CPU.
#
# Heap is capped below 75% to leave room for non-heap (metaspace, code cache, direct buffers,
# thread stacks). The previous 75% heap left only ~128MB for non-heap and could OOM-kill the
# container under load. Metaspace is capped generously (Spring/Hibernate load many classes).
#
# UseSerialGC suits a single small CPU. Small thread stacks + bounded pools (see
# application-prod.properties) reduce native-memory overhead. ExitOnOutOfMemoryError makes a true
# heap OOM fail fast so Render restarts cleanly.
ENTRYPOINT ["java", "-Duser.timezone=UTC", "-XX:MaxRAMPercentage=45", "-XX:InitialRAMPercentage=20", "-XX:MaxMetaspaceSize=160m", "-XX:ReservedCodeCacheSize=48m", "-Xss256k", "-XX:+UseSerialGC", "-XX:+ExitOnOutOfMemoryError", "-XX:+HeapDumpOnOutOfMemoryError", "-XX:HeapDumpPath=/tmp", "-jar", "app.jar"]
