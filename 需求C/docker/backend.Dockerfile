FROM maven:3.9.9-eclipse-temurin-17 AS build
WORKDIR /src
COPY pom.xml .
COPY main main
COPY frontend frontend
RUN mvn -B -ntp package
FROM eclipse-temurin:17-jre-noble
LABEL org.opencontainers.image.source="https://github.com/sjj124390/-"
WORKDIR /app
COPY --from=build /src/target/online-shopping-backend-c-1.0.0.jar app.jar
USER 10001
ENTRYPOINT ["java","-jar","/app/app.jar"]
