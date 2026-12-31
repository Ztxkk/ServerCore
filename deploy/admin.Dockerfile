# Image of the administration service. Build it from the root of the repository:
#   docker build -f deploy/admin.Dockerfile -t servercore-admin .
ARG JAR_SOURCE=build

FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY . .
RUN sh ./gradlew --no-daemon :servercore-admin:shadowJar && cp servercore-admin/build/libs/ServerCore-*-admin.jar /admin.jar

# JAR_SOURCE=prebuilt uses deploy/admin.jar instead. For small machines, because the build needs about 3 GB of memory.
FROM scratch AS prebuilt
COPY deploy/admin.jar /admin.jar

FROM ${JAR_SOURCE} AS jar

FROM eclipse-temurin:25-jre
COPY --from=jar /admin.jar /opt/servercore/admin.jar
# Overridden in compose.yml, so that the mounted configuration belongs to the right user.
USER 10001:10001
WORKDIR /config
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-XX:+ExitOnOutOfMemoryError", "-jar", "/opt/servercore/admin.jar"]
CMD ["/config"]
HEALTHCHECK --interval=15s --timeout=5s --start-period=40s --retries=4 \
  CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/8080 && printf 'GET /healthz HTTP/1.0\\r\\n\\r\\n' >&3 && grep -q '^OK' <&3"]
