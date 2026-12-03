# python:3.12-slim, pinned by digest. Update the digest deliberately, not implicitly.
FROM python:3.12-slim@sha256:5b5fe805d367f8f5a359ded6ab2652b7f9a206453ee6ee789c0045ba6ec15016

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    SQLITE_PATH=/data/translations.db \
    APP_HOST=0.0.0.0 \
    APP_PORT=8000

WORKDIR /app

COPY requirements.lock ./
COPY app ./app

# Runtime dependencies come only from the hash-locked file (CI checks it matches pyproject.toml).
# The app runs from source via `python -m app`, so nothing is built or fetched unhashed.
RUN pip install --no-cache-dir --require-hashes -r requirements.lock \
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
