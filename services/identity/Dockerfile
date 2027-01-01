FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN sed -i 's/\r$//' mvnw && chmod +x mvnw && ./mvnw -q -DskipTests dependency:go-offline
COPY src src
COPY migrations migrations
RUN ./mvnw -q -DskipTests package

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S app && adduser -S -G app app
WORKDIR /app
COPY --from=build --chown=app:app /src/target/identity-0.1.0.jar /app/identity.jar
COPY --from=build --chown=app:app /src/migrations /app/migrations
ENV MIGRATIONS_DIR=migrations
USER app
EXPOSE 8082
ENTRYPOINT ["java", "-jar", "/app/identity.jar"]
