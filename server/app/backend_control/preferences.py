from __future__ import annotations

import json
import os
import tempfile
from dataclasses import dataclass
from pathlib import Path


@dataclass(frozen=True, slots=True)
class ControlPreferences:
    auto_start: bool = False
    auto_restart: bool = True


def preferences_path(server_dir: Path) -> Path:
    return server_dir / "data" / "backend-control.json"


def load_preferences(server_dir: Path) -> ControlPreferences:
    defaults = ControlPreferences()
    try:
        data = json.loads(preferences_path(server_dir).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return defaults
    if not isinstance(data, dict):
        return defaults
    auto_start = data.get("auto_start")
    auto_restart = data.get("auto_restart")
    return ControlPreferences(
        auto_start=auto_start if isinstance(auto_start, bool) else defaults.auto_start,
        auto_restart=auto_restart if isinstance(auto_restart, bool) else defaults.auto_restart,
    )


def save_preferences(server_dir: Path, preferences: ControlPreferences) -> None:
    path = preferences_path(server_dir)
    path.parent.mkdir(parents=True, exist_ok=True)
    payload = json.dumps(
        {"auto_start": preferences.auto_start, "auto_restart": preferences.auto_restart},
        indent=2,
    )
    fd, temp_name = tempfile.mkstemp(dir=path.parent, prefix=".backend-control-", suffix=".tmp")
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as handle:
            handle.write(payload)
        os.replace(temp_name, path)
    except BaseException:
        Path(temp_name).unlink(missing_ok=True)
        raise
