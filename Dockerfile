# ---- build
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src src
RUN mvn -q -B package

# ---- run
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/target/airdata.jar /app/airdata.jar
ENV DATA_DIR=/data \
    PORT=8080 \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xss512k -Djava.awt.headless=true"
EXPOSE 8080
CMD ["java", "-jar", "/app/airdata.jar", "web"]
