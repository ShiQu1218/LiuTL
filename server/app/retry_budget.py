from __future__ import annotations

from collections.abc import Callable


class CallBudget:
    """Shared per-batch call counter; mutated across the retry recursion on purpose."""

    def __init__(self, limit: int, on_exhausted: Callable[[], Exception]) -> None:
        self.limit = limit
        self.remaining = limit
        self._on_exhausted = on_exhausted
        # Set by an outage, credential or quota error that would fail every later
        # call too; the rest of the batch then fails with it without being sent.
        self.abort_error: Exception | None = None

    def consume(self) -> None:
        if self.remaining <= 0:
            raise self._on_exhausted()
        self.remaining -= 1

    @property
    def used(self) -> int:
        return self.limit - self.remaining
