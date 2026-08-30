from __future__ import annotations

import ipaddress
import os
import re
from dataclasses import dataclass
from pathlib import Path
from typing import Final

from ..config import MIN_REMOTE_BEARER_TOKEN_LENGTH

_DOMAIN_PATTERN: Final = re.compile(
    r"(?=.{1,253}\Z)(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?\.)+[A-Za-z]{2,63}\Z"
)


class ProxyConfigurationError(RuntimeError):
    """Raised when the local VPN HTTPS proxy configuration is incomplete."""


@dataclass(frozen=True, slots=True)
class CaddyProxyConfiguration:
    domain: str
    bind_host: str
    upstream_port: int
    caddy_executable: Path
    caddyfile_path: Path
    dns_resolvers: tuple[str, ...] = ()

    @classmethod
    def from_server_dir(cls, server_dir: Path) -> CaddyProxyConfiguration | None:
        values = _load_environment_file(server_dir / ".env")
        domain = _configured_value("VPN_PROXY_DOMAIN", values)
        bind_host = _configured_value("VPN_PROXY_BIND_HOST", values)
        if domain is None and bind_host is None:
            return None
        if domain is None or bind_host is None:
            raise ProxyConfigurationError(
                "VPN_PROXY_DOMAIN 與 VPN_PROXY_BIND_HOST 必須一起設定"
            )

        normalized_domain = _validate_domain(domain)
        normalized_bind_host = _validate_bind_host(bind_host)
        api_token = _configured_value("API_BEARER_TOKEN", values)
        if api_token is None or len(api_token) < MIN_REMOTE_BEARER_TOKEN_LENGTH:
            raise ProxyConfigurationError(
                "VPN HTTPS Proxy 需要至少 "
                f"{MIN_REMOTE_BEARER_TOKEN_LENGTH} 字元的 API_BEARER_TOKEN"
            )
        app_port = _integer(_configured_value("APP_PORT", values) or "8787", "APP_PORT")
        caddy_dir = _caddy_directory(values)
        executable_value = _configured_value("VPN_PROXY_CADDY_EXECUTABLE", values)
        caddy_executable = (
            _expand_path(executable_value)
            if executable_value is not None
            else caddy_dir / "caddy.exe"
        )
        caddyfile_value = _configured_value("VPN_PROXY_CADDYFILE", values)
        caddyfile_path = (
            _expand_path(caddyfile_value)
            if caddyfile_value is not None
            else caddy_dir / "Caddyfile"
        )
        dns_resolvers = _dns_resolvers(
            _configured_value("VPN_PROXY_DNS_RESOLVERS", values)
        )
        return cls(
            domain=normalized_domain,
            bind_host=normalized_bind_host,
            upstream_port=app_port,
            caddy_executable=caddy_executable,
            caddyfile_path=caddyfile_path,
            dns_resolvers=dns_resolvers,
        )

    @property
    def command(self) -> tuple[str, ...]:
        return (
            str(self.caddy_executable),
            "run",
            "--config",
            str(self.caddyfile_path),
            "--adapter",
            "caddyfile",
        )

    def prepare_caddyfile(self) -> Path:
        self.caddyfile_path.parent.mkdir(parents=True, exist_ok=True)
        contents = self.render_caddyfile()
        if (
            not self.caddyfile_path.exists()
            or self.caddyfile_path.read_text(encoding="utf-8") != contents
        ):
            self.caddyfile_path.write_text(contents, encoding="utf-8", newline="\n")
        return self.caddyfile_path

    def render_caddyfile(self) -> str:
        resolver_line = (
            f"\t\tresolvers {' '.join(self.dns_resolvers)}\n"
            if self.dns_resolvers
            else ""
        )
        return (
            "{\n"
            "\tauto_https disable_redirects\n"
            "}\n"
            "\n"
            f"https://{self.domain} {{\n"
            f"\tbind {self.bind_host}\n"
            "\ttls {\n"
            "\t\tdns duckdns {env.DUCKDNS_TOKEN}\n"
            f"{resolver_line}"
            "\t}\n"
            f"\treverse_proxy 127.0.0.1:{self.upstream_port}\n"
            "}\n"
        )

    def environment(self) -> dict[str, str]:
        token = _duckdns_token()
        if token is None:
            raise ProxyConfigurationError(
                "找不到 DUCKDNS_TOKEN；請先設定目前 Windows 使用者的環境變數"
            )
        environment = dict(os.environ)
        environment["DUCKDNS_TOKEN"] = token
        return environment

    def require_executable(self) -> None:
        if not self.caddy_executable.is_file():
            raise ProxyConfigurationError(f"找不到 Caddy：{self.caddy_executable}")


def _load_environment_file(path: Path) -> dict[str, str]:
    if not path.is_file():
        return {}
    values: dict[str, str] = {}
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", maxsplit=1)
        normalized_key = key.strip().upper()
        if not normalized_key:
            continue
        normalized_value = value.strip()
        if (
            len(normalized_value) >= 2
            and normalized_value[0] in {"'", '"'}
            and normalized_value[-1] == normalized_value[0]
        ):
            normalized_value = normalized_value[1:-1]
        values[normalized_key] = normalized_value
    return values


def _configured_value(name: str, values: dict[str, str]) -> str | None:
    value = os.environ.get(name)
    if value is None:
        value = values.get(name)
    normalized = (value or "").strip()
    return normalized or None


def _validate_domain(value: str) -> str:
    domain = value.strip().rstrip(".").lower()
    if not _DOMAIN_PATTERN.fullmatch(domain):
        raise ProxyConfigurationError("VPN_PROXY_DOMAIN 必須是有效的 HTTPS 主機名稱")
    return domain


def _validate_bind_host(value: str) -> str:
    try:
        address = ipaddress.ip_address(value.strip())
    except ValueError as error:
        raise ProxyConfigurationError("VPN_PROXY_BIND_HOST 必須是 IPv4 位址") from error
    if (
        not isinstance(address, ipaddress.IPv4Address)
        or address.is_loopback
        or address.is_unspecified
        or address.is_multicast
    ):
        raise ProxyConfigurationError(
            "VPN_PROXY_BIND_HOST 必須是特定的非 loopback IPv4 位址"
        )
    return str(address)


def _integer(value: str, name: str) -> int:
    try:
        number = int(value)
    except ValueError as error:
        raise ProxyConfigurationError(f"{name} 必須是整數") from error
    if not 1 <= number <= 65_535:
        raise ProxyConfigurationError(f"{name} 必須介於 1 到 65535")
    return number


def _dns_resolvers(value: str | None) -> tuple[str, ...]:
    if value is None:
        return ()
    resolvers: list[str] = []
    for raw_value in re.split(r"[\s,]+", value.strip()):
        if not raw_value:
            continue
        try:
            address = ipaddress.ip_address(raw_value)
        except ValueError as error:
            raise ProxyConfigurationError(
                "VPN_PROXY_DNS_RESOLVERS 必須是以空白或逗號分隔的 IPv4 位址"
            ) from error
        if not isinstance(address, ipaddress.IPv4Address):
            raise ProxyConfigurationError(
                "VPN_PROXY_DNS_RESOLVERS 必須是以空白或逗號分隔的 IPv4 位址"
            )
        normalized = str(address)
        if normalized not in resolvers:
            resolvers.append(normalized)
    if not resolvers:
        raise ProxyConfigurationError("VPN_PROXY_DNS_RESOLVERS 至少需要一個 DNS 位址")
    return tuple(resolvers)


def _caddy_directory(values: dict[str, str]) -> Path:
    configured = _configured_value("VPN_PROXY_CADDY_DIR", values)
    if configured is not None:
        return _expand_path(configured)
    local_app_data = os.environ.get("LOCALAPPDATA")
    if local_app_data:
        return Path(local_app_data) / "NovelTranslator" / "caddy"
    return Path.home() / ".local" / "share" / "NovelTranslator" / "caddy"


def _expand_path(value: str) -> Path:
    return Path(os.path.expandvars(value)).expanduser().resolve()


def _duckdns_token() -> str | None:
    configured = (os.environ.get("DUCKDNS_TOKEN") or "").strip()
    if configured:
        return configured
    if os.name != "nt":
        return None
    try:
        import winreg

        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, "Environment") as key:
            value, _ = winreg.QueryValueEx(key, "DUCKDNS_TOKEN")
    except (FileNotFoundError, OSError):
        return None
    return value.strip() if isinstance(value, str) and value.strip() else None
