FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN ./mvnw -q -DskipTests dependency:go-offline
COPY src src
COPY migrations migrations
RUN ./mvnw -q -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/target/identity-0.1.0.jar /app/identity.jar
COPY --from=build /src/migrations /app/migrations
ENV MIGRATIONS_DIR=migrations
EXPOSE 8082
ENTRYPOINT ["java", "-jar", "/app/identity.jar"]
