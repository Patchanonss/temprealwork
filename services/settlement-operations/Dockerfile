FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
COPY pom.xml .
COPY src src
RUN mvn -B -DskipTests package

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /src/target/settlement-operations-0.1.0.jar app.jar
ENV SETTLEMENT_BIND=0.0.0.0
EXPOSE 8087
ENTRYPOINT ["java", "-jar", "app.jar"]
