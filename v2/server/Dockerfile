# The Ski-In 2 server. Build from the repo root, because the edit service uses tools/ai and the site maps:
#   docker build -f v2/server/Dockerfile -t skiin2 .
# or with Fly:  fly deploy --config v2/server/fly.toml --dockerfile v2/server/Dockerfile .
FROM python:3.12-slim
RUN pip install --no-cache-dir anthropic
WORKDIR /srv
COPY tools/ai tools/ai
COPY tools/sitedoc tools/sitedoc
COPY data-sources/sitedocs/heights data-sources/sitedocs/heights
COPY data-sources/ai data-sources/ai
COPY app/src/main/assets/sitedoc app/src/main/assets/sitedoc
COPY app/src/main/assets/planets/models.bin app/src/main/assets/planets/models.bin
COPY v2/app/src/main/assets/sites/sites.bin v2/app/src/main/assets/sites/sites.bin
COPY v2/server v2/server
ENV SKIIN_ROOT=/srv DATA_DIR=/data PORT=8080 PYTHONUNBUFFERED=1
EXPOSE 8080
CMD ["python", "-I", "-X", "utf8", "v2/server/server.py"]
