"""Desktop controller for the local translation backend processes."""

from .processes import (
    BackendProcessManager,
    ManagedProcess,
    ManagedTailscaleServe,
    ProcessConflictError,
    ProcessState,
    ServiceKey,
    ServiceSpec,
)
from .tailscale import (
    ServeConfigurationState,
    TailscaleAuthorizationRequired,
    TailscaleConfigurationError,
    TailscaleServeConfiguration,
)

__all__ = [
    "BackendProcessManager",
    "ManagedProcess",
    "ManagedTailscaleServe",
    "ProcessConflictError",
    "ProcessState",
    "ServeConfigurationState",
    "ServiceKey",
    "ServiceSpec",
    "TailscaleAuthorizationRequired",
    "TailscaleConfigurationError",
    "TailscaleServeConfiguration",
]
