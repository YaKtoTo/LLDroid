# ruff: noqa: F821
"""Screenshot annotator — draws numbered bounding boxes on screenshots for LLM vision."""

from __future__ import annotations

import io
import logging
from typing import TYPE_CHECKING

from PIL import Image, ImageDraw, ImageFont

if TYPE_CHECKING:
    from .ui_parser import Screen

logger = logging.getLogger(__name__)

MAX_DIMENSION = 1024
BOX_ALPHA = 90
BOX_COLORS = [
    (255, 50, 50), (50, 200, 50), (50, 100, 255),
    (255, 200, 50), (200, 50, 255), (50, 200, 200),
]


class VisionAnnotator:
    def __init__(
        self,
        max_dimension: int = MAX_DIMENSION,
        show_all: bool = False,
    ) -> None:
        self._max_dim = max_dimension
        self._show_all = show_all

    def annotate(
        self,
        screenshot: bytes,
        screen: Screen,
    ) -> bytes:
        try:
            with Image.open(io.BytesIO(screenshot)) as opened:
                opened.load()
                image = opened.convert("RGBA")
        except (OSError, ValueError) as e:
            raise ValueError(f"Invalid or corrupted screenshot image: {e}") from e

        if not screen.elements:
            return self._to_bytes(image)

        scale_x, scale_y = self._compute_scale(image, screen.resolution)

        overlay = Image.new("RGBA", image.size, (0, 0, 0, 0))
        draw = ImageDraw.Draw(overlay)

        try:
            font: ImageFont.FreeTypeFont | ImageFont.ImageFont = \
                ImageFont.truetype("arial.ttf", size=14)
        except OSError:
            font = ImageFont.load_default()

        elements = screen.elements
        if not self._show_all:
            elements = [
                e for e in elements
                if e.clickable or e.focusable or (e.text and len(e.text) > 2)
            ]

        for i, el in enumerate(elements[:30]):
            x1 = int(el.bounds[0] * scale_x)
            y1 = int(el.bounds[1] * scale_y)
            x2 = int(el.bounds[2] * scale_x)
            y2 = int(el.bounds[3] * scale_y)

            if x1 == x2 or y1 == y2:
                continue

            color = BOX_COLORS[i % len(BOX_COLORS)]
            fill = (*color, BOX_ALPHA)

            draw.rectangle([x1, y1, x2, y2], outline=color, width=2)

            label = str(el.index)
            label_w = len(label) * 9 + 4
            label_h = 18

            ly = max(0, y1 - label_h)
            lx = x1
            if lx + label_w > image.width:
                lx = image.width - label_w

            draw.rectangle(
                [lx, ly, lx + label_w, ly + label_h],
                fill=fill,
            )
            draw.text(
                (lx + 2, ly + 1),
                label,
                fill=(255, 255, 255, 255),
                font=font,
            )

        image = Image.alpha_composite(image, overlay)

        return self._to_bytes(image)

    def _compute_scale(
        self, image: Image.Image, resolution: tuple[int, int],
    ) -> tuple[float, float]:
        if resolution[0] <= 0 or resolution[1] <= 0:
            return 1.0, 1.0
        return image.width / resolution[0], image.height / resolution[1]

    def _to_bytes(self, image: Image.Image) -> bytes:
        w, h = image.size
        if max(w, h) > self._max_dim:
            ratio = self._max_dim / max(w, h)
            image = image.resize((int(w * ratio), int(h * ratio)), Image.LANCZOS)  # type: ignore[attr-defined]

        image = image.convert("RGB")
        buf = io.BytesIO()
        image.save(buf, format="JPEG", quality=75)
        return buf.getvalue()
