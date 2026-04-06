FROM eclipse-temurin:21-jre-alpine

RUN apk add --no-cache curl

EXPOSE 8080/tcp

COPY target/vendor-emulator-*.jar /deployments/vendor-emulator.jar

ENTRYPOINT ["java", "-jar", "/deployments/vendor-emulator.jar"]
