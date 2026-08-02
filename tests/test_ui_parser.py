"""Tests for UI parser module."""

from pathlib import Path

import pytest

from src.ui_parser import Element, Screen, UIParser

FIXTURES = Path(__file__).parent / "fixtures"


def _load_xml(name: str) -> str:
    return (FIXTURES / name).read_text(encoding="utf-8")


class TestParseDump:
    @pytest.fixture(autouse=True)
    def parser(self) -> UIParser:
        return UIParser()

    def test_home_screen(self, parser: UIParser) -> None:
        xml = _load_xml("home_screen.xml")
        screen = parser.parse_dump(xml)
        assert screen.package == "com.google.android.apps.nexuslauncher"
        assert screen.resolution == (1080, 2400)
        assert len(screen.elements) > 0
        assert any(e.text == "Chrome" for e in screen.elements)
        assert any(e.text == "YouTube" for e in screen.elements)
        assert any(e.content_desc == "Telegram" for e in screen.elements)

    def test_chrome_browser(self, parser: UIParser) -> None:
        xml = _load_xml("chrome_browser.xml")
        screen = parser.parse_dump(xml)
        assert screen.package == "com.android.chrome"
        assert len(screen.elements) > 0
        assert any(e.text == "Example Domain" for e in screen.elements)
        assert any(e.resource_id == "com.android.chrome:id/url_bar" for e in screen.elements)

    def test_youtube_search(self, parser: UIParser) -> None:
        xml = _load_xml("youtube_search.xml")
        screen = parser.parse_dump(xml)
        assert screen.package == "com.google.android.youtube"
        assert len(screen.elements) > 0
        assert any("Funny Cats" in e.text for e in screen.elements)

    def test_settings(self, parser: UIParser) -> None:
        xml = _load_xml("settings.xml")
        screen = parser.parse_dump(xml)
        assert screen.package == "com.android.settings"
        assert any(e.text == "Wi-Fi" for e in screen.elements)
        assert any(e.text == "About Phone" for e in screen.elements)

    def test_empty_screen(self, parser: UIParser) -> None:
        xml = _load_xml("empty_screen.xml")
        screen = parser.parse_dump(xml)
        assert len(screen.elements) == 0

    def test_bounds_parsing(self, parser: UIParser) -> None:
        xml = _load_xml("settings.xml")
        screen = parser.parse_dump(xml)
        wi_fi = next(e for e in screen.elements if e.text == "Wi-Fi")
        assert wi_fi.bounds == (100, 250, 980, 350)
        assert wi_fi.center == (540, 300)

    def test_center_calculation(self, parser: UIParser) -> None:
        xml = _load_xml("chrome_browser.xml")
        screen = parser.parse_dump(xml)
        url_bar = next(
            e for e in screen.elements
            if e.resource_id == "com.android.chrome:id/url_bar"
        )
        assert url_bar.center == (540, 100)

    def test_element_indices_are_unique(self, parser: UIParser) -> None:
        xml = _load_xml("home_screen.xml")
        screen = parser.parse_dump(xml)
        indices = [e.index for e in screen.elements]
        assert len(indices) == len(set(indices))

    def test_children_count(self, parser: UIParser) -> None:
        xml = _load_xml("home_screen.xml")
        screen = parser.parse_dump(xml)
        root = screen.elements[0]
        assert root.children_count == 2


class TestFilterInteractive:
    @pytest.fixture(autouse=True)
    def parser(self) -> UIParser:
        return UIParser()

    def test_filters_non_interactive(self, parser: UIParser) -> None:
        xml = _load_xml("home_screen.xml")
        screen = parser.parse_dump(xml)
        filtered = parser.filter_interactive(screen)
        assert len(filtered.elements) < len(screen.elements)
        assert all(e.clickable or e.focusable or e.text for e in filtered.elements)

    def test_keeps_clickables(self, parser: UIParser) -> None:
        xml = _load_xml("settings.xml")
        screen = parser.parse_dump(xml)
        filtered = parser.filter_interactive(screen)
        assert any(e.text == "Wi-Fi" for e in filtered.elements)
        assert any(e.text == "About Phone" for e in filtered.elements)

    def test_keeps_text_elements(self, parser: UIParser) -> None:
        xml = _load_xml("settings.xml")
        screen = parser.parse_dump(xml)
        filtered = parser.filter_interactive(screen)
        assert any(e.text == "Settings" for e in filtered.elements)


class TestFindElement:
    @pytest.fixture(autouse=True)
    def parser(self) -> UIParser:
        return UIParser()

    def test_find_by_text_exact(self, parser: UIParser) -> None:
        xml = _load_xml("settings.xml")
        screen = parser.parse_dump(xml)
        el = parser.find_element(screen, text="Wi-Fi")
        assert el is not None
        assert el.text == "Wi-Fi"

    def test_find_by_text_contains(self, parser: UIParser) -> None:
        xml = _load_xml("settings.xml")
        screen = parser.parse_dump(xml)
        el = parser.find_element(screen, text_contains="Blue")
        assert el is not None
        assert "Blue" in el.text

    def test_find_by_resource_id(self, parser: UIParser) -> None:
        xml = _load_xml("chrome_browser.xml")
        screen = parser.parse_dump(xml)
        el = parser.find_element(screen, resource_id="com.android.chrome:id/url_bar")
        assert el is not None
        assert el.class_name == "android.widget.EditText"

    def test_find_by_class_name(self, parser: UIParser) -> None:
        xml = _load_xml("chrome_browser.xml")
        screen = parser.parse_dump(xml)
        el = parser.find_element(screen, class_name="android.widget.EditText")
        assert el is not None

    def test_find_by_content_desc(self, parser: UIParser) -> None:
        xml = _load_xml("home_screen.xml")
        screen = parser.parse_dump(xml)
        el = parser.find_element(screen, content_desc="Telegram")
        assert el is not None

    def test_find_not_found(self, parser: UIParser) -> None:
        xml = _load_xml("settings.xml")
        screen = parser.parse_dump(xml)
        el = parser.find_element(screen, text="NonExistent")
        assert el is None

    def test_find_multiple_criteria(self, parser: UIParser) -> None:
        xml = _load_xml("settings.xml")
        screen = parser.parse_dump(xml)
        el = parser.find_element(screen, text="Wi-Fi", class_name="android.widget.TextView")
        assert el is not None


class TestToLLMContext:
    @pytest.fixture(autouse=True)
    def parser(self) -> UIParser:
        return UIParser()

    def test_output_format(self, parser: UIParser) -> None:
        xml = _load_xml("settings.xml")
        screen = parser.parse_dump(xml)
        ctx = parser.to_llm_context(screen)
        assert "Package: com.android.settings" in ctx
        assert "Resolution: 1080x2400" in ctx
        assert "Elements:" in ctx

    def test_max_elements_limit(self, parser: UIParser) -> None:
        xml = _load_xml("home_screen.xml")
        screen = parser.parse_dump(xml)
        ctx = parser.to_llm_context(screen, max_elements=2)
        lines = [line for line in ctx.split("\n") if line.startswith("[")]
        assert len(lines) <= 2

    def test_contains_clickable_flag(self, parser: UIParser) -> None:
        xml = _load_xml("settings.xml")
        screen = parser.parse_dump(xml)
        ctx = parser.to_llm_context(screen)
        assert "clickable" in ctx

    def test_contains_coordinates(self, parser: UIParser) -> None:
        xml = _load_xml("settings.xml")
        screen = parser.parse_dump(xml)
        ctx = parser.to_llm_context(screen)
        assert "(540,300)" in ctx


class TestElementDataclass:
    def test_default_values(self) -> None:
        el = Element(index=0, class_name="Test")
        assert el.clickable is False
        assert el.enabled is True
        assert el.bounds == (0, 0, 0, 0)


class TestScreenDataclass:
    def test_default_values(self) -> None:
        screen = Screen()
        assert screen.elements == []
        assert screen.package == ""
