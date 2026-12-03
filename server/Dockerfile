# Pinned by digest so a rebuild gets the same base image; bump the tag and digest together.
FROM python:3.12-slim@sha256:5b5fe805d367f8f5a359ded6ab2652b7f9a206453ee6ee789c0045ba6ec15016

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    SQLITE_PATH=/data/translations.db \
    APP_HOST=0.0.0.0 \
    APP_PORT=8000

WORKDIR /app

COPY pyproject.toml README.md requirements.lock ./
COPY app ./app

# requirements.lock pins every runtime dependency and the setuptools build backend with hashes
# (regenerate with `echo 'setuptools>=69' | uv pip compile pyproject.toml - --python-version 3.12
# --universal --generate-hashes -o requirements.lock`). The app then builds with that locked
# setuptools and resolves nothing; pip check fails the build if the lock misses a dependency.
RUN pip install --no-cache-dir --require-hashes -r requirements.lock \
    && pip install --no-cache-dir --no-deps --no-build-isolation . \
    && pip check \
    && addgroup --system app \
    && adduser --system --ingroup app app \
    && mkdir -p /data \
    && chown app:app /data

USER app

VOLUME ["/data"]
EXPOSE 8000

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
    CMD ["python", "-c", "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8000/health', timeout=3)"]

CMD ["python", "-m", "app"]
