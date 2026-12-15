FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY java-lucene/pom.xml java-lucene/pom.xml
COPY java-lucene/src java-lucene/src
RUN mvn -q -f java-lucene/pom.xml -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /workspace/java-lucene/target/hust-search.jar /app/hust-search.jar
COPY deploy/opensearch /app/deploy/opensearch
ENTRYPOINT ["java", "-jar", "/app/hust-search.jar", "bootstrap-and-serve", "7070"]
