FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY backend/pom.xml .
RUN mvn -q -B dependency:go-offline
COPY backend/src/main ./src/main
RUN mvn -q -B package -Dmaven.test.skip=true

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --no-create-home app
COPY --from=build /src/target/backend-*.jar app.jar
USER app
CMD ["java", "-XX:MaxRAMPercentage=70", "-jar", "app.jar"]
