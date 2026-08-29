"""Local browser bridge used by the ChatGPT Web translation provider."""

from .app import create_bridge_app
from .settings import BridgeSettings

__all__ = ["BridgeSettings", "create_bridge_app"]
