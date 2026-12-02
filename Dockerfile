# Multi-stage Dockerfile for AfterSpent (Java 25 LTS + PostgreSQL)
# Ready for Render.com, Railway, Fly.io, Koyeb, or local Docker

FROM eclipse-temurin:25-jdk AS builder
WORKDIR /app

COPY lib ./lib
COPY src ./src

RUN mkdir -p build/classes && \
    javac -cp "lib/*" -d build/classes $(find src/main/java -name "*.java")

FROM eclipse-temurin:25-jre
WORKDIR /app

COPY --from=builder /app/build/classes ./build/classes
COPY lib ./lib
COPY web ./web
COPY sql ./sql

# Ensure uploads folder exists for custom profile stickers
RUN mkdir -p web/assets/uploads

ENV PORT=8080
ENV BIND_HOST=0.0.0.0
EXPOSE 8080

CMD ["java", "-cp", "build/classes:lib/*", "com.afterspent.ApiServer"]
