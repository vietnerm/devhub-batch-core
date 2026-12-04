# Image chạy fat-jar của dự án batch export (build: mvn clean package trước)
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY target/*.jar app.jar
# CLI của lõi: migrate / add / daemon …
ENTRYPOINT ["java", "-jar", "app.jar"]
