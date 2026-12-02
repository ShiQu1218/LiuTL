from __future__ import annotations

from collections.abc import Callable


class CallBudget:
    """Shared per-batch call counter; mutated across the retry recursion on purpose."""

    def __init__(self, limit: int, on_exhausted: Callable[[], Exception]) -> None:
        self.remaining = limit
        self._on_exhausted = on_exhausted

    def consume(self) -> None:
        if self.remaining <= 0:
            raise self._on_exhausted()
        self.remaining -= 1
