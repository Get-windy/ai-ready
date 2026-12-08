# 多阶段构建 Dockerfile
# 阶段1: 构建阶段
FROM node:18-alpine AS builder

# 设置工作目录
WORKDIR /app

# pnpm 版本必须与根 package.json 的 packageManager 一致：
# 装最新版会把 lockfile 升级到新格式，导致 --frozen-lockfile 失败。
RUN npm install -g pnpm@8.15.0

# workspace 依赖分散在各子包的 package.json，逐层 COPY 收益低且容易漏；
# 直接整体复制（构建上下文已由 .dockerignore 精简掉 node_modules 等）
COPY . .

# npm 依赖源可覆盖：国内部署传
#   --build-arg NPM_REGISTRY=https://registry.npmmirror.com
# 默认官方源，不影响国际部署。
ARG NPM_REGISTRY=https://registry.npmjs.org
ENV npm_config_registry=${NPM_REGISTRY}
# workspace 里 print-client 依赖 electron，其 postinstall 会从 GitHub 下载上百 MB
# 二进制，国内极慢甚至挂死；而本镜像只构建 pc-admin，用不到 electron。跳过下载。
ENV ELECTRON_SKIP_BINARY_DOWNLOAD=1

# imagemin 链的 native 依赖（pngquant-bin 等）在 postinstall 会先试下载预编译包，
# 国内下载失败后回退本地编译；alpine 缺 libpng-dev 与工具链就直接 exit 1。
# 这些只装在 builder 阶段，不进最终 nginx 镜像。apk 源换阿里云（ECS 内网快）。
RUN sed -i 's/dl-cdn.alpinelinux.org/mirrors.aliyun.com/g' /etc/apk/repositories \
    && apk add --no-cache build-base libpng-dev zlib-dev autoconf automake libtool pkgconfig

# 安装依赖
# --ignore-scripts：imagemin 链的 pngquant-bin/gifsicle/jpegtran-bin 在 postinstall
# 会先试从 GitHub 下载预编译包，国内失败后回退本地编译，缺库就 exit 1 拖垮整个安装。
# 本镜像只构建 pc-admin，用不到这些图片压缩工具；esbuild/sharp 等现代包靠
# optionalDependencies 分发平台二进制，不依赖 postinstall，跳过是安全的。
RUN pnpm install --frozen-lockfile --ignore-scripts

# 设置环境变量
ARG VITE_APP_ENV=production
ENV VITE_APP_ENV=${VITE_APP_ENV}

# 构建应用：管理端 + 推广伙伴门户。pnpm workspace 的各端产物在 apps/<dir>/dist，
# 根目录不会聚合出 dist（曾用 pnpm run build → build:all 构建全部 6 个端，既慢又与下面的 COPY 路径不匹配）。
RUN pnpm --filter ai-ready-admin build
# 伙伴门户挂在现有前端的 /partner/ 子路径；base 必须与 nginx location 一致
RUN VITE_BASE=/partner/ pnpm --filter partner-portal build

# 阶段2: Nginx服务阶段
FROM nginx:alpine AS production

# 版本信息：构建期写入静态文件，供 /version 端点返回真实值
# （原 nginx 配置里的 $VERSION 等不是 nginx 变量，返回值恒为空）
ARG APP_VERSION=dev
ARG BUILD_TIME=unknown

# 复制构建产物到Nginx目录（路径必须与上面 --filter 构建的 app 一致）
COPY --from=builder /app/apps/pc-admin/dist /usr/share/nginx/html
COPY --from=builder /app/apps/partner-portal/dist /usr/share/nginx/html/partner

RUN printf '{"version":"%s","build_time":"%s","environment":"production"}\n' \
        "$APP_VERSION" "$BUILD_TIME" > /usr/share/nginx/html/version.json

# 复制Nginx配置（安全头单独成文件，供各 location include）
COPY nginx.conf /etc/nginx/nginx.conf
COPY nginx.default.conf /etc/nginx/conf.d/default.conf
# default.conf 通过 `include /etc/nginx/app-locations.conf` 引入业务 location；
# 此前漏了这一步，镜像单独运行（未挂载宿主机 ./nginx）时 nginx 会因找不到该文件启动失败。
COPY nginx-app-locations.conf /etc/nginx/app-locations.conf
COPY nginx-security-headers.conf /etc/nginx/conf.d/security-headers.conf

# 复制健康检查脚本
COPY healthcheck.sh /usr/local/bin/healthcheck.sh
RUN chmod +x /usr/local/bin/healthcheck.sh

# 创建非root用户
RUN addgroup -g 1001 -S appgroup && \
    adduser -u 1001 -S appuser -G appgroup

# 更改Nginx文件权限
RUN chown -R appuser:appgroup /var/cache/nginx && \
    chown -R appuser:appgroup /var/log/nginx && \
    chown -R appuser:appgroup /etc/nginx/conf.d

# 切换用户
USER appuser

# 暴露端口（443 由 nginx.default.conf 监听；证书通过 compose 挂载提供）
EXPOSE 80 443

# 健康检查
HEALTHCHECK --interval=30s --timeout=3s --start-period=5s --retries=3 \
  CMD /usr/local/bin/healthcheck.sh || exit 1

# 启动Nginx
CMD ["nginx", "-g", "daemon off;"]

# 阶段3: 开发阶段（可选）
FROM node:18-alpine AS development

# 设置工作目录
WORKDIR /app

# 复制包管理文件
COPY package.json pnpm-lock.yaml ./
COPY pnpm-workspace.yaml ./

# 安装 pnpm
RUN npm install -g pnpm

# 安装依赖（包括开发依赖）
RUN pnpm install --frozen-lockfile

# 复制源代码
COPY . .

# 暴露端口
EXPOSE 5173

# 启动开发服务器
CMD ["pnpm", "run", "dev"]