"""Desktop controller for the local translation backend processes."""

from .health import (
    Fetch,
    HealthLevel,
    ServiceHealth,
    ServicePorts,
    http_get,
    load_service_ports,
    probe_api,
    probe_bridge,
)
from .logfile import create_log_writer, log_file_path
from .preferences import (
    ControlPreferences,
    load_preferences,
    preferences_path,
    save_preferences,
)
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
    "ControlPreferences",
    "Fetch",
    "HealthLevel",
    "ManagedProcess",
    "ManagedTailscaleServe",
    "ProcessConflictError",
    "ProcessState",
    "RestartPolicy",
    "ServeConfigurationState",
    "ServiceHealth",
    "ServiceKey",
    "ServicePorts",
    "ServiceSpec",
    "ServiceSupervisor",
    "TailscaleAuthorizationRequired",
    "TailscaleConfigurationError",
    "TailscaleServeConfiguration",
    "create_log_writer",
    "http_get",
    "load_preferences",
    "load_service_ports",
    "log_file_path",
    "preferences_path",
    "probe_api",
    "probe_bridge",
    "save_preferences",
]
