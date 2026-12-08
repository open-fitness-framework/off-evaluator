FROM software-factory-job:latest
USER root
# off-evaluator is built with Java: the factory builds and tests with JDK 21 (minimum version). CI also tests on 25.
# Integration tests use embedded PostgreSQL (no Docker daemon in the job); later features add packages here if they need any.
RUN apt-get update && apt-get install -y --no-install-recommends openjdk-21-jdk-headless && rm -rf /var/lib/apt/lists/*
USER pwuser
