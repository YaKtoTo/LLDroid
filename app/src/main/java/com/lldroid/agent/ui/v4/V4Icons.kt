package com.lldroid.agent.ui.v4

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Контурные иконки из референса v4 (SVG-спрайт index.html) как ImageVector.
 * Используем только material-icons-core, поэтому иконки рисуем сами.
 */
object V4Icons {
    val ChevronDown: ImageVector = line("chev_down", "M6 9l6 6 6-6")
    val ChevronRight: ImageVector = line("chev_right", "M9 6l6 6-6 6")
    val Back: ImageVector = line("back", "M19 12H5M11 6l-6 6 6 6")
    val Dots: ImageVector = filled(
        "dots",
        circle(5f, 12f, 1.7f),
        circle(12f, 12f, 1.7f),
        circle(19f, 12f, 1.7f),
    )
    val Send: ImageVector = line("send", "M12 19V6M6 12l6-6 6 6")
    val Stop: ImageVector = filled(
        "stop",
        "M8.7 6.5h6.6a2.2 2.2 0 012.2 2.2v6.6a2.2 2.2 0 01-2.2 2.2H8.7a2.2 2.2 0 01-2.2-2.2V8.7a2.2 2.2 0 012.2-2.2z",
    )
    val Thoughts: ImageVector = line("thoughts", "M5 7h14M5 12h9M5 17h11")
    val Check: ImageVector = line("check", "M5 12.5l4.3 4.3L19 7.2")
    val Close: ImageVector = line("close", "M6.5 6.5l11 11M17.5 6.5l-11 11")
    val Plus: ImageVector = line("plus", "M12 5v14M5 12h14")
    val Compress: ImageVector = line(
        "compress",
        // Квадрат из четырёх углов-стрелок, сходящихся к центру.
        "M4 4l5 5M9 5v4H5",
        "M20 4l-5 5M15 5v4h4",
        "M4 20l5-5M5 15h4v4",
        "M20 20l-5-5M15 19v-4h4",
    )
    val Chat: ImageVector = line(
        "chat",
        "M4.5 6.5a2 2 0 012-2h11a2 2 0 012 2v8a2 2 0 01-2 2H10l-5.5 4V6.5z",
    )
    val NewChat: ImageVector = line(
        "new_chat",
        circle(12f, 12f, 8.5f) + "M12 8v8M8 12h8",
    )
    val Settings: ImageVector = line(
        "settings",
        "M4 7h9M17 7h3M4 17h3M11 17h9" + circle(15f, 7f, 2.2f) + circle(9f, 17f, 2.2f),
    )
    val Layers: ImageVector = line(
        "layers",
        "M12 3.5l8.5 4.7L12 12.9 3.5 8.2 12 3.5z",
        "M3.5 12.4L12 17.1l8.5-4.7",
        "M3.5 16.2L12 20.9l8.5-4.7",
    )
    val Clock: ImageVector = line(
        "clock",
        circle(12f, 12f, 8.5f) + "M12 7.5V12l3 2",
    )
    val Search: ImageVector = line(
        "search",
        circle(11f, 11f, 6.5f) + "M16 16l4.5 4.5",
    )
    val Key: ImageVector = line(
        "key",
        circle(8f, 15f, 3.5f) + "M10.5 12.5L19 4M14.5 8.5l2.5 2.5M12.5 10.5l2 2",
    )
    val Globe: ImageVector = line(
        "globe",
        circle(12f, 12f, 8.5f) +
            "M3.5 12h17M12 3.5c2.6 2.4 3.8 5.3 3.8 8.5s-1.2 6.1-3.8 8.5" +
            "M12 3.5c-2.6 2.4-3.8 5.3-3.8 8.5s1.2 6.1 3.8 8.5",
    )
    val Language: ImageVector = line(
        "language",
        circle(12f, 12f, 8.5f) + "M9.3 15.5L12 8.5l2.7 7M10.3 13.2h3.4",
    )
    val Terminal: ImageVector = line("terminal", "M5 7l4.5 4.5L5 16M12 17h7")
    val Access: ImageVector = line(
        "access",
        circle(12f, 5.5f, 2f) +
            "M4.5 9.5c4.5 1.4 10.5 1.4 15 0M12 10v4.5M12 14.5l-3.5 6M12 14.5l3.5 6",
    )
    val Palette: ImageVector = mixed(
        "palette",
        lines = listOf(
            "M12 3.5a8.5 8.5 0 1 0 0 17c1.5 0 2.4-.9 2.4-2.1 0-1.2-.8-1.8-.8-2.8 " +
                "0-1 .8-1.7 2-1.7h1.7c1.4 0 2.4-1 2.4-2.5C19.7 7.2 16.3 3.5 12 3.5z",
        ),
        fills = listOf(
            circle(8f, 10f, 1f),
            circle(11.5f, 7.5f, 1f),
            circle(15.5f, 9f, 1f),
        ),
    )
    val Info: ImageVector = line(
        "info",
        circle(12f, 12f, 8.5f) + "M12 11v5.5M12 7.7v.2",
    )
    val Link: ImageVector = line(
        "link",
        "M10.5 13.5l3-3",
        "M8.5 11.5l-1.5 1.5c-1.2 1.2-1.2 3.1 0 4.3s3.1 1.2 4.3 0l1.5-1.5",
        "M15.5 12.5l1.5-1.5c1.2-1.2 1.2-3.1 0-4.3s-3.1-1.2-4.3 0l-1.5 1.5",
    )
    val Shield: ImageVector = line(
        "shield",
        "M12 3.5l7 2.8v5.2c0 4.3-2.8 7.4-7 8.8-4.2-1.4-7-4.5-7-8.8V6.3l7-2.8z",
        "M8.8 12.2l2.2 2.2 4.2-4.4",
    )
    val External: ImageVector = line(
        "external",
        "M14 5h5v5M19 5l-8 8" +
            "M11 6H6.5A1.5 1.5 0 005 7.5v10A1.5 1.5 0 006.5 19h10a1.5 1.5 0 001.5-1.5V13",
    )
    val Mcp: ImageVector = mixed(
        "mcp",
        lines = listOf(
            "M12 9.5V6.5M9.5 12H6.5M14.5 12h3M12 14.5v3",
        ),
        fills = listOf(
            circle(12f, 12f, 2.6f),
            circle(12f, 4.5f, 1.5f),
            circle(4.5f, 12f, 1.5f),
            circle(19.5f, 12f, 1.5f),
            circle(12f, 19.5f, 1.5f),
        ),
    )
    val Skill: ImageVector = line(
        "skill",
        "M5 5.5c2.5-.8 5-.8 7 0v13c-2-.8-4.5-.8-7 0v-13z",
        "M19 5.5c-2.5-.8-5-.8-7 0v13c2-.8 4.5-.8 7 0v-13z",
        "M8 9.5h2M14 9.5h2",
    )
}

private fun circle(cx: Float, cy: Float, r: Float): String =
    "M${fmt(cx - r)} ${fmt(cy)}a${fmt(r)} ${fmt(r)} 0 1 0 ${fmt(2 * r)} 0" +
        "a${fmt(r)} ${fmt(r)} 0 1 0 ${fmt(-2 * r)} 0"

private fun fmt(v: Float): String =
    if (v == v.toInt().toFloat()) v.toInt().toString() else v.toString()

private fun line(name: String, vararg paths: String): ImageVector =
    mixed(name, lines = paths.toList(), fills = emptyList())

private fun filled(name: String, vararg paths: String): ImageVector =
    mixed(name, lines = emptyList(), fills = paths.toList())

private fun mixed(
    name: String,
    lines: List<String>,
    fills: List<String>,
): ImageVector {
    val builder = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    )
    lines.forEach { d ->
        builder.addPath(
            pathData = addPathNodes(d),
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
    }
    fills.forEach { d ->
        builder.addPath(
            pathData = addPathNodes(d),
            fill = SolidColor(Color.Black),
            stroke = null,
        )
    }
    return builder.build()
}
