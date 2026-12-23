FROM maven:3.9-eclipse-temurin-17-alpine AS build
WORKDIR /app
COPY pom.xml .
COPY src ./src
RUN mvn package -DskipTests

FROM eclipse-temurin:17-jre-alpine
RUN addgroup -g 1000 obsinet && adduser -D -u 1000 -G obsinet obsinet && mkdir /data && chown obsinet:obsinet /data
COPY --from=build /app/target/Obsinet-1.0.jar /app/obsinet.jar
USER obsinet
# .env and data.db are read from the working directory, so everything to keep lives here.
WORKDIR /data
VOLUME /data
EXPOSE 8889
CMD ["java", "-jar", "/app/obsinet.jar"]
