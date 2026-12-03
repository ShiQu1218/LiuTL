import uvicorn

from .config import Settings
from .log_config import api_log_config
from .startup_diagnostics import require_bind_host_available, startup_diagnostics


def main() -> None:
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
    uvicorn.run(
        "app.main:app",
        host=settings.app_host,
        port=settings.app_port,
        log_level=settings.log_level,
        log_config=api_log_config(settings.log_level),
    )


if __name__ == "__main__":
    main()
