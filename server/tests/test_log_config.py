from __future__ import annotations

import logging.config
from typing import Any

import pytest
import uvicorn

import app.__main__ as api_main
from app.backend_control import worker
from app.config import Settings
from app.log_config import api_log_config


def test_api_log_config_routes_app_loggers_to_uvicorn_handler() -> None:
    config = api_log_config("warning")

    assert config["loggers"]["app"] == {
        "handlers": ["default"],
        "level": "WARNING",
        "propagate": False,
    }
    assert "default" in config["handlers"]
    logging.config.dictConfig({**config, "loggers": {}})  # the dict is valid


def test_entrypoints_install_app_log_config(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(
        "app.config.Settings.model_config", {**Settings.model_config, "env_file": None}
    )
    monkeypatch.setattr(api_main, "require_bind_host_available", lambda _: None)
    monkeypatch.setattr(worker, "require_bind_host_available", lambda _: None)
    captured: dict[str, Any] = {}
    monkeypatch.setattr(uvicorn, "run", lambda *_, **kwargs: captured.update(kwargs))

    api_main.main()
    server = worker._create_api_server()

    assert captured["log_config"]["loggers"]["app"]["handlers"] == ["default"]
    assert server.config.log_config["loggers"]["app"]["handlers"] == ["default"]


def test_uvicorn_trace_level_is_accepted() -> None:
    config = api_log_config("trace")

    assert config["loggers"]["app"]["level"] == "DEBUG"
    logging.config.dictConfig({**config, "loggers": {"app": config["loggers"]["app"]}})
    logging.getLogger("app").propagate = True  # undo for later caplog-based tests
    logging.getLogger("app").handlers.clear()
