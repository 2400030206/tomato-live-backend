FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY pom.xml .
COPY src/main src/main
RUN --mount=type=cache,target=/root/.m2 mvn -B -ntp -DskipTests package

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S tomato && adduser -S -G tomato tomato
WORKDIR /app
COPY --from=build /workspace/target/tomato-live.jar app.jar
USER tomato
EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=5s --start-period=25s --retries=12 \
  CMD wget -q -O /dev/null http://127.0.0.1:8080/swagger-ui/index.html || exit 1
ENTRYPOINT ["java", "-jar", "app.jar"]
