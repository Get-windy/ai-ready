FROM python:3.11-slim

WORKDIR /app
COPY proxy.py .

# 7890 = HTTP CONNECT 代理；7891 = 健康检查（管理端 fetch /health）
EXPOSE 7890 7891
CMD ["python", "proxy.py"]
