FROM maven:3.9.11-eclipse-temurin-17 AS build
WORKDIR /app
COPY pom.xml .
COPY src ./src
RUN printf '<settings><mirrors><mirror><id>gcs-asia</id><name>Google Maven Central Asia</name><url>https://maven-central-asia.storage-download.googleapis.com/maven2/</url><mirrorOf>central</mirrorOf></mirror></mirrors></settings>\n' > /tmp/settings-asia.xml \
 && printf '<settings><mirrors><mirror><id>gcs-us</id><name>Google Maven Central US</name><url>https://maven-central.storage-download.googleapis.com/maven2/</url><mirrorOf>central</mirrorOf></mirror></mirrors></settings>\n' > /tmp/settings-us.xml \
 && (mvn -B -s /tmp/settings-asia.xml clean package -DskipTests \
     || mvn -B -U -s /tmp/settings-us.xml clean package -DskipTests \
     || mvn -B -U clean package -DskipTests)

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /app/target/finance-backend-1.0.0.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
