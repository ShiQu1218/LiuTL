from __future__ import annotations

import logging
from collections.abc import Callable
from logging.handlers import RotatingFileHandler
from pathlib import Path

LOGGER_NAME = "app.backend_control.logfile"


def log_file_path(server_dir: Path) -> Path:
    return server_dir / "data" / "logs" / "backend-control.log"


def _noop(source: str, message: str) -> None:
    return None


def create_log_writer(server_dir: Path) -> Callable[[str, str], None]:
    logger = logging.getLogger(LOGGER_NAME)
    for handler in list(logger.handlers):
        logger.removeHandler(handler)
        handler.close()
    try:
        path = log_file_path(server_dir)
        path.parent.mkdir(parents=True, exist_ok=True)
        file_handler = RotatingFileHandler(
            path, maxBytes=1_000_000, backupCount=3, encoding="utf-8"
        )
    except OSError:
        return _noop
    file_handler.setFormatter(
        logging.Formatter("%(asctime)s [%(source)s] %(message)s", datefmt="%Y-%m-%d %H:%M:%S")
    )
    logger.addHandler(file_handler)
    logger.setLevel(logging.INFO)
    logger.propagate = False

    def write(source: str, message: str) -> None:
        logger.info(message, extra={"source": source})

    return write
