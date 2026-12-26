package com.lldroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionGeometryTest {

    // ---------------------------------------------------------------- VisionImageScale

    @Test
    fun visionScaleFitsPortraitPhone() {
        val scaled = VisionImageScale.fit(GeoSize(1080, 2400))
        assertEquals(GeoSize(480, 1056), scaled)
        assertTrue(VisionImageScale.isValid(scaled))
        assertTrue(scaled.longSide <= VisionImageScale.MAX_LONG_SIDE)
        assertEquals(0, scaled.width % VisionImageScale.ALIGNMENT)
        assertEquals(0, scaled.height % VisionImageScale.ALIGNMENT)
    }

    @Test
    fun visionScaleFitsLandscapePhone() {
        assertEquals(
            GeoSize(1056, 480),
            VisionImageScale.fit(GeoSize(2400, 1080)),
        )
    }

    @Test
    fun visionScaleFitsFullHdPortrait() {
        assertEquals(
            GeoSize(592, 1056),
            VisionImageScale.fit(GeoSize(1080, 1920)),
        )
    }

    @Test
    fun visionScaleSquareIsCappedAndAligned() {
        val scaled = VisionImageScale.fit(GeoSize(2000, 2000))
        assertEquals(GeoSize(1056, 1056), scaled)
        assertTrue(VisionImageScale.isValid(scaled))
    }

    @Test
    fun visionScaleDownscalesSmallUnalignedImage() {
        assertEquals(GeoSize(992, 496), VisionImageScale.fit(GeoSize(1000, 500)))
    }

    @Test
    fun visionScaleKeepsAlreadyAlignedSmallImage() {
        assertEquals(GeoSize(800, 400), VisionImageScale.fit(GeoSize(800, 400)))
    }

    @Test
    fun visionScaleTinyImageStillAligned() {
        val scaled = VisionImageScale.fit(GeoSize(20, 8))
        assertEquals(GeoSize(16, 16), scaled)
        assertTrue(VisionImageScale.isValid(scaled))
    }

    @Test
    fun visionScaleEveryDimensionIsValid() {
        val sizes = listOf(
            GeoSize(720, 1600),
            GeoSize(1440, 3200),
            GeoSize(3200, 1440),
            GeoSize(2340, 1080),
            GeoSize(1280, 720),
            GeoSize(4096, 2160),
            GeoSize(1080, 2400),
            GeoSize(2560, 1600),
        )
        for (source in sizes) {
            val scaled = VisionImageScale.fit(source)
            assertTrue("$source -> $scaled", VisionImageScale.isValid(scaled))
            assertTrue("long side for $source", scaled.longSide <= 1056)
            assertEquals("width % 16 for $source", 0, scaled.width % 16)
            assertEquals("height % 16 for $source", 0, scaled.height % 16)
        }
    }

    @Test
    fun visionScaleRejectsInvalidInput() {
        assertThrows(IllegalArgumentException::class.java) {
            VisionImageScale.fit(GeoSize(0, 100))
        }
        assertThrows(IllegalArgumentException::class.java) {
            VisionImageScale.fit(GeoSize(100, 100), maxLongSide = 8, alignment = 16)
        }
    }

    // ---------------------------------------------------------------- Rotation

    @Test
    fun rotationSwapsSizeForQuarterTurns() {
        val size = GeoSize(1080, 2400)
        assertEquals(size, Rotation.R0.rotateSize(size))
        assertEquals(GeoSize(2400, 1080), Rotation.R90.rotateSize(size))
        assertEquals(size, Rotation.R180.rotateSize(size))
        assertEquals(GeoSize(2400, 1080), Rotation.R270.rotateSize(size))
    }

    @Test
    fun rotationKeepsCenterInCenter() {
        val source = GeoSize(2000, 1000)
        val center = GeoPointF(1000.0, 500.0)
        val expected = mapOf(
            Rotation.R0 to GeoPointF(1000.0, 500.0),
            Rotation.R90 to GeoPointF(500.0, 1000.0),
            Rotation.R180 to GeoPointF(1000.0, 500.0),
            Rotation.R270 to GeoPointF(500.0, 1000.0),
        )
        for ((rotation, point) in expected) {
            val actual = rotation.rotatePoint(center, source)
            assertEquals(point.x, actual.x, 1e-9)
            assertEquals(point.y, actual.y, 1e-9)
        }
    }

    @Test
    fun rotationMovesCornersCorrectly() {
        val source = GeoSize(200, 100)
        val r90 = listOf(
            GeoPointF(0.0, 0.0) to GeoPointF(100.0, 0.0),
            GeoPointF(200.0, 0.0) to GeoPointF(100.0, 200.0),
            GeoPointF(200.0, 100.0) to GeoPointF(0.0, 200.0),
            GeoPointF(0.0, 100.0) to GeoPointF(0.0, 0.0),
        )
        for ((src, dst) in r90) {
            assertPoint(dst, Rotation.R90.rotatePoint(src, source))
        }
        assertPoint(
            GeoPointF(200.0, 100.0),
            Rotation.R180.rotatePoint(GeoPointF(0.0, 0.0), source),
        )
        assertPoint(
            GeoPointF(0.0, 200.0),
            Rotation.R270.rotatePoint(GeoPointF(0.0, 0.0), source),
        )
    }

    @Test
    fun unrotateIsInverseOfRotate() {
        val source = GeoSize(1080, 2400)
        val points = listOf(
            GeoPointF(0.0, 0.0),
            GeoPointF(1080.0, 0.0),
            GeoPointF(0.0, 2400.0),
            GeoPointF(1080.0, 2400.0),
            GeoPointF(123.5, 987.25),
        )
        for (rotation in Rotation.values()) {
            val rotatedSize = rotation.rotateSize(source)
            for (point in points) {
                val rotated = rotation.rotatePoint(point, source)
                val back = rotation.unrotatePoint(rotated, rotatedSize)
                assertEquals(point.x, back.x, 1e-9)
                assertEquals(point.y, back.y, 1e-9)
                val inverseBack = rotation.inverse.rotatePoint(rotated, rotatedSize)
                assertEquals(point.x, inverseBack.x, 1e-9)
                assertEquals(point.y, inverseBack.y, 1e-9)
            }
        }
    }

    @Test
    fun rotateRectPreservesHalfOpenEdges() {
        val source = GeoSize(2000, 1000)
        val rect = GeoRect(10, 20, 110, 220)
        assertEquals(rect, Rotation.R0.rotateRect(rect, source))
        assertEquals(
            GeoRect(780, 10, 980, 110),
            Rotation.R90.rotateRect(rect, source),
        )
        assertEquals(
            GeoRect(1890, 780, 1990, 980),
            Rotation.R180.rotateRect(rect, source),
        )
        assertEquals(
            GeoRect(20, 1890, 220, 1990),
            Rotation.R270.rotateRect(rect, source),
        )
        for (rotation in Rotation.values()) {
            val rotated = rotation.rotateRect(rect, source)
            val rotatedSize = rotation.rotateSize(source)
            assertEquals(rect, rotation.inverse.rotateRect(rotated, rotatedSize))
        }
    }

    @Test
    fun rotatePixelPointIsExactForIntegerGrid() {
        val source = GeoSize(4, 2)
        assertEquals(GeoPoint(1, 0), Rotation.R90.rotatePixelPoint(GeoPoint(0, 0), source))
        assertEquals(GeoPoint(1, 3), Rotation.R90.rotatePixelPoint(GeoPoint(3, 0), source))
        assertEquals(GeoPoint(0, 3), Rotation.R90.rotatePixelPoint(GeoPoint(3, 1), source))
        assertEquals(GeoPoint(0, 0), Rotation.R90.rotatePixelPoint(GeoPoint(0, 1), source))
        assertEquals(GeoPoint(3, 1), Rotation.R180.rotatePixelPoint(GeoPoint(0, 0), source))
        assertEquals(GeoPoint(0, 3), Rotation.R270.rotatePixelPoint(GeoPoint(0, 0), source))
    }

    @Test
    fun rotationParsingMatchesAndroidQuarterTurns() {
        assertEquals(Rotation.R0, Rotation.fromDegrees(0))
        assertEquals(Rotation.R90, Rotation.fromDegrees(90))
        assertEquals(Rotation.R180, Rotation.fromDegrees(180))
        assertEquals(Rotation.R270, Rotation.fromDegrees(270))
        assertEquals(Rotation.R270, Rotation.fromDegrees(-90))
        assertEquals(Rotation.R0, Rotation.fromQuarterTurns(0))
        assertEquals(Rotation.R270, Rotation.fromQuarterTurns(3))
        assertThrows(IllegalArgumentException::class.java) { Rotation.fromDegrees(45) }
        assertThrows(IllegalArgumentException::class.java) { Rotation.fromQuarterTurns(4) }
    }

    @Test
    fun displayBoundsForNaturalSwapsOnlyQuarterTurns() {
        val natural = GeoSize(1080, 2400)
        assertEquals(
            GeoRect(0, 0, 1080, 2400),
            ActionGeometry.displayBoundsForNatural(natural, Rotation.R0),
        )
        assertEquals(
            GeoRect(0, 0, 2400, 1080),
            ActionGeometry.displayBoundsForNatural(natural, Rotation.R90),
        )
        assertEquals(
            GeoRect(0, 0, 1080, 2400),
            ActionGeometry.displayBoundsForNatural(natural, Rotation.R180),
        )
        assertEquals(
            GeoRect(0, 0, 2400, 1080),
            ActionGeometry.displayBoundsForNatural(natural, Rotation.R270),
        )
        assertEquals(
            GeoRect(100, 50, 2500, 1130),
            ActionGeometry.displayBoundsForNatural(
                natural,
                Rotation.R90,
                GeoPoint(100, 50),
            ),
        )
    }

    // ---------------------------------------------------------------- Snap / clipping

    @Test
    fun snapPointRoundsHalfUpAndClampsInsideBounds() {
        val bounds = GeoRect(0, 0, 100, 100)
        assertEquals(GeoPoint(10, 21), ActionGeometry.snapPoint(GeoPointF(10.4, 20.5), bounds))
        assertEquals(GeoPoint(0, 0), ActionGeometry.snapPoint(GeoPointF(-0.1, -5.0), bounds))
        assertEquals(GeoPoint(99, 99), ActionGeometry.snapPoint(GeoPointF(99.6, 100.0), bounds))
        assertEquals(GeoPoint(51, 50), ActionGeometry.snapPoint(GeoPointF(50.5, 49.99), bounds))
    }

    @Test
    fun snapPointSupportsNonZeroOriginBounds() {
        val bounds = GeoRect(10, 20, 20, 30)
        assertEquals(GeoPoint(10, 20), ActionGeometry.snapPoint(GeoPointF(0.0, 0.0), bounds))
        assertEquals(GeoPoint(19, 29), ActionGeometry.snapPoint(GeoPointF(100.0, 100.0), bounds))
        assertEquals(GeoPoint(15, 25), ActionGeometry.snapPoint(GeoPointF(14.5, 24.5), bounds))
    }

    @Test
    fun snapRectOutwardClipsToBounds() {
        val bounds = GeoRect(0, 0, 100, 100)
        assertEquals(
            GeoRect(0, 0, 51, 61),
            ActionGeometry.snapRect(
                GeoRectF(-10.4, -20.2, 50.6, 60.4),
                bounds,
                SnapMode.OUTWARD,
            ),
        )
    }

    @Test
    fun snapRectNearestRoundsAndClips() {
        val bounds = GeoRect(0, 0, 100, 100)
        assertEquals(
            GeoRect(0, 0, 51, 60),
            ActionGeometry.snapRect(
                GeoRectF(-10.4, -20.2, 50.6, 60.4),
                bounds,
                SnapMode.NEAREST,
            ),
        )
    }

    @Test
    fun snapRectExactEdgesDoNotOverflowByFloatingError() {
        val bounds = GeoRect(0, 0, 100, 100)
        assertEquals(
            GeoRect(0, 0, 100, 100),
            ActionGeometry.snapRect(GeoRectF(0.0, 0.0, 100.0, 100.0), bounds),
        )
        assertEquals(
            GeoRect(0, 0, 100, 100),
            ActionGeometry.snapRect(
                GeoRectF(0.0000000001, 0.0000000001, 99.9999999999, 99.9999999999),
                bounds,
                SnapMode.OUTWARD,
            ),
        )
    }

    @Test
    fun snapRectTinyRectKeepsAtLeastOnePixelInsideBounds() {
        val bounds = GeoRect(0, 0, 100, 100)
        assertEquals(
            GeoRect(10, 20, 11, 21),
            ActionGeometry.snapRect(
                GeoRectF(10.1, 20.1, 10.2, 20.2),
                bounds,
                SnapMode.NEAREST,
            ),
        )
        assertEquals(
            GeoRect(99, 50, 100, 51),
            ActionGeometry.snapRect(
                GeoRectF(99.6, 50.1, 99.9, 50.2),
                bounds,
                SnapMode.OUTWARD,
            ),
        )
        assertEquals(
            GeoRect(99, 50, 100, 51),
            ActionGeometry.snapRect(
                GeoRectF(99.6, 50.1, 99.9, 50.2),
                bounds,
                SnapMode.NEAREST,
            ),
        )
    }

    @Test
    fun snapRectFullyOutsideReturnsEmptyInsideBoundsOrigin() {
        val bounds = GeoRect(10, 20, 30, 40)
        val right = ActionGeometry.snapRect(GeoRectF(200.0, 200.0, 300.0, 300.0), bounds)
        assertEquals(GeoRect(10, 20, 10, 20), right)
        assertTrue(right.isEmpty)
        val left = ActionGeometry.snapRect(GeoRectF(-50.0, -50.0, -10.0, -10.0), bounds)
        assertEquals(GeoRect(10, 20, 10, 20), left)
        val empty = ActionGeometry.snapRect(GeoRectF(15.0, 25.0, 15.0, 25.0), bounds)
        assertEquals(GeoRect(10, 20, 10, 20), empty)
    }

    @Test
    fun snapRectSupportsNonZeroOriginBounds() {
        val bounds = GeoRect(10, 20, 30, 40)
        assertEquals(
            GeoRect(10, 20, 30, 40),
            ActionGeometry.snapRect(GeoRectF(-5.0, -5.0, 100.0, 100.0), bounds),
        )
    }

    // ---------------------------------------------------------------- Geometry: full screen + insets

    private fun phoneGeometry(): ActionGeometry = ActionGeometry(
        displayBounds = GeoRect(0, 0, 1080, 2400),
        captureSize = GeoSize(1080, 2400),
        viewportBounds = GeoRect(0, 0, 1080, 2400),
        insets = GeoInsets(top = 80, bottom = 120),
        density = 2.75f,
    )

    @Test
    fun defaultWireSizeUsesVisionScale() {
        val geometry = phoneGeometry()
        assertEquals(GeoSize(480, 1056), geometry.wireSize)
        assertEquals(GeoRect(0, 80, 1080, 2280), geometry.contentBounds)
        assertEquals(GeoRect(0, 0, 1080, 2200), geometry.localViewBounds)
    }

    @Test
    fun wireViewPixelPipelineBasic() {
        val geometry = phoneGeometry()
        val center = GeoPointF(240.0, 528.0)
        assertPoint(GeoPointF(540.0, 1200.0), geometry.wireToDisplayPoint(center))
        assertPoint(GeoPointF(540.0, 1120.0), geometry.wireToViewPoint(center))
        assertEquals(GeoPoint(540, 1200), geometry.wireToPixelPoint(center))
        assertEquals(GeoPoint(540, 1200), geometry.viewToPixelPoint(GeoPointF(540.0, 1120.0)))
        assertPoint(GeoPointF(540.0, 1120.0), geometry.pixelToViewPoint(GeoPoint(540, 1200)))
        assertPoint(center, geometry.pixelToWirePoint(GeoPoint(540, 1200)))
    }

    @Test
    fun wireToViewExposesSystemInsetOffset() {
        val geometry = phoneGeometry()
        assertPoint(GeoPointF(0.0, 0.0), geometry.wireToDisplayPoint(GeoPointF(0.0, 0.0)))
        assertPoint(GeoPointF(0.0, -80.0), geometry.wireToViewPoint(GeoPointF(0.0, 0.0)))
        assertPoint(
            GeoPointF(240.0, 528.0),
            geometry.viewToWirePoint(GeoPointF(540.0, 1120.0)),
        )
        assertPoint(
            GeoPointF(0.0, 80.0),
            geometry.viewToDisplayPoint(GeoPointF(0.0, 0.0)),
        )
    }

    @Test
    fun wirePointClampsAtEdgesAndOutside() {
        val geometry = phoneGeometry()
        assertPoint(
            GeoPointF(1080.0, 2400.0),
            geometry.wireToDisplayPoint(GeoPointF(480.0, 1056.0)),
        )
        assertEquals(GeoPoint(1079, 2399), geometry.wireToPixelPoint(GeoPointF(480.0, 1056.0)))
        assertEquals(GeoPoint(0, 0), geometry.wireToPixelPoint(GeoPointF(-50.0, -50.0)))
        assertEquals(GeoPoint(1079, 2399), geometry.wireToPixelPoint(GeoPointF(1000.0, 2000.0)))
    }

    @Test
    fun wireRectMapsAndClipsToCaptureBounds() {
        val geometry = phoneGeometry()
        val rect = GeoRect(10, 20, 30, 40)
        val mapped = geometry.wireToDisplayRectF(rect)
        assertEquals(22.5, mapped.left, 1e-9)
        assertEquals(500.0 / 11.0, mapped.top, 1e-9)
        assertEquals(67.5, mapped.right, 1e-9)
        assertEquals(1000.0 / 11.0, mapped.bottom, 1e-9)
        assertEquals(GeoRect(22, 45, 68, 91), geometry.wireToDisplayRect(rect))
        assertEquals(GeoRect(22, 45, 68, 91), geometry.regionToScreenRect(rect))
        assertEquals(GeoRect(22, 45, 68, 91), geometry.ocrBoxToScreenRect(rect))
        assertEquals(GeoRect(0, 0, 1080, 2400), geometry.wireToDisplayRect(GeoRect(0, 0, 480, 1056)))
        assertEquals(
            GeoRect(0, 0, 1080, 2200),
            geometry.wireToViewRect(GeoRect(0, 0, 480, 1056)),
        )
    }

    @Test
    fun viewAndDisplayRectsRoundTrip() {
        val geometry = phoneGeometry()
        assertEquals(
            GeoRect(0, 80, 1080, 2280),
            geometry.viewToDisplayRect(GeoRect(0, 0, 1080, 2200)),
        )
        assertEquals(
            GeoRect(0, 0, 1080, 2200),
            geometry.displayToViewRect(GeoRect(0, 80, 1080, 2280)),
        )
        assertEquals(
            GeoRect(0, 0, 1080, 2200),
            geometry.displayToViewRect(GeoRect(0, 0, 1080, 2400)),
        )
        assertEquals(
            GeoRect(0, 0, 1080, 2400),
            geometry.viewToDisplayRect(GeoRect(-10000, -10000, 10000, 10000)),
        )
    }

    @Test
    fun pointBoundsValidation() {
        val geometry = phoneGeometry()
        assertTrue(geometry.isInsideDisplay(GeoPoint(0, 0)))
        assertTrue(geometry.isInsideDisplay(GeoPoint(1079, 2399)))
        assertFalse(geometry.isInsideDisplay(GeoPoint(1080, 0)))
        assertFalse(geometry.isInsideDisplay(GeoPoint(0, 2400)))
        assertTrue(geometry.isInsideCapture(GeoPoint(0, 0)))
        assertFalse(geometry.isInsideCapture(GeoPoint(1080, 0)))
        assertTrue(geometry.isInsideView(GeoPoint(540, 1120)))
        assertTrue(geometry.isInsideView(GeoPoint(540, 0)))
        assertFalse(geometry.isInsideView(GeoPoint(540, 2200)))
        assertFalse(geometry.isInsideView(GeoPoint(1080, 1120)))
    }

    @Test
    fun viewToPixelClampsIntoContentBounds() {
        val geometry = phoneGeometry()
        assertEquals(GeoPoint(0, 80), geometry.viewToPixelPoint(GeoPointF(0.0, 0.0)))
        assertEquals(GeoPoint(1079, 2279), geometry.viewToPixelPoint(GeoPointF(1080.0, 2200.0)))
        assertEquals(GeoPoint(0, 80), geometry.viewToPixelPoint(GeoPointF(-50.0, -50.0)))
        assertEquals(GeoPoint(1079, 2279), geometry.viewToPixelPoint(GeoPointF(9000.0, 9000.0)))
    }

    // ---------------------------------------------------------------- Foldable / multi-display

    @Test
    fun foldableViewportWithInsetsAndSecondaryDisplayOrigin() {
        val geometry = ActionGeometry(
            displayId = 2,
            displayBounds = GeoRect(1920, 0, 3840, 2160),
            captureSize = GeoSize(1920, 2160),
            viewportBounds = GeoRect(2000, 100, 3400, 2000),
            insets = GeoInsets(left = 40, top = 60, right = 20, bottom = 80),
            density = 2.5f,
        )
        assertEquals(GeoSize(944, 1056), geometry.wireSize)
        assertEquals(GeoRect(2040, 160, 3380, 1920), geometry.contentBounds)
        assertEquals(GeoRect(0, 0, 1340, 1760), geometry.localViewBounds)

        val center = GeoPointF(472.0, 528.0)
        assertPoint(GeoPointF(2880.0, 1080.0), geometry.wireToDisplayPoint(center))
        assertPoint(GeoPointF(840.0, 920.0), geometry.wireToViewPoint(center))
        assertEquals(GeoPoint(2880, 1080), geometry.wireToPixelPoint(center))
        assertEquals(
            GeoPoint(2880, 1080),
            geometry.viewToPixelPoint(GeoPointF(840.0, 920.0)),
        )

        val contentOriginInWire = geometry.displayToWirePoint(GeoPointF(2040.0, 160.0))
        assertPoint(GeoPointF(0.0, 0.0), geometry.wireToViewPoint(contentOriginInWire))
        assertEquals(
            GeoPoint(2040, 160),
            geometry.wireToPixelPoint(contentOriginInWire),
        )

        assertEquals(
            GeoRect(2040, 160, 3380, 1920),
            geometry.viewToDisplayRect(GeoRect(0, 0, 1340, 1760)),
        )
        assertEquals(
            GeoRect(0, 0, 1340, 1760),
            geometry.wireToViewRect(GeoRect(0, 0, 944, 1056)),
        )
        assertEquals(GeoPoint(2040, 160), geometry.viewToPixelPoint(GeoPointF(-5.0, -5.0)))
        assertEquals(GeoPoint(3379, 1919), geometry.viewToPixelPoint(GeoPointF(5000.0, 5000.0)))
        assertTrue(geometry.checkConsistency().ok)
    }

    @Test
    fun windowCaptureMapsOnlyCapturedRegion() {
        val capture = GeoRect(2000, 100, 3400, 2000)
        val geometry = ActionGeometry(
            displayBounds = GeoRect(1920, 0, 3840, 2160),
            captureSize = GeoSize(1400, 1900),
            viewportBounds = capture,
            insets = GeoInsets.Zero,
            captureBounds = capture,
            density = 2f,
        )
        assertEquals(GeoSize(784, 1056), geometry.wireSize)
        assertPoint(GeoPointF(2000.0, 100.0), geometry.wireToDisplayPoint(GeoPointF(0.0, 0.0)))
        assertPoint(
            GeoPointF(2700.0, 1050.0),
            geometry.wireToDisplayPoint(GeoPointF(392.0, 528.0)),
        )
        assertEquals(GeoPoint(2700, 1050), geometry.wireToPixelPoint(GeoPointF(392.0, 528.0)))
        assertEquals(GeoRect(2000, 100, 3400, 2000), geometry.wireToDisplayRect(GeoRect(0, 0, 784, 1056)))
        assertTrue(geometry.checkConsistency().ok)
    }

    // ---------------------------------------------------------------- Rotation in geometry

    @Test
    fun rotation90MapsNaturalPortraitCaptureToLandscapeDisplay() {
        val natural = GeoSize(1080, 2400)
        val bounds = ActionGeometry.displayBoundsForNatural(natural, Rotation.R90)
        val geometry = ActionGeometry(
            displayBounds = bounds,
            captureSize = natural,
            rotation = Rotation.R90,
        )
        assertEquals(GeoRect(0, 0, 2400, 1080), geometry.displayBounds)
        assertEquals(GeoSize(480, 1056), geometry.wireSize)
        assertEquals(GeoSize(1056, 480), geometry.orientedWireSize)

        val center = GeoPointF(240.0, 528.0)
        assertPoint(GeoPointF(1200.0, 540.0), geometry.wireToDisplayPoint(center))
        assertPoint(GeoPointF(1200.0, 540.0), geometry.wireToViewPoint(center))
        assertEquals(GeoPoint(1200, 540), geometry.wireToPixelPoint(center))

        // Верхний левый угол исходника уходит в верхний правый угол повёрнутого экрана.
        assertEquals(GeoPoint(2399, 0), geometry.wireToPixelPoint(GeoPointF(0.0, 0.0)))
        assertEquals(GeoPoint(2399, 1079), geometry.wireToPixelPoint(GeoPointF(480.0, 0.0)))
        assertEquals(GeoPoint(0, 0), geometry.wireToPixelPoint(GeoPointF(0.0, 1056.0)))
        assertEquals(GeoPoint(0, 1079), geometry.wireToPixelPoint(GeoPointF(480.0, 1056.0)))

        assertEquals(
            GeoRect(0, 0, 2400, 1080),
            geometry.wireToDisplayRect(GeoRect(0, 0, 480, 1056)),
        )
        assertEquals(
            GeoRect(0, 0, 1080, 2400),
            geometry.wireRectToCaptureRect(GeoRect(0, 0, 480, 1056)),
        )
        assertPoint(
            GeoPointF(540.0, 1200.0),
            geometry.displayPointToCapturePoint(GeoPointF(1200.0, 540.0)),
        )
        assertPoint(
            GeoPointF(240.0, 528.0),
            geometry.pixelToWirePoint(GeoPoint(1200, 540)),
        )
        assertTrue(geometry.checkConsistency().ok)
    }

    @Test
    fun rotation180MapsNaturalCaptureUpsideDown() {
        val natural = GeoSize(1080, 2400)
        val geometry = ActionGeometry(
            displayBounds = GeoRect(0, 0, 1080, 2400),
            captureSize = natural,
            rotation = Rotation.R180,
        )
        val center = GeoPointF(240.0, 528.0)
        assertPoint(GeoPointF(540.0, 1200.0), geometry.wireToDisplayPoint(center))
        assertEquals(GeoPoint(540, 1200), geometry.wireToPixelPoint(center))
        assertEquals(GeoPoint(1079, 2399), geometry.wireToPixelPoint(GeoPointF(0.0, 0.0)))
        assertEquals(GeoPoint(0, 0), geometry.wireToPixelPoint(GeoPointF(480.0, 1056.0)))
        assertEquals(
            GeoRect(0, 0, 1080, 2400),
            geometry.wireToDisplayRect(GeoRect(0, 0, 480, 1056)),
        )
        assertTrue(geometry.checkConsistency().ok)
    }

    @Test
    fun rotation270MapsNaturalCaptureToLandscapeDisplay() {
        val natural = GeoSize(1080, 2400)
        val bounds = ActionGeometry.displayBoundsForNatural(natural, Rotation.R270)
        val geometry = ActionGeometry(
            displayBounds = bounds,
            captureSize = natural,
            rotation = Rotation.R270,
        )
        val center = GeoPointF(240.0, 528.0)
        assertPoint(GeoPointF(1200.0, 540.0), geometry.wireToDisplayPoint(center))
        assertEquals(GeoPoint(1200, 540), geometry.wireToPixelPoint(center))
        assertEquals(GeoPoint(0, 1079), geometry.wireToPixelPoint(GeoPointF(0.0, 0.0)))
        assertEquals(GeoPoint(0, 0), geometry.wireToPixelPoint(GeoPointF(480.0, 0.0)))
        assertEquals(
            GeoRect(0, 0, 2400, 1080),
            geometry.wireToDisplayRect(GeoRect(0, 0, 480, 1056)),
        )
        assertTrue(geometry.checkConsistency().ok)
    }

    @Test
    fun everyRotationKeepsPointsAndRectsInsideBounds() {
        val natural = GeoSize(1080, 2400)
        val samples = listOf(
            GeoPointF(0.0, 0.0),
            GeoPointF(480.0, 0.0),
            GeoPointF(0.0, 1056.0),
            GeoPointF(480.0, 1056.0),
            GeoPointF(123.0, 456.0),
        )
        for (rotation in Rotation.values()) {
            val geometry = ActionGeometry(
                displayBounds = ActionGeometry.displayBoundsForNatural(natural, rotation),
                captureSize = natural,
                rotation = rotation,
                insets = GeoInsets(top = 24, bottom = 24),
            )
            val report = geometry.checkConsistency()
            assertTrue("$rotation: ${report.issues}", report.ok)
            for (sample in samples) {
                val pixel = geometry.wireToPixelPoint(sample)
                assertTrue("$rotation pixel $pixel", geometry.isInsideDisplay(pixel))
                assertTrue("$rotation capture $pixel", geometry.isInsideCapture(pixel))
                val back = geometry.pixelToWirePoint(pixel)
                assertTrue("$rotation back $back", back.x in -1.0..481.0)
                assertTrue("$rotation back $back", back.y in -1.0..1057.0)
            }
            assertEquals(
                geometry.captureBounds,
                geometry.wireToDisplayRect(
                    GeoRect(0, 0, geometry.wireSize.width, geometry.wireSize.height),
                ),
            )
            assertEquals(
                GeoRect(0, 0, natural.width, natural.height),
                geometry.wireRectToCaptureRect(
                    GeoRect(0, 0, geometry.wireSize.width, geometry.wireSize.height),
                ),
            )
        }
    }

    // ---------------------------------------------------------------- Vision/OCR/capture exact scale

    private fun exactScaleGeometry(): ActionGeometry = ActionGeometry(
        displayBounds = GeoRect(0, 0, 1024, 2048),
        captureSize = GeoSize(2048, 4096),
        viewportBounds = GeoRect(0, 0, 1024, 2048),
        insets = GeoInsets(top = 40, bottom = 80),
        density = 2f,
        wireSize = GeoSize(512, 1024),
    )

    @Test
    fun seeRegionAndOcrMapToScreenPixels() {
        val geometry = exactScaleGeometry()
        assertEquals(GeoPoint(20, 40), geometry.seePointToScreenPoint(GeoPointF(10.0, 20.0)))
        assertEquals(GeoPoint(512, 1024), geometry.seePointToScreenPoint(GeoPointF(256.0, 512.0)))
        assertEquals(
            GeoRect(20, 40, 60, 80),
            geometry.regionToScreenRect(GeoRect(10, 20, 30, 40)),
        )
        assertEquals(
            GeoRect(20, 40, 60, 80),
            geometry.ocrBoxToScreenRect(GeoRect(10, 20, 30, 40)),
        )
        assertPoint(
            GeoPointF(10.0, 20.0),
            geometry.screenPointToWirePoint(GeoPoint(20, 40)),
        )
        assertEquals(
            GeoRect(10, 20, 30, 40),
            geometry.screenRectToWireRect(GeoRect(20, 40, 60, 80)),
        )
        assertEquals(
            GeoRect(20, 0, 60, 20),
            geometry.wireToViewRect(GeoRect(10, 10, 30, 30)),
        )
        assertTrue(geometry.checkConsistency().ok)
    }

    @Test
    fun visionRectsAreClippedAndRoundedInsideBounds() {
        val geometry = exactScaleGeometry()
        assertEquals(
            GeoRect(0, 0, 20, 20),
            geometry.ocrBoxToScreenRect(GeoRect(-10, -10, 10, 10)),
        )
        assertEquals(
            GeoRect(1000, 2020, 1024, 2048),
            geometry.ocrBoxToScreenRect(GeoRect(500, 1010, 600, 1100)),
        )
        val outside = geometry.regionToScreenRect(GeoRect(-100, -100, -50, -50))
        assertTrue(outside.isEmpty)
        assertEquals(GeoRect(0, 0, 0, 0), outside)
        assertEquals(
            GeoRect(0, 0, 1024, 1928),
            geometry.wireToViewRect(GeoRect(0, 20, 512, 984)),
        )
    }

    @Test
    fun rawCaptureCoordinatesRoundTrip() {
        val geometry = exactScaleGeometry()
        assertPoint(
            GeoPointF(400.0, 800.0),
            geometry.wirePointToCapturePoint(GeoPointF(100.0, 200.0)),
        )
        assertPoint(
            GeoPointF(100.0, 200.0),
            geometry.capturePointToWirePoint(GeoPointF(400.0, 800.0)),
        )
        assertPoint(
            GeoPointF(400.0, 800.0),
            geometry.displayPointToCapturePoint(GeoPointF(200.0, 400.0)),
        )
        assertPoint(
            GeoPointF(200.0, 400.0),
            geometry.capturePointToDisplayPoint(GeoPointF(400.0, 800.0)),
        )
        assertEquals(
            GeoRect(40, 80, 120, 160),
            geometry.wireRectToCaptureRect(GeoRect(10, 20, 30, 40)),
        )
        assertEquals(
            GeoRect(10, 20, 30, 40),
            geometry.captureRectToWireRect(GeoRect(40, 80, 120, 160)),
        )
        assertEquals(
            GeoRect(40, 80, 120, 160),
            geometry.displayRectToCaptureRect(GeoRect(20, 40, 60, 80)),
        )
        assertEquals(
            GeoRect(20, 40, 60, 80),
            geometry.captureRectToDisplayRect(GeoRect(40, 80, 120, 160)),
        )
    }

    @Test
    fun rawCaptureMappingHonoursRotation() {
        val natural = GeoSize(1080, 2400)
        val geometry = ActionGeometry(
            displayBounds = ActionGeometry.displayBoundsForNatural(natural, Rotation.R90),
            captureSize = natural,
            rotation = Rotation.R90,
        )
        assertPoint(
            GeoPointF(540.0, 1200.0),
            geometry.displayPointToCapturePoint(GeoPointF(1200.0, 540.0)),
        )
        assertEquals(
            GeoRect(0, 0, 1080, 2400),
            geometry.displayRectToCaptureRect(GeoRect(0, 0, 2400, 1080)),
        )
    }

    // ---------------------------------------------------------------- Density & insets

    @Test
    fun densityConvertsDpAndPx() {
        val geometry = phoneGeometry()
        assertEquals(66.0, geometry.dpToPx(24f), 1e-6)
        assertEquals(28, geometry.dpToPxRounded(10f))
        assertEquals(24.0, geometry.pxToDp(66), 1e-9)
        assertEquals(24.0, geometry.pxToDp(66.0), 1e-9)
        assertEquals(GeoInsets(32, 48, 32, 48), GeoInsets.fromDp(16f, 24f, 16f, 24f, 2f))
        assertEquals(GeoInsets(28, 0, 0, 28), GeoInsets.fromDp(10f, 0f, 0f, 10f, 2.75f))
    }

    @Test
    fun densityAndInsetsRejectInvalidValues() {
        assertThrows(IllegalArgumentException::class.java) {
            GeoInsets(left = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            GeoInsets.fromDp(leftDp = -1f, density = 2f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            GeoInsets.fromDp(leftDp = 1f, density = 0f)
        }
    }

    // ---------------------------------------------------------------- Tap/see consistency

    @Test
    fun tapConsistentWithSeePoint() {
        val geometry = phoneGeometry()
        val see = GeoPointF(240.0, 528.0)
        assertTrue(geometry.isTapConsistentWithSee(see, GeoPoint(540, 1200), 1.5))
        assertTrue(geometry.isTapConsistentWithSee(see, GeoPoint(541, 1201), 1.5))
        assertFalse(geometry.isTapConsistentWithSee(see, GeoPoint(570, 1200), 1.5))
        assertThrows(IllegalArgumentException::class.java) {
            geometry.isTapConsistentWithSee(see, GeoPoint(540, 1200), -1.0)
        }
    }

    @Test
    fun consistencyReportForPhoneGeometry() {
        val report = phoneGeometry().checkConsistency()
        assertTrue(report.issues.toString(), report.ok)
        assertTrue(report.maxWireRoundTripPx < 1e-6)
        assertTrue(report.maxViewRoundTripPx < 1e-6)
        assertTrue(report.maxTapSeeErrorPx <= 1.0)
        assertTrue(report.aspectDistortion < 0.02)
    }

    @Test
    fun consistencyReportFailsWithTooTightToleranceForPixelRounding() {
        val geometry = ActionGeometry(
            displayBounds = GeoRect(0, 0, 1001, 2001),
            captureSize = GeoSize(1001, 2001),
            wireSize = GeoSize(480, 1056),
        )
        val strict = geometry.checkConsistency(tolerancePx = 0.1)
        assertFalse(strict.ok)
        assertTrue(strict.maxTapSeeErrorPx > 0.1)
        assertTrue(strict.issues.isNotEmpty())
    }

    // ---------------------------------------------------------------- Validation

    @Test
    fun constructorValidatesGeometryInvariants() {
        val display = GeoRect(0, 0, 1080, 2400)
        assertThrows(IllegalArgumentException::class.java) {
            ActionGeometry(display, GeoSize(1080, 2400), density = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ActionGeometry(display, GeoSize(1080, 2400), density = Float.NaN)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ActionGeometry(GeoRect(0, 0, 0, 100), GeoSize(100, 100))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ActionGeometry(
                display,
                GeoSize(1080, 2400),
                viewportBounds = GeoRect(1000, 0, 1200, 100),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ActionGeometry(
                display,
                GeoSize(1080, 2400),
                viewportBounds = GeoRect(0, 0, 100, 100),
                insets = GeoInsets(left = 60, right = 60),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ActionGeometry(
                display,
                GeoSize(1080, 2400),
                captureBounds = GeoRect(-10, 0, 50, 50),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ActionGeometry(display, GeoSize(0, 2400))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ActionGeometry(display, GeoSize(1080, 2400), wireSize = GeoSize(0, 100))
        }
    }

    @Test
    fun primitivesValidateInvalidValues() {
        assertThrows(IllegalArgumentException::class.java) { GeoRect(10, 0, 5, 10) }
        assertThrows(IllegalArgumentException::class.java) { GeoRectF(0.0, 0.0, -1.0, 1.0) }
        assertThrows(IllegalArgumentException::class.java) { GeoRectF(0.0, 0.0, Double.NaN, 1.0) }
        assertThrows(IllegalArgumentException::class.java) { GeoPointF(Double.NaN, 0.0) }
        assertThrows(IllegalArgumentException::class.java) {
            ActionGeometry.snapPoint(GeoPointF(1.0, 1.0), GeoRect(0, 0, 0, 0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ActionGeometry.snapRect(GeoRectF(0.0, 0.0, 1.0, 1.0), GeoRect(0, 0, 0, 0))
        }
    }

    // ---------------------------------------------------------------- Helpers

    private fun assertPoint(expected: GeoPointF, actual: GeoPointF, eps: Double = 1e-9) {
        assertEquals(expected.x, actual.x, eps)
        assertEquals(expected.y, actual.y, eps)
    }
}
