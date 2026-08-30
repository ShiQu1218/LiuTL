"""Desktop controller for the local translation backend processes."""

from .processes import (
    BackendProcessManager,
    ManagedProcess,
    ProcessConflictError,
    ProcessState,
    ServiceKey,
    ServiceSpec,
)
from .proxy import CaddyProxyConfiguration, ProxyConfigurationError

__all__ = [
    "BackendProcessManager",
    "CaddyProxyConfiguration",
    "ManagedProcess",
    "ProcessConflictError",
    "ProcessState",
    "ProxyConfigurationError",
    "ServiceKey",
    "ServiceSpec",
]
