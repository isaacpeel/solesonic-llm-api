FROM eclipse-temurin:25.0.1_8-jre-noble

WORKDIR /app

# Logging directory
RUN mkdir -p /var/log/solesonic-llm-api
VOLUME /var/log/solesonic-llm-api

COPY target/*.jar app.jar

EXPOSE 8080

# Run without SSL profile - TLS is terminated at nginx.
# --enable-native-access: the Unleash SDK evaluates flags in a native engine (yggdrasil) through the FFM API.
ENTRYPOINT ["java", "-Djava.net.preferIPv4Stack=true", "--enable-native-access=ALL-UNNAMED", "-jar", "/app/app.jar"]
