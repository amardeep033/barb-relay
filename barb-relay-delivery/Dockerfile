# Build from the repository root so the reactor can resolve Contracts and the parent POM.
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY pom.xml ./
COPY barb-relay-contracts/ barb-relay-contracts/
COPY barb-relay-core/ barb-relay-core/
COPY barb-relay-delivery/ barb-relay-delivery/
RUN --mount=type=cache,target=/root/.m2,sharing=locked mvn -B -pl barb-relay-delivery -am package -DskipTests
RUN curl -fsSL --retry 3 -o /otel-agent.jar \
    https://repo.maven.apache.org/maven2/io/opentelemetry/javaagent/opentelemetry-javaagent/2.33.1/opentelemetry-javaagent-2.33.1.jar \
    && echo 'e43a270df53c6f423e0ab157be9c27ccc01d5dc3232e162fe54777573db2f149  /otel-agent.jar' | sha256sum -c -

FROM eclipse-temurin:21-jre-jammy
RUN apt-get update && apt-get upgrade -y && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 10001 barbrelay && useradd --uid 10001 --gid barbrelay --no-create-home barbrelay
WORKDIR /app
COPY --from=build /workspace/barb-relay-delivery/target/barb-relay-delivery-0.0.1-SNAPSHOT.jar app.jar
COPY --from=build /otel-agent.jar /opt/otel/agent.jar
USER 10001:10001
EXPOSE 8082 9082 9092
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
