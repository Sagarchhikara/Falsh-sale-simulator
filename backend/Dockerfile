FROM eclipse-temurin:21-jdk AS build
WORKDIR /app
COPY .mvn .mvn
COPY mvnw pom.xml ./
# Downloaded before the source is copied, so code changes don't download everything again.
RUN ./mvnw -B -ntp -q dependency:go-offline
COPY src src
# Tests need Docker, which isn't available inside an image build. Run them with ./mvnw test.
RUN ./mvnw -B -ntp -q package -DskipTests

FROM eclipse-temurin:21-jre
COPY --from=build /app/target/backend-*.jar /app.jar
USER 1000
ENTRYPOINT ["java", "-jar", "/app.jar"]
