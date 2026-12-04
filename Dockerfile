# 后端镜像（生产）
# 前端由 frontend/Dockerfile 单独构建为 nginx 镜像，不再塞进后端容器 ——
# 原先把 pc-admin/dist 拷到 /app/static 是无效的：后端 jar 外目录不在 classpath，
# 未配 static-locations 时根本不会被 serve。

# ── 后端构建阶段 ──
FROM maven:3.9-eclipse-temurin-17-alpine AS backend-builder
WORKDIR /app
# 复制所有 pom.xml 用于依赖缓存（仅 pom 层，源码变更后此层可复用）
COPY backend/pom.xml ./backend/
COPY backend/core/pom.xml ./backend/core/
COPY backend/core/base/core-base/pom.xml ./backend/core/base/core-base/
COPY backend/core/base/core-test-support/pom.xml ./backend/core/base/core-test-support/
COPY backend/core/api/core-api/pom.xml ./backend/core/api/core-api/
COPY backend/core/agent/core-agent/pom.xml ./backend/core/agent/core-agent/
COPY backend/core/platform/core-platform/pom.xml ./backend/core/platform/core-platform/
COPY backend/core/notification/core-notification/pom.xml ./backend/core/notification/core-notification/
COPY backend/core/payment/pom.xml ./backend/core/payment/
COPY backend/core/payment/core-payment/pom.xml ./backend/core/payment/core-payment/
COPY backend/erp/pom.xml ./backend/erp/
COPY backend/erp/erp-stock/pom.xml ./backend/erp/erp-stock/
COPY backend/erp/erp-purchase/pom.xml ./backend/erp/erp-purchase/
COPY backend/erp/erp-sales/pom.xml ./backend/erp/erp-sales/
COPY backend/erp/erp-partner/pom.xml ./backend/erp/erp-partner/
COPY backend/erp/erp-pricing/pom.xml ./backend/erp/erp-pricing/
COPY backend/erp/erp-finance/pom.xml ./backend/erp/erp-finance/
COPY backend/erp/erp-supplier-portal/pom.xml ./backend/erp/erp-supplier-portal/
COPY backend/erp/erp-printing/pom.xml ./backend/erp/erp-printing/
COPY backend/erp/erp-observability/pom.xml ./backend/erp/erp-observability/
COPY backend/erp/erp-budget/pom.xml ./backend/erp/erp-budget/
COPY backend/erp/erp-mall/pom.xml ./backend/erp/erp-mall/
COPY backend/erp/erp-marketing/pom.xml ./backend/erp/erp-marketing/
COPY backend/erp/erp-fixed-asset/pom.xml ./backend/erp/erp-fixed-asset/
COPY backend/crm/pom.xml ./backend/crm/
COPY backend/wms/pom.xml ./backend/wms/
COPY backend/dms/pom.xml ./backend/dms/
COPY backend/hr/pom.xml ./backend/hr/
COPY backend/hr/hr-base/pom.xml ./backend/hr/hr-base/
COPY backend/agreement/pom.xml ./backend/agreement/
COPY backend/tests/pom.xml ./backend/tests/
# Maven 依赖源可覆盖：国内部署 Maven Central 很慢，传
#   --build-arg MAVEN_MIRROR_URL=https://maven.aliyun.com/repository/public
# 默认空 = 仍用 Maven Central，不影响国际部署。
ARG MAVEN_MIRROR_URL=""
RUN if [ -n "$MAVEN_MIRROR_URL" ]; then \
      mkdir -p /root/.m2 && \
      printf '<settings><mirrors><mirror><id>custom</id><mirrorOf>central</mirrorOf><url>%s</url></mirror></mirrors></settings>\n' "$MAVEN_MIRROR_URL" > /root/.m2/settings.xml; \
    fi
WORKDIR /app/backend
RUN mvn dependency:go-offline -B -q || true
COPY backend/ .
RUN mvn clean package -DskipTests -B -q -Dfile.encoding=UTF-8

# ── 运行阶段 ──
FROM eclipse-temurin:17-jre-alpine
WORKDIR /app
RUN addgroup -S app && adduser -S app -G app
COPY --from=backend-builder /app/backend/core/api/core-api/target/*-exec.jar app.jar
# 上传目录：容器内需可写，且由 compose 挂卷持久化（否则重建即丢文件）
RUN mkdir -p /app/uploads && chown -R app:app /app/uploads
# 统一日志根（app.log.root 的 prod 默认值）：进程以 USER app 运行，父目录 /app 归 root，
# 不预建并 chown，应用启动时 Files.createDirectories("/app/log") 会因权限被拒；
# compose 的 logs-data 卷首次挂载会继承这里的属主。
RUN mkdir -p /app/log && chown -R app:app /app/log
# 生产必须显式指定 profile：不设会回落到 application.yml 的默认 dev，
# 把调试台、DEBUG 日志、Flyway out-of-order 一并带进生产。
ENV SPRING_PROFILES_ACTIVE=prod
USER app
# 端口必须与 application*.yml 的 server.port 一致（5655）。
# 历史问题：这里写 8080 而应用听 5655，导致容器永远 unhealthy、nginx 反代打不通。
EXPOSE 5655
HEALTHCHECK --interval=30s --timeout=5s --retries=3 \
  CMD wget -qO- http://localhost:5655/actuator/health || exit 1
# JVM 参数**必须可调** —— 原先写死 `-Xmx512m`：对一个 3708 个 Java 文件、522 张表的
# Spring Boot 应用太紧（光启动加载 bean 就吃紧，遇到大查询直接 OOM）。
#
# 默认给 2g（而不是更大），理由不是"够用了"，而是**同机还有 PostgreSQL**：
# 堆吃多了会把 PG 的页缓存挤掉，症状是"数据库变慢，但看起来像后端慢" —— 极难定位。
# 部署方按机器规格用 JAVA_OPTS 覆盖即可（compose 里已透传同名环境变量）。
ENV JAVA_OPTS="-Xmx2g -XX:+UseG1GC"
# 用 exec 让 java 成为 PID 1：容器 stop 时 SIGTERM 能直接送达 JVM，
# 走正常关闭（Spring 的优雅停机、连接池释放），而不是等到宽限期被 SIGKILL。
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]
