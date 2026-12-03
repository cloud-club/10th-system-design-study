FROM grafana/k6:1.3.0 AS k6
FROM python:3.12-slim
COPY --from=k6 /usr/bin/k6 /usr/local/bin/k6
WORKDIR /app
COPY server.py .
COPY scripts ./scripts
USER 65534
ENV HOME=/tmp K6_NO_USAGE_REPORT=true
CMD ["python", "-u", "server.py"]
