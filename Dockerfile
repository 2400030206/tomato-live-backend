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
ENTRYPOINT ["java", "-jar", "app.jar"]
