"""Replay fictional camera events without a camera, network or email service."""
from dataclasses import dataclass
from math import isfinite


@dataclass
class AlertWindow:
    last_alert: float | None = None
    last_event: float | None = None

    def observe(self, second: float, *, known: bool) -> str:
        if not isfinite(second) or second < 0 or (self.last_event is not None and second < self.last_event):
            raise ValueError("Events must have nonnegative, nondecreasing timestamps")
        self.last_event = second
        if known:
            return "known"
        if self.last_alert is not None and second - self.last_alert < 15:
            return "cooldown"
        self.last_alert = second
        return "new alert"


if __name__ == "__main__":
    window = AlertWindow()
    for second, known in [(0, False), (8, False), (12, True), (15, False)]:
        print(f"{second:2}s   {window.observe(second, known=known)}")
