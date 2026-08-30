"""Desktop controller for the local translation backend processes."""

from .processes import (
    BackendProcessManager,
    ManagedProcess,
    ProcessConflictError,
    ProcessState,
    ServiceKey,
    ServiceSpec,
)

__all__ = [
    "BackendProcessManager",
    "ManagedProcess",
    "ProcessConflictError",
    "ProcessState",
    "ServiceKey",
    "ServiceSpec",
]
