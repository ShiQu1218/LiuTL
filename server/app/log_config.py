from __future__ import annotations

import copy
from typing import Any

from uvicorn.config import LOGGING_CONFIG


def api_log_config(level: str) -> dict[str, Any]:
    """uvicorn's logging config plus the ``app`` package on the same console handler.

    uvicorn configures only its own loggers, so without this the per-request
    translation summary (INFO) from ``app.main`` would be dropped.
    """
    config = copy.deepcopy(LOGGING_CONFIG)
    config["loggers"]["app"] = {
        "handlers": ["default"],
        # uvicorn's "trace" is not a stdlib level.
        "level": "DEBUG" if level.lower() == "trace" else level.upper(),
        "propagate": False,
    }
    return config
