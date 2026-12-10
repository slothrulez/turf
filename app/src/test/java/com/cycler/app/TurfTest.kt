package com.cycler.app

import com.cycler.app.data.Pt
import com.cycler.app.data.TerritoryEngine
import com.cycler.app.data.TurfDemo
import com.cycler.app.data.TurfStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.PI

class TurfTest {
    @Test fun rejectsOpenRouteAndSmallDriftLoop() {
        val open = rectangle(0.0, 0.0, 520.0, 430.0).dropLast(1)
        assertFalse(TerritoryEngine.capture(TurfDemo.initial(), TurfDemo.YOU, open, "open").accepted)

        val tiny = rectangle(0.0, 0.0, 30.0, 24.0)
        assertFalse(TerritoryEngine.capture(TurfDemo.initial(), TurfDemo.YOU, tiny, "drift").accepted)
    }

    @Test fun closedLoopClaimsAreaAndStealsOnlyTheOverlap() {
        val start = TurfDemo.initial()
        val capture = TerritoryEngine.capture(start, TurfDemo.YOU, TurfDemo.captureRoute(), "claim")
        assertTrue(capture.accepted)
        assertTrue(capture.capturedM2 > 35_000.0)
        assertTrue(capture.stolenM2 > 15_000.0)
        assertTrue(capture.snapshot.territories.any { it.ownerId == TurfDemo.YOU && it.status == TurfStatus.CONTESTED })

        val steal = TerritoryEngine.capture(capture.snapshot, TurfDemo.NOVA, TurfDemo.stealRoute(), "steal")
        assertTrue(steal.accepted)
        assertTrue(steal.stolenM2 > 20_000.0)

        val previousLand = start.territories.sumOf { it.areaM2 }
        val claimedLand = steal.snapshot.territories.sumOf { it.areaM2 }
        val expectedLand = previousLand + capture.capturedM2 - capture.stolenM2 + steal.capturedM2 - steal.stolenM2
        assertEquals(expectedLand, claimedLand, 120.0)
    }

    private fun rectangle(cx: Double, cy: Double, width: Double, height: Double): List<Pt> = listOf(
        point(cx - width / 2, cy - height / 2), point(cx + width / 2, cy - height / 2),
        point(cx + width / 2, cy + height / 2), point(cx - width / 2, cy + height / 2), point(cx - width / 2, cy - height / 2),
    )

    private fun point(x: Double, y: Double) = Pt(
        TurfDemo.CENTER.lat + y / 110_574.0,
        TurfDemo.CENTER.lon + x / (111_320.0 * cos(TurfDemo.CENTER.lat * PI / 180.0)),
    )
}
