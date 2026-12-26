package com.lldroid.agent

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AnnotationModelTest {
    private val screenW = 1080
    private val screenH = 2400

    private fun parse(
        json: String,
        width: Int = screenW,
        height: Int = screenH,
        nowMs: Long = 10_000L,
        startId: Long = 1L,
    ): AnnotationParams.ParseResult =
        AnnotationParams.parse(JSONObject(json), width, height, nowMs, startId)

    private fun plan(
        json: String,
        width: Int = screenW,
        height: Int = screenH,
        nowMs: Long = 10_000L,
        startId: Long = 1L,
    ): AnnotationParams.ParseResult.Plan {
        val result = parse(json, width, height, nowMs, startId)
        assertTrue("expected Plan, got $result", result is AnnotationParams.ParseResult.Plan)
        return result as AnnotationParams.ParseResult.Plan
    }

    private fun invalid(
        json: String,
        width: Int = screenW,
        height: Int = screenH,
    ): String {
        val result = parse(json, width, height)
        assertTrue("expected Invalid, got $result", result is AnnotationParams.ParseResult.Invalid)
        return (result as AnnotationParams.ParseResult.Invalid).reason
    }

    // --- circle ---

    @Test
    fun circleInScreenPixels() {
        val p = plan("""{"action":"circle","x":500,"y":1000,"radius":80}""")
        assertEquals(AnnotationAction.CIRCLE, p.action)
        assertEquals(1, p.annotations.size)
        val a = p.annotations.single()
        assertEquals(AnnotationKind.CIRCLE, a.kind)
        assertEquals(1L, a.id)
        assertEquals(AnnotationRect(420f, 920f, 580f, 1080f), a.rect)
        assertEquals(500f, a.rect.centerX, 0.001f)
        assertEquals(1000f, a.rect.centerY, 0.001f)
        assertEquals(80f, a.rect.width / 2f, 0.001f)
        assertEquals(10_000L, a.createdAtMs)
        assertEquals(AnnotationParams.DEFAULT_TTL_MS, a.ttlMs)
        assertNull(a.color)
        assertEquals("", a.label)
    }

    @Test
    fun circleNormalizedCoordinates() {
        val p = plan(
            """{"action":"circle","x":0.5,"y":0.25,"radius":0.1,"normalized":true}""",
        )
        val rect = p.annotations.single().rect
        assertEquals(540f, rect.centerX, 0.01f)
        assertEquals(600f, rect.centerY, 0.01f)
        // Радиус нормализуется по меньшей стороне экрана: 0.1 * 1080 = 108.
        assertEquals(108f, rect.width / 2f, 0.01f)
    }

    @Test
    fun circleCenterClampedAndTinyRadiusUsesMinimum() {
        val p = plan("""{"action":"circle","x":-100,"y":99999,"radius":1}""")
        val rect = p.annotations.single().rect
        assertEquals(0f, rect.centerX, 0.001f)
        assertEquals(2400f, rect.centerY, 0.001f)
        assertEquals(AnnotationParams.MIN_RADIUS_PX, rect.width / 2f, 0.001f)
    }

    @Test
    fun circleValidationErrors() {
        assertTrue(invalid("""{"action":"circle","x":10,"y":10}""").contains("radius"))
        assertTrue(invalid("""{"action":"circle","x":10,"y":10,"radius":0}""").contains("radius"))
        assertTrue(invalid("""{"action":"circle","x":10,"y":10,"radius":-5}""").contains("radius"))
        assertTrue(invalid("""{"action":"circle","y":10,"radius":5}""").contains("x"))
        assertTrue(invalid("""{"action":"circle","x":"abc","y":10,"radius":5}""").contains("x"))
        assertTrue(invalid("""{"action":"circle","x":10,"y":10,"radius":5}""", width = 0)
            .contains("screen"))
    }

    @Test
    fun circleAcceptsAliasesRadiusRAndNumericStrings() {
        val p = plan("""{"action":"circle","x":"120","y":"340","r":"25"}""")
        val rect = p.annotations.single().rect
        assertEquals(120f, rect.centerX, 0.001f)
        assertEquals(340f, rect.centerY, 0.001f)
        assertEquals(25f, rect.width / 2f, 0.001f)
    }

    // --- highlight ---

    @Test
    fun highlightFromXyWidthHeight() {
        val p = plan("""{"action":"highlight","x":100,"y":200,"width":300,"height":150}""")
        assertEquals(AnnotationAction.HIGHLIGHT, p.action)
        val a = p.annotations.single()
        assertEquals(AnnotationKind.HIGHLIGHT, a.kind)
        assertEquals(AnnotationRect(100f, 200f, 400f, 350f), a.rect)
    }

    @Test
    fun highlightFromCornersOrdersAndClipsToScreen() {
        val p = plan("""{"action":"highlight","x1":1100,"y1":2400,"x2":1000,"y2":2300}""")
        assertEquals(AnnotationRect(1000f, 2300f, 1080f, 2400f), p.annotations.single().rect)
    }

    @Test
    fun highlightNormalized() {
        val p = plan(
            """{"action":"highlight","x":0.1,"y":0.2,"width":0.5,"height":0.25,"normalized":true}""",
        )
        val rect = p.annotations.single().rect
        assertEquals(108f, rect.left, 0.01f)
        assertEquals(480f, rect.top, 0.01f)
        assertEquals(108f + 540f, rect.right, 0.01f)
        assertEquals(480f + 600f, rect.bottom, 0.01f)
    }

    @Test
    fun highlightValidationErrors() {
        assertTrue(invalid("""{"action":"highlight","x":10,"y":10,"width":0,"height":20}""")
            .contains("width"))
        assertTrue(invalid("""{"action":"highlight","x":10,"y":10,"width":20,"height":-3}""")
            .contains("height"))
        assertTrue(invalid("""{"action":"highlight","x":10,"y":10,"width":2,"height":20}""")
            .contains("small"))
        val outside = invalid("""{"action":"highlight","x":2000,"y":3000,"width":100,"height":100}""")
        assertTrue(outside.contains("outside"))
        assertTrue(invalid("""{"action":"highlight","x1":10,"y1":10,"x2":20}""")
            .contains("y2"))
        val smallCorners = invalid("""{"action":"highlight","x1":10,"y1":10,"x2":12,"y2":20}""")
        assertTrue(smallCorners.contains("small"))
    }

    // --- text ---

    @Test
    fun textParsedAndClamped() {
        val p = plan("""{"action":"text","x":100,"y":200,"text":"Tap here"}""")
        assertEquals(AnnotationAction.TEXT, p.action)
        val a = p.annotations.single()
        assertEquals(AnnotationKind.TEXT, a.kind)
        assertEquals("Tap here", a.label)
        assertEquals(100f, a.rect.centerX, 0.001f)
        assertEquals(200f, a.rect.centerY, 0.001f)
    }

    @Test
    fun textAcceptsLabelAliasAndTruncatesLongText() {
        val p = plan("""{"action":"text","x":2000,"y":-50,"label":"hello"}""")
        val a = p.annotations.single()
        assertEquals("hello", a.label)
        assertEquals(1080f, a.rect.centerX, 0.001f)
        assertEquals(0f, a.rect.centerY, 0.001f)
        val long = "x".repeat(AnnotationParams.MAX_TEXT_LENGTH + 50)
        val q = plan("""{"action":"text","x":10,"y":10,"text":"$long"}""")
        assertEquals(AnnotationParams.MAX_TEXT_LENGTH, q.annotations.single().label.length)
    }

    @Test
    fun textValidationErrors() {
        assertTrue(invalid("""{"action":"text","x":10,"y":10}""").contains("text"))
        assertTrue(invalid("""{"action":"text","x":10,"y":10,"text":"   "}""").contains("text"))
        assertTrue(invalid("""{"action":"text","y":10,"text":"a"}""").contains("x"))
    }

    @Test
    fun textNormalized() {
        val p = plan("""{"action":"text","x":0.5,"y":0.5,"text":"mid","normalized":true}""")
        val rect = p.annotations.single().rect
        assertEquals(540f, rect.centerX, 0.01f)
        assertEquals(1200f, rect.centerY, 0.01f)
    }

    // --- clear / unknown / defaults ---

    @Test
    fun clearProducesClearPlan() {
        val p = plan("""{"action":"clear"}""")
        assertEquals(AnnotationAction.CLEAR, p.action)
        assertTrue(p.annotations.isEmpty())
        val alias = plan("""{"type":"clear"}""")
        assertEquals(AnnotationAction.CLEAR, alias.action)
        val flag = plan("""{"clear":true}""")
        assertEquals(AnnotationAction.CLEAR, flag.action)
    }

    @Test
    fun unknownOrMissingActionIsInvalid() {
        assertTrue(invalid("""{}""").contains("unknown action"))
        assertTrue(invalid("""{"action":"arrow","x":1,"y":2}""").contains("arrow"))
        assertTrue(invalid("""{"action":"batch"}""").contains("items"))
    }

    @Test
    fun ttlDefaultsClampsAndRejectsInvalid() {
        assertEquals(AnnotationParams.DEFAULT_TTL_MS,
            plan("""{"action":"circle","x":1,"y":1,"radius":5}""").ttlMs)
        assertEquals(2000L,
            plan("""{"action":"circle","x":1,"y":1,"radius":5,"ttl_ms":2000}""").ttlMs)
        assertEquals(AnnotationParams.MIN_TTL_MS,
            plan("""{"action":"circle","x":1,"y":1,"radius":5,"ttl_ms":10}""").ttlMs)
        assertEquals(AnnotationParams.MAX_TTL_MS,
            plan("""{"action":"circle","x":1,"y":1,"radius":5,"ttl_ms":999999}""").ttlMs)
        assertEquals(3000L,
            plan("""{"action":"circle","x":1,"y":1,"radius":5,"ttl":3}""").ttlMs)
        assertTrue(invalid("""{"action":"circle","x":1,"y":1,"radius":5,"ttl_ms":-1}""")
            .contains("positive"))
        assertTrue(invalid("""{"action":"circle","x":1,"y":1,"radius":5,"ttl_ms":"soon"}""")
            .contains("number"))
        assertEquals(1234L,
            plan("""{"action":"circle","x":1,"y":1,"radius":5,"ttl_ms":1234}""")
                .annotations.single().ttlMs)
    }

    @Test
    fun colorParsingAndValidation() {
        assertEquals(0xFFFF0000.toInt(), AnnotationParams.parseColor("#FF0000"))
        assertEquals(0xFF00FF00.toInt(), AnnotationParams.parseColor("00FF00"))
        assertEquals(0x80FF0000.toInt(), AnnotationParams.parseColor("#80FF0000"))
        assertNull(AnnotationParams.parseColor("#GGGGGG"))
        assertNull(AnnotationParams.parseColor(""))
        assertNull(AnnotationParams.parseColor(null))
        val p = plan("""{"action":"circle","x":1,"y":1,"radius":5,"color":"#80FF0000"}""")
        assertEquals(0x80FF0000.toInt(), p.annotations.single().color)
        assertTrue(invalid("""{"action":"circle","x":1,"y":1,"radius":5,"color":"red"}""")
            .contains("color"))
        assertEquals(
            AnnotationParams.DEFAULT_CIRCLE_COLOR,
            AnnotationParams.defaultColor(AnnotationKind.CIRCLE),
        )
        assertEquals(
            AnnotationParams.DEFAULT_HIGHLIGHT_COLOR,
            AnnotationParams.defaultColor(AnnotationKind.HIGHLIGHT),
        )
        assertEquals(
            AnnotationParams.DEFAULT_TEXT_COLOR,
            AnnotationParams.defaultColor(AnnotationKind.TEXT),
        )
    }

    // --- batch items ---

    @Test
    fun batchItemsProduceSeveralAnnotationsWithSequentialIds() {
        val p = plan(
            """
            {"items":[
              {"action":"circle","x":100,"y":200,"radius":40},
              {"action":"highlight","x":10,"y":20,"width":100,"height":50},
              {"action":"text","x":300,"y":400,"text":"ok"}
            ],"ttl_ms":5000}
            """.trimIndent(),
            startId = 41L,
        )
        assertEquals(AnnotationAction.MULTI, p.action)
        assertEquals(3, p.annotations.size)
        assertEquals(listOf(41L, 42L, 43L), p.annotations.map { it.id })
        assertEquals(
            listOf(AnnotationKind.CIRCLE, AnnotationKind.HIGHLIGHT, AnnotationKind.TEXT),
            p.annotations.map { it.kind },
        )
        assertEquals(5000L, p.ttlMs)
        assertTrue(p.annotations.all { it.ttlMs == 5000L })
        assertEquals(10_000L, p.annotations.first().createdAtMs)
    }

    @Test
    fun batchValidation() {
        assertTrue(invalid("""{"items":[]}""").contains("empty"))
        val nine = (1..9).joinToString(",") { """{"action":"circle","x":1,"y":1,"radius":5}""" }
        assertTrue(invalid("""{"items":[$nine]}""").contains("max"))
        assertTrue(invalid("""{"items":[{"action":"clear"}]}""").contains("clear"))
        assertTrue(invalid("""{"items":[{"action":"arrow"}]}""").contains("unknown action"))
        val reason = invalid(
            """{"items":[{"action":"circle","x":1,"y":1,"radius":5},{"action":"text","x":1,"y":1}]}""",
        )
        assertTrue(reason.contains("items[1]"))
        assertTrue(reason.contains("text"))
        assertTrue(invalid("""{"items":["oops"]}""").contains("object"))
        val normalized = plan(
            """{"items":[{"action":"circle","x":0.5,"y":0.5,"radius":0.05}],"normalized":true}""",
        )
        assertEquals(54f, normalized.annotations.single().rect.width / 2f, 0.01f)
    }

    // --- geometry ---

    @Test
    fun rectHelpers() {
        val r = AnnotationRect.fromPoints(300f, 400f, 100f, 50f)
        assertEquals(AnnotationRect(100f, 50f, 300f, 400f), r)
        assertEquals(200f, r.width, 0.001f)
        assertEquals(350f, r.height, 0.001f)
        assertEquals(200f, r.centerX, 0.001f)
        assertEquals(225f, r.centerY, 0.001f)
        assertEquals(AnnotationRect(90f, 40f, 310f, 410f), r.inflated(10f))
        assertFalse(r.isEmpty())

        val offLeft = AnnotationRect(-50f, 10f, -10f, 20f).clampTo(100f, 100f)
        assertTrue(offLeft.isEmpty())
        val partly = AnnotationRect(-50f, 10f, 25f, 200f).clampTo(100f, 100f)
        assertEquals(AnnotationRect(0f, 10f, 25f, 100f), partly)
        val circle = AnnotationRect.circle(50f, 60f, 10f)
        assertEquals(AnnotationRect(40f, 50f, 60f, 70f), circle)
        assertEquals(AnnotationRect(5f, 6f, 5f, 6f), AnnotationRect.point(5f, 6f))
    }

    // --- expiry / limits ---

    @Test
    fun annotationExpiryAndRemaining() {
        val a = ScreenAnnotation(
            id = 1,
            kind = AnnotationKind.CIRCLE,
            rect = AnnotationRect.circle(10f, 10f, 5f),
            createdAtMs = 1000L,
            ttlMs = 500L,
        )
        assertFalse(a.isExpired(1499L))
        assertTrue(a.isExpired(1500L))
        assertTrue(a.isExpired(9999L))
        assertEquals(500L, a.remainingMs(1000L))
        assertEquals(1L, a.remainingMs(1499L))
        assertEquals(0L, a.remainingMs(2000L))
        val persistent = a.copy(ttlMs = 0L)
        assertFalse(persistent.isExpired(Long.MAX_VALUE / 2))
        assertEquals(Long.MAX_VALUE, persistent.remainingMs(9999L))
    }

    @Test
    fun pruneExpiredRemovesOnlyExpired() {
        val base = AnnotationRect.circle(10f, 10f, 5f)
        val old = ScreenAnnotation(1, AnnotationKind.CIRCLE, base, createdAtMs = 0L, ttlMs = 1000L)
        val fresh = ScreenAnnotation(2, AnnotationKind.CIRCLE, base, createdAtMs = 900L, ttlMs = 1000L)
        assertEquals(listOf(fresh), AnnotationParams.pruneExpired(listOf(old, fresh), 1000L))
        assertEquals(listOf(old, fresh), AnnotationParams.pruneExpired(listOf(old, fresh), 999L))
    }

    @Test
    fun mergeVisibleKeepsNewestAndDropsExpired() {
        val base = AnnotationRect.circle(10f, 10f, 5f)
        val expired = (1L..3L).map {
            ScreenAnnotation(it, AnnotationKind.CIRCLE, base, createdAtMs = 0L, ttlMs = 100L)
        }
        val alive = (4L..15L).map {
            ScreenAnnotation(it, AnnotationKind.CIRCLE, base, createdAtMs = 1000L + it, ttlMs = 10_000L)
        }
        val incoming = (16L..18L).map {
            ScreenAnnotation(it, AnnotationKind.HIGHLIGHT, base, createdAtMs = 2000L, ttlMs = 10_000L)
        }
        val merged = AnnotationParams.mergeVisible(expired + alive, incoming, nowMs = 2000L)
        assertEquals(AnnotationParams.MAX_VISIBLE, merged.size)
        assertFalse(merged.any { it.id <= 3L })
        assertEquals((3L..18L).map { it }, merged.map { it.id })
        assertTrue(merged.takeLast(3).all { it.kind == AnnotationKind.HIGHLIGHT })

        // incoming вытесняет самые старые, если живых уже MAX_VISIBLE.
        val full = (1L..AnnotationParams.MAX_VISIBLE).map {
            ScreenAnnotation(it, AnnotationKind.CIRCLE, base, createdAtMs = it, ttlMs = 10_000L)
        }
        val one = ScreenAnnotation(100L, AnnotationKind.TEXT, base, createdAtMs = 100L, ttlMs = 10_000L)
        val trimmed = AnnotationParams.mergeVisible(full, listOf(one), nowMs = 100L + 1L)
        assertEquals(AnnotationParams.MAX_VISIBLE, trimmed.size)
        assertFalse(trimmed.any { it.id == 1L })
        assertTrue(trimmed.any { it.id == 100L })
        assertTrue(AnnotationParams.mergeVisible(full, listOf(one), 200L, maxVisible = 0).isEmpty())
    }

    @Test
    fun nextIdUsesMaximum() {
        val base = AnnotationRect.circle(10f, 10f, 5f)
        assertEquals(1L, AnnotationParams.nextId(emptyList()))
        val list = listOf(
            ScreenAnnotation(5, AnnotationKind.CIRCLE, base),
            ScreenAnnotation(12, AnnotationKind.CIRCLE, base),
            ScreenAnnotation(3, AnnotationKind.CIRCLE, base),
        )
        assertEquals(13L, AnnotationParams.nextId(list))
    }

    // --- serialization ---

    @Test
    fun codecRoundTripPreservesAllFields() {
        val original = listOf(
            ScreenAnnotation(
                id = 7,
                kind = AnnotationKind.CIRCLE,
                rect = AnnotationRect(10.5f, 20.25f, 30.75f, 40.5f),
                label = "",
                color = 0xFFFFC107.toInt(),
                createdAtMs = 123_456L,
                ttlMs = 4000L,
            ),
            ScreenAnnotation(
                id = 8,
                kind = AnnotationKind.TEXT,
                rect = AnnotationRect.point(50f, 60f),
                label = "Привет",
                color = null,
                createdAtMs = 123_500L,
                ttlMs = 9000L,
            ),
            ScreenAnnotation(
                id = 9,
                kind = AnnotationKind.HIGHLIGHT,
                rect = AnnotationRect(0f, 0f, 1080f, 2400f),
                label = "",
                color = 0x80112233.toInt(),
                createdAtMs = 999L,
                ttlMs = 0L,
            ),
        )
        val json = AnnotationCodec.serialize(original)
        val restored = AnnotationCodec.parse(json)
        assertEquals(original, restored)
    }

    @Test
    fun codecRejectsMalformedInput() {
        try {
            AnnotationCodec.parse("{not json")
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("invalid"))
        }
        try {
            AnnotationCodec.fromJson(JSONObject("""{"kind":"arrow","left":0,"top":0,"right":1,"bottom":1}"""))
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("kind"))
        }
        try {
            AnnotationCodec.fromJson(
                JSONObject("""{"kind":"circle","left":10,"top":0,"right":5,"bottom":1}"""),
            )
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("inverted"))
        }
        try {
            AnnotationCodec.fromJson(JSONObject("""{"kind":"circle","left":0,"top":0,"right":1}"""))
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("bottom"))
        }
        try {
            AnnotationCodec.parse("[1]")
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("not an object"))
        }
    }
}
