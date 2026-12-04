FROM python:3.11-slim

WORKDIR /app

# 安装依赖
# 依赖源可覆盖：国内部署时 PyPI 官方源常只有几 kB/s，传
#   --build-arg PIP_INDEX_URL=https://mirrors.aliyun.com/pypi/simple/
# 走内网镜像（阿里云 ECS 访问 mirrors.aliyun.com 免流量）。默认仍为官方源。
ARG PIP_INDEX_URL=https://pypi.org/simple
ARG PIP_TRUSTED_HOST=pypi.org
COPY requirements.txt .
RUN pip install --no-cache-dir -i ${PIP_INDEX_URL} --trusted-host ${PIP_TRUSTED_HOST} -r requirements.txt

# 复制应用代码
COPY . .

# 暴露API端口
EXPOSE 9800

# 默认以守护进程模式运行
CMD ["python", "main.py", "--mode", "daemon"]
