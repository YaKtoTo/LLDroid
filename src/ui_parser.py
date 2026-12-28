"""UI hierarchy parser — converts uiautomator XML dump into structured Screen."""

from __future__ import annotations

import re
from dataclasses import dataclass, field

from lxml import etree


@dataclass
class Element:
    index: int
    class_name: str
    text: str = ""
    content_desc: str = ""
    resource_id: str = ""
    bounds: tuple[int, int, int, int] = (0, 0, 0, 0)
    center: tuple[int, int] = (0, 0)
    clickable: bool = False
    focusable: bool = False
    enabled: bool = True
    scrollable: bool = False
    checkable: bool = False
    checked: bool = False
    is_password: bool = False
    children_count: int = 0


@dataclass
class Screen:
    package: str = ""
    activity: str = ""
    resolution: tuple[int, int] = (0, 0)
    elements: list[Element] = field(default_factory=list)
    raw_xml: str = ""


class UIParser:
    def parse_dump(self, xml_string: str) -> Screen:
        root = etree.fromstring(xml_string.encode("utf-8"))
        elements: list[Element] = []
        index_counter = [0]
        for child in root:
            _flatten_nodes(child, elements, index_counter=index_counter)
        if not elements:
            _flatten_nodes(root, elements, index_counter=index_counter)
        resolution = _parse_resolution(root)
        return Screen(
            package=_find_package(root),
            activity="",
            resolution=resolution,
            elements=elements,
            raw_xml=xml_string,
        )

    def filter_interactive(self, screen: Screen) -> Screen:
        return Screen(
            package=screen.package,
            activity=screen.activity,
            resolution=screen.resolution,
            elements=[e for e in screen.elements if e.clickable or e.focusable or e.text],
            raw_xml=screen.raw_xml,
        )

    def find_element(self, screen: Screen, **criteria: str) -> Element | None:
        for el in screen.elements:
            match = True
            for key, value in criteria.items():
                if key == "text":
                    if el.text != value:
                        match = False
                elif key == "text_contains":
                    if value not in el.text:
                        match = False
                elif key == "resource_id":
                    if el.resource_id != value:
                        match = False
                elif key == "class_name":
                    if el.class_name != value:
                        match = False
                elif key == "content_desc":
                    if el.content_desc != value:
                        match = False
                else:
                    match = False
                if not match:
                    break
            if match:
                return el
        return None

    def to_llm_context(self, screen: Screen, max_elements: int = 50) -> str:
        interactive = self.filter_interactive(screen)
        elements = interactive.elements[:max_elements]

        lines: list[str] = [
            f"Package: {screen.package}",
            f"Resolution: {screen.resolution[0]}x{screen.resolution[1]}",
            f"Elements: {len(elements)} (total: {len(screen.elements)})",
            "",
        ]
        for el in elements:
            parts = [f"[{el.index}]"]
            if el.text:
                parts.append(f'"{el.text}"')
            parts.append(el.class_name.split(".")[-1])
            if el.resource_id:
                parts.append(el.resource_id)
            parts.append(f"({el.center[0]},{el.center[1]})")
            flags = []
            if el.clickable:
                flags.append("clickable")
            if el.scrollable:
                flags.append("scrollable")
            if el.focusable:
                flags.append("focusable")
            if flags:
                parts.append(f"[{','.join(flags)}]")
            lines.append(" ".join(parts))

        return "\n".join(lines)


def _flatten_nodes(
    node: etree._Element,
    elements: list[Element],
    *,
    index_counter: list[int],
) -> None:
    children = list(node)
    child_count = len(children)
    index = index_counter[0]
    index_counter[0] += 1

    if node.tag != "node":
        return

    bounds = _parse_bounds(node.get("bounds", "[0,0][0,0]"))
    center = ((bounds[0] + bounds[2]) // 2, (bounds[1] + bounds[3]) // 2)

    element = Element(
        index=index,
        class_name=node.get("class", ""),
        text=node.get("text", ""),
        content_desc=node.get("content-desc", ""),
        resource_id=node.get("resource-id", ""),
        bounds=bounds,
        center=center,
        clickable=node.get("clickable") == "true",
        focusable=node.get("focusable") == "true",
        enabled=node.get("enabled") == "true",
        scrollable=node.get("scrollable") == "true",
        checkable=node.get("checkable") == "true",
        checked=node.get("checked") == "true",
        is_password=node.get("password") == "true",
        children_count=child_count,
    )
    elements.append(element)

    for child in children:
        _flatten_nodes(child, elements, index_counter=index_counter)


def _parse_bounds(bounds_str: str) -> tuple[int, int, int, int]:
    match = re.match(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", bounds_str)
    if match:
        return (int(match[1]), int(match[2]), int(match[3]), int(match[4]))
    return (0, 0, 0, 0)


def _parse_resolution(root: etree._Element) -> tuple[int, int]:
    bounds_str = root.get("bounds", "")
    if not bounds_str:
        return (0, 0)
    x1, y1, x2, y2 = _parse_bounds(bounds_str)
    return (x2 - x1, y2 - y1)


def _find_package(root: etree._Element) -> str:
    package: str | None = root.get("package", "")
    if package:
        return package

    for node in root.iter("node"):
        p: str | None = node.get("package", "")
        if p:
            return p
    return ""
