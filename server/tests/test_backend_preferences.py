from __future__ import annotations

import logging
from collections.abc import Iterator
from pathlib import Path

import pytest

from app.backend_control.logfile import create_log_writer, log_file_path
from app.backend_control.preferences import (
    ControlPreferences,
    load_preferences,
    preferences_path,
    save_preferences,
)


@pytest.fixture
def clean_logger() -> Iterator[logging.Logger]:
    logger = logging.getLogger("app.backend_control.logfile")

    def close_handlers() -> None:
        for handler in list(logger.handlers):
            logger.removeHandler(handler)
            handler.close()

    close_handlers()
    yield logger
    close_handlers()


def test_missing_file_returns_defaults(tmp_path: Path) -> None:
    assert load_preferences(tmp_path) == ControlPreferences(False, True)


def test_round_trip(tmp_path: Path) -> None:
    save_preferences(tmp_path, ControlPreferences(True, False))
    assert load_preferences(tmp_path) == ControlPreferences(True, False)
    assert preferences_path(tmp_path) == tmp_path / "data" / "backend-control.json"
    assert preferences_path(tmp_path).exists()
    assert [p.name for p in (tmp_path / "data").iterdir()] == ["backend-control.json"]


@pytest.mark.parametrize(
    "content",
    ["not json", "[]", '"x"', '{"auto_start": "yes", "auto_restart": 0}'],
)
def test_corrupt_or_mistyped_content_returns_defaults(tmp_path: Path, content: str) -> None:
    path = preferences_path(tmp_path)
    path.parent.mkdir(parents=True)
    path.write_text(content, encoding="utf-8")
    assert load_preferences(tmp_path) == ControlPreferences(False, True)


def test_partial_content_keeps_valid_fields(tmp_path: Path) -> None:
    path = preferences_path(tmp_path)
    path.parent.mkdir(parents=True)
    path.write_text('{"auto_start": true}', encoding="utf-8")
    assert load_preferences(tmp_path) == ControlPreferences(True, True)


def test_log_writer_creates_directory_and_writes_source_and_message(
    tmp_path: Path, clean_logger: logging.Logger
) -> None:
    writer = create_log_writer(tmp_path)
    writer("翻譯 API", "已啟動")
    for handler in list(clean_logger.handlers):
        clean_logger.removeHandler(handler)
        handler.close()
    assert "[翻譯 API] 已啟動" in log_file_path(tmp_path).read_text(encoding="utf-8")


def test_log_writer_does_not_accumulate_handlers(
    tmp_path: Path, clean_logger: logging.Logger
) -> None:
    create_log_writer(tmp_path)
    create_log_writer(tmp_path)
    assert len(clean_logger.handlers) == 1
