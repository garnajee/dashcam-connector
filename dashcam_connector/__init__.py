"""Read recordings and live-stream addresses from supported dashcams."""

from .client import CameraError, DashcamClient

__all__ = ["CameraError", "DashcamClient"]
