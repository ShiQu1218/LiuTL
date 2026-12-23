from __future__ import annotations


class ServiceError(Exception):
    """An error the API reports to the app as ``{"error": {"code", "message"}}``."""

    def __init__(self, status_code: int, code: str, message: str) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message
