from __future__ import annotations

import os
import secrets
from collections.abc import Mapping
from pathlib import Path

from dotenv import dotenv_values, set_key

BRIDGE_SECRET_KEY = "CHATGPT_WEB_BRIDGE_SECRET"


def ensure_bridge_secret(
    server_dir: Path, environ: Mapping[str, str] | None = None
) -> bool:
    """Write a random bridge secret to ``server/.env`` when none is configured.

    The API and the bridge both read that file, so they share the value.
    Returns True only when a new secret was written.
    """
    values = os.environ if environ is None else environ
    if (values.get(BRIDGE_SECRET_KEY) or "").strip():
        return False
    env_path = server_dir / ".env"
    if (dotenv_values(env_path).get(BRIDGE_SECRET_KEY) or "").strip():
        return False
    if not env_path.exists():
        env_path.touch(mode=0o600)
    set_key(env_path, BRIDGE_SECRET_KEY, secrets.token_urlsafe(32), quote_mode="never")
    return True
