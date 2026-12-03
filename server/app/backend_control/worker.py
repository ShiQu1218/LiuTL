from __future__ import annotations

import argparse
import sys
import threading

import uvicorn

from ..chatgpt_web_bridge import BridgeSettings, create_bridge_app
from ..config import Settings
from ..log_config import api_log_config
from ..startup_diagnostics import require_bind_host_available, startup_diagnostics


def main() -> None:
    parser = argparse.ArgumentParser(description="GUI-managed backend service")
    parser.add_argument("service", choices=("api", "bridge"))
    args = parser.parse_args()

    server = _create_api_server() if args.service == "api" else _create_bridge_server()
    watcher = threading.Thread(
        target=_watch_for_stop,
        args=(server,),
        name="backend-control-stop-watcher",
        daemon=True,
    )
    watcher.start()
    server.run()


def _create_api_server() -> uvicorn.Server:
    settings = Settings()
    for message in startup_diagnostics(
        settings.app_host,
        settings.app_port,
        exposure_host=settings.api_exposure_host,
        tailscale_serve_enabled=settings.tailscale_serve_enabled,
    ):
        print(message, flush=True)
    try:
        require_bind_host_available(settings.app_host)
    except RuntimeError as error:
        raise SystemExit(f"ERROR: {error}") from error
    return uvicorn.Server(
        uvicorn.Config(
            "app.main:app",
            host=settings.app_host,
            port=settings.app_port,
            log_level=settings.log_level,
            log_config=api_log_config(settings.log_level),
        )
    )


def _create_bridge_server() -> uvicorn.Server:
    settings = BridgeSettings.from_environment()
    return uvicorn.Server(
        uvicorn.Config(
            create_bridge_app(settings),
            host=settings.host,
            port=settings.port,
            log_level="info",
        )
    )


def _watch_for_stop(server: uvicorn.Server) -> None:
    for line in sys.stdin:
        if line.strip().lower() == "stop":
            break
    server.should_exit = True


if __name__ == "__main__":
    main()
