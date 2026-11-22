# 构建阶段只负责编译，最终镜像不包含 Maven 缓存和源码。
FROM maven:3.9.11-eclipse-temurin-17 AS build
WORKDIR /workspace
COPY pom.xml ./
RUN --mount=type=cache,target=/root/.m2 mvn -B -ntp dependency:go-offline
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 mvn -B -ntp -DskipTests package

FROM eclipse-temurin:17-jre-alpine
WORKDIR /app
# wget 仅用于容器健康检查；使用非 root 用户运行应用。
RUN addgroup -S app && adduser -S -G app app
COPY --from=build /workspace/target/*.jar /app/app.jar
RUN mkdir -p /data/uploads /data/index && chown -R app:app /app /data
USER app
EXPOSE 8081
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -Dfile.encoding=UTF-8"
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
HEALTHCHECK --interval=15s --timeout=5s --start-period=90s --retries=5 \
  CMD wget -q -O /dev/null http://127.0.0.1:8081/api/index/status || exit 1
