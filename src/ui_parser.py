"""UI hierarchy parser — converts uiautomator XML dump into structured Screen."""

from dataclasses import dataclass


@dataclass
class Element:
    index: int
    class_name: str
    text: str
    content_desc: str
    resource_id: str
    bounds: tuple[int, int, int, int]
    center: tuple[int, int]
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
    package: str
    activity: str
    resolution: tuple[int, int]
    elements: list[Element]
    raw_xml: str = ""


class UIParser:
    def parse_dump(self, xml_string: str) -> Screen:
        raise NotImplementedError

    def filter_interactive(self, screen: Screen) -> Screen:
        raise NotImplementedError

    def find_element(self, screen: Screen, **criteria: str) -> Element | None:
        raise NotImplementedError

    def to_llm_context(self, screen: Screen, max_elements: int = 50) -> str:
        raise NotImplementedError
