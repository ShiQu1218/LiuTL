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
from .supervisor import RestartPolicy, ServiceSupervisor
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
    "RestartPolicy",
    "ServeConfigurationState",
    "ServiceKey",
    "ServiceSpec",
    "ServiceSupervisor",
    "TailscaleAuthorizationRequired",
    "TailscaleConfigurationError",
    "TailscaleServeConfiguration",
]
