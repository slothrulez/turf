package com.cycler.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.Polygon
import org.locationtech.jts.geom.PrecisionModel
import org.locationtech.jts.geom.util.GeometryFixer
import org.locationtech.jts.operation.overlayng.OverlayNG
import org.locationtech.jts.operation.overlayng.OverlayNGRobust
import java.io.File
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class TurfStatus { SECURE, RECENT, CONTESTED }

data class TurfPlayer(
    val id: String,
    val name: String,
    val team: String,
    val color: String,
    val isLocal: Boolean = false,
    val distanceM: Double = 0.0,
    val territoriesCaptured: Int = 0,
    val territoriesStolen: Int = 0,
)

/** A polygon is stored as GeoJSON-style rings: the outer boundary, then any holes. */
data class TurfTerritory(
    val id: String,
    val ownerId: String,
    val rings: List<List<Pt>>,
    val areaM2: Double,
    val status: TurfStatus,
    val capturedAt: Long,
    val activityId: String,
)

data class TurfActivity(
    val id: String,
    val playerId: String,
    val sport: String,
    val distanceM: Double,
    val capturedM2: Double,
    val stolenM2: Double,
    val createdAt: Long,
    val route: List<Pt>,
)

data class TurfEvent(val id: String, val text: String, val createdAt: Long, val color: String)

data class TurfSnapshot(
    val players: List<TurfPlayer>,
    val territories: List<TurfTerritory>,
    val activities: List<TurfActivity>,
    val events: List<TurfEvent>,
    val demoMode: Boolean = true,
)

data class CaptureResult(
    val snapshot: TurfSnapshot,
    val accepted: Boolean,
    val capturedM2: Double = 0.0,
    val stolenM2: Double = 0.0,
    val reason: String? = null,
)

/**
 * Converts a closed recorded loop into a repaired JTS polygon, then applies a robust overlay:
 * the new owner's polygon is removed from every earlier claim before the new claim is added.
 * Coordinates are projected to a local metre grid for each operation.
 */
object TerritoryEngine {
    private val factory = GeometryFactory(PrecisionModel(), 0)
    const val MIN_ROUTE_M = 650.0
    const val MIN_AREA_M2 = 12_000.0
    const val MAX_AREA_M2 = 12_000_000.0
    const val CLOSE_M = 75.0

    fun capture(
        snapshot: TurfSnapshot,
        ownerId: String,
        route: List<Pt>,
        activityId: String,
        now: Long = System.currentTimeMillis(),
    ): CaptureResult {
        val rejected = { reason: String -> CaptureResult(snapshot, false, reason = reason) }
        val prepared = prepare(route) ?: return rejected(reason(route))
        val (capture, refLat, refLon) = prepared
        val owner = snapshot.players.firstOrNull { it.id == ownerId } ?: return rejected("Player profile not found")
        return try {
            val next = ArrayList<TurfTerritory>()
            var stolen = 0.0
            var alreadyOwned = 0.0
            for (territory in snapshot.territories) {
                if (!near(territory.rings, route)) {
                    next.add(territory)
                    continue
                }
                val existing = territoryGeometry(territory.rings, refLat, refLon)
                val overlap = robust(existing, capture, OverlayNG.INTERSECTION)
                if (overlap.area <= 0.01) {
                    next.add(territory)
                    continue
                }
                if (territory.ownerId == ownerId) alreadyOwned += overlap.area
                if (territory.ownerId != ownerId) stolen += overlap.area
                val rest = robust(existing, capture, OverlayNG.DIFFERENCE)
                val parts = polygons(rest)
                parts.forEachIndexed { index, part ->
                    val rings = fromPolygon(part, refLat, refLon)
                    if (rings.isNotEmpty() && part.area > 0.01) {
                        next.add(
                            territory.copy(
                                id = if (parts.size == 1) territory.id else "${territory.id}-$index-${UUID.randomUUID().toString().take(4)}",
                                rings = rings,
                                areaM2 = part.area,
                            )
                        )
                    }
                }
            }
            val capturedParts = polygons(capture)
            if (capturedParts.isEmpty()) return rejected("That loop did not enclose a mappable area")
            capturedParts.forEach { part ->
                val rings = fromPolygon(part, refLat, refLon)
                if (rings.isNotEmpty()) next.add(
                    TurfTerritory(
                        id = UUID.randomUUID().toString(), ownerId = ownerId, rings = rings,
                        areaM2 = part.area, status = if (stolen > 1.0) TurfStatus.CONTESTED else TurfStatus.RECENT,
                        capturedAt = now, activityId = activityId,
                    )
                )
            }
            val captured = (capture.area - alreadyOwned).coerceAtLeast(0.0)
            val capturedKm = captured / 1_000_000.0
            val stolenKm = stolen / 1_000_000.0
            val label = if (owner.isLocal) "You" else owner.name
            val message = if (stolen > 1.0) "$label captured ${fmtArea(capturedKm)} · ${fmtArea(stolenKm)} stolen"
                else "$label captured ${fmtArea(capturedKm)} of new turf"
            val event = TurfEvent(UUID.randomUUID().toString(), message, now, owner.color)
            CaptureResult(snapshot.copy(territories = next, events = (listOf(event) + snapshot.events).take(12)), true, captured, stolen)
        } catch (_: Exception) {
            rejected("The loop could not be mapped safely. Try a clean, closed route.")
        }
    }

    fun prepare(route: List<Pt>): Triple<Geometry, Double, Double>? {
        if (route.size < 4 || route.any { it.brk || !it.lat.isFinite() || !it.lon.isFinite() }) return null
        val clean = simplify(route, 4.0)
        if (clean.size < 4 || Geo.dist(clean.first(), clean.last()) > CLOSE_M) return null
        val distance = Geo.length(route)
        if (distance < MIN_ROUTE_M) return null
        val refLat = clean.map { it.lat }.average()
        val refLon = clean.first().lon
        val ring = clean.map { project(it, refLat, refLon) }.toMutableList()
        if (ring.first().distance(ring.last()) > 0.01) ring.add(ring.first())
        if (ring.size < 5) return null
        val polygon = factory.createPolygon(factory.createLinearRing(ring.toTypedArray()))
        val fixed = polygonal(GeometryFixer.fix(polygon)) ?: return null
        if (!fixed.isValid || fixed.area !in MIN_AREA_M2..MAX_AREA_M2 || fixed.length < 300.0) return null
        return Triple(fixed, refLat, refLon)
    }

    fun reason(route: List<Pt>): String = when {
        route.size < 4 -> "Record a longer route to trace a loop"
        route.any { it.brk } -> "GPS break detected · this route is not safe to claim"
        route.size > 1 && Geo.dist(route.first(), route.last()) > CLOSE_M -> "Loop not closed · finish within 75 m of your start"
        Geo.length(route) < MIN_ROUTE_M -> "Loop is too small · record at least 650 m"
        else -> {
            val shape = runCatching { prepare(route) }.getOrNull()
            when {
                shape == null -> "No clean territory inside this loop · try a wider loop"
                shape.first.area < MIN_AREA_M2 -> "Loop encloses too little area · make a wider loop"
                shape.first.area > MAX_AREA_M2 -> "Loop is too large to claim safely"
                else -> "Route saved · this loop did not create a valid area"
            }
        }
    }

    fun fmtArea(km2: Double): String = String.format(java.util.Locale.US, "%.2f km²", km2)

    fun polygonGeoJson(route: List<Pt>): JSONObject? {
        val prepared = prepare(route) ?: return null
        val (geometry, refLat, refLon) = prepared
        val parts = polygons(geometry)
        fun coordinates(poly: Polygon) = JSONArray().also { rings ->
            fromPolygon(poly, refLat, refLon).forEach { ring ->
                rings.put(JSONArray().also { coords -> ring.forEach { coords.put(JSONArray().put(it.lon).put(it.lat)) } })
            }
        }
        val geo = if (parts.size == 1) JSONObject().put("type", "Polygon").put("coordinates", coordinates(parts.first()))
        else JSONObject().put("type", "MultiPolygon").put("coordinates", JSONArray().also { a -> parts.forEach { a.put(coordinates(it)) } })
        return JSONObject().put("type", "Feature").put("properties", JSONObject()).put("geometry", geo)
    }

    private fun robust(a: Geometry, b: Geometry, op: Int): Geometry = try {
        OverlayNGRobust.overlay(a, b, op)
    } catch (_: Exception) {
        when (op) {
            OverlayNG.INTERSECTION -> a.intersection(b)
            else -> a.difference(b)
        }
    }

    private fun polygonal(g: Geometry): Geometry? {
        val fixed = if (g.isValid) g else GeometryFixer.fix(g)
        val parts = polygons(fixed)
        return when {
            parts.isEmpty() -> null
            parts.size == 1 -> parts.first()
            else -> factory.createMultiPolygon(parts.toTypedArray())
        }
    }

    private fun polygons(g: Geometry): List<Polygon> = when (g) {
        is Polygon -> listOf(g)
        else -> (0 until g.numGeometries).mapNotNull { g.getGeometryN(it) as? Polygon }
    }

    private fun territoryGeometry(rings: List<List<Pt>>, refLat: Double, refLon: Double): Geometry {
        val shell = ring(rings.first(), refLat, refLon)
        val holes = rings.drop(1).map { ring(it, refLat, refLon) }.toTypedArray()
        return polygonal(factory.createPolygon(shell, holes)) ?: throw IllegalArgumentException("Invalid territory")
    }

    private fun ring(points: List<Pt>, refLat: Double, refLon: Double) = factory.createLinearRing(
        (points.map { project(it, refLat, refLon) }.let { pts -> if (pts.first().distance(pts.last()) < 0.01) pts else pts + pts.first() }).toTypedArray()
    )

    private fun fromPolygon(polygon: Polygon, refLat: Double, refLon: Double): List<List<Pt>> = buildList {
        add(polygon.exteriorRing.coordinates.map { unproject(it, refLat, refLon) })
        for (i in 0 until polygon.numInteriorRing) {
            add(polygon.getInteriorRingN(i).coordinates.map { unproject(it, refLat, refLon) })
        }
    }

    private fun project(p: Pt, refLat: Double, refLon: Double): Coordinate = Coordinate(
        (p.lon - refLon) * 111_320.0 * cos(refLat * PI / 180.0),
        (p.lat - refLat) * 110_574.0,
    )

    private fun unproject(c: Coordinate, refLat: Double, refLon: Double): Pt = Pt(
        refLat + c.y / 110_574.0,
        refLon + c.x / (111_320.0 * cos(refLat * PI / 180.0)),
    )

    private fun near(rings: List<List<Pt>>, route: List<Pt>): Boolean {
        if (rings.isEmpty() || rings.first().isEmpty()) return false
        val routeLat = route.map { it.lat }
        val routeLon = route.map { it.lon }
        val ringLat = rings.flatten().map { it.lat }
        val ringLon = rings.flatten().map { it.lon }
        val pad = 0.005
        return ringLat.max() >= routeLat.min() - pad && ringLat.min() <= routeLat.max() + pad &&
            ringLon.max() >= routeLon.min() - pad && ringLon.min() <= routeLon.max() + pad
    }

    private fun simplify(points: List<Pt>, toleranceM: Double): List<Pt> {
        if (points.size <= 4) return points
        val refLat = points.map { it.lat }.average()
        val refLon = points.first().lon
        val projected = points.map { project(it, refLat, refLon) }
        val keep = BooleanArray(points.size)
        keep[0] = true; keep[points.lastIndex] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.add(0 to points.lastIndex)
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            val first = projected[a]; val last = projected[b]
            var maxDistance = toleranceM
            var farthest = -1
            for (i in a + 1 until b) {
                val d = segmentDistance(projected[i].x, projected[i].y, first.x, first.y, last.x, last.y)
                if (d > maxDistance) { maxDistance = d; farthest = i }
            }
            if (farthest >= 0) {
                keep[farthest] = true
                stack.add(a to farthest); stack.add(farthest to b)
            }
        }
        return points.filterIndexed { i, _ -> keep[i] }
    }

    private fun segmentDistance(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax; val dy = by - ay
        val t = if (dx * dx + dy * dy == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
        return sqrt((px - ax - t * dx) * (px - ax - t * dx) + (py - ay - t * dy) * (py - ay - t * dy))
    }
}

/** Device-local playable state. This remains available when no Supabase project is configured. */
class TurfStore private constructor(private val context: Context) {
    private val file = File(context.filesDir, "turf-state.json")
    private val _snapshot = MutableStateFlow(read() ?: TurfDemo.initial())
    val snapshot: StateFlow<TurfSnapshot> = _snapshot

    @Synchronized
    fun resetDemo() {
        _snapshot.value = TurfDemo.initial()
        persist()
    }

    @Synchronized
    fun captureRoute(
        ownerId: String,
        route: List<Pt>,
        activityId: String,
        sport: String,
        createdAt: Long = System.currentTimeMillis(),
    ): CaptureResult {
        val before = _snapshot.value
        val result = TerritoryEngine.capture(before, ownerId, route, activityId, createdAt)
        val player = before.players.firstOrNull { it.id == ownerId }
        val activity = TurfActivity(
            activityId, ownerId, sport, Geo.length(route), if (result.accepted) result.capturedM2 else 0.0,
            result.stolenM2, createdAt, Geo.simplify(route, 150),
        )
        val feedback = result.reason?.let { TurfEvent(UUID.randomUUID().toString(), it, createdAt, player?.color ?: "#46F0C8") }
        _snapshot.value = result.snapshot.copy(
            activities = (listOf(activity) + before.activities).take(100),
            events = if (feedback == null) result.snapshot.events else (listOf(feedback) + before.events).take(12),
        )
        persist()
        return result.copy(snapshot = _snapshot.value)
    }

    @Synchronized
    fun commitSimulation(result: CaptureResult, activity: TurfActivity) {
        _snapshot.value = result.snapshot.copy(activities = (listOf(activity) + result.snapshot.activities).take(100))
        persist()
    }

    @Synchronized
    fun replace(snapshot: TurfSnapshot) {
        _snapshot.value = snapshot
        persist()
    }

    private fun persist() {
        runCatching {
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(encode(_snapshot.value).toString())
            if (!tmp.renameTo(file)) { file.writeText(tmp.readText()); tmp.delete() }
        }
    }

    private fun read(): TurfSnapshot? = runCatching { decode(JSONObject(file.readText())) }.getOrNull()

    private fun encode(s: TurfSnapshot) = JSONObject()
        .put("demoMode", s.demoMode)
        .put("players", JSONArray().also { a -> s.players.forEach { p ->
            a.put(JSONObject().put("id", p.id).put("name", p.name).put("team", p.team).put("color", p.color).put("isLocal", p.isLocal)
                .put("distanceM", p.distanceM).put("territoriesCaptured", p.territoriesCaptured).put("territoriesStolen", p.territoriesStolen))
        } })
        .put("territories", JSONArray().also { a -> s.territories.forEach { t -> a.put(territoryJson(t)) } })
        .put("activities", JSONArray().also { a -> s.activities.forEach { t -> a.put(activityJson(t)) } })
        .put("events", JSONArray().also { a -> s.events.forEach { e ->
            a.put(JSONObject().put("id", e.id).put("text", e.text).put("createdAt", e.createdAt).put("color", e.color))
        } })

    private fun decode(o: JSONObject) = TurfSnapshot(
        players = o.getJSONArray("players").let { a -> (0 until a.length()).map { i -> a.getJSONObject(i).let {
            TurfPlayer(it.getString("id"), it.getString("name"), it.optString("team"), it.optString("color", "#46F0C8"), it.optBoolean("isLocal"),
                it.optDouble("distanceM", 0.0), it.optInt("territoriesCaptured", 0), it.optInt("territoriesStolen", 0))
        } } },
        territories = o.optJSONArray("territories")?.let { a -> (0 until a.length()).mapNotNull { i -> runCatching { parseTerritory(a.getJSONObject(i)) }.getOrNull() } } ?: emptyList(),
        activities = o.optJSONArray("activities")?.let { a -> (0 until a.length()).mapNotNull { i -> runCatching { parseActivity(a.getJSONObject(i)) }.getOrNull() } } ?: emptyList(),
        events = o.optJSONArray("events")?.let { a -> (0 until a.length()).mapNotNull { i -> runCatching { a.getJSONObject(i).let { TurfEvent(it.getString("id"), it.getString("text"), it.getLong("createdAt"), it.optString("color", "#46F0C8")) } }.getOrNull() } } ?: emptyList(),
        demoMode = o.optBoolean("demoMode", true),
    )

    private fun territoryJson(t: TurfTerritory) = JSONObject()
        .put("id", t.id).put("ownerId", t.ownerId).put("areaM2", t.areaM2).put("status", t.status.name)
        .put("capturedAt", t.capturedAt).put("activityId", t.activityId)
        .put("rings", JSONArray().also { rings -> t.rings.forEach { ring -> rings.put(pointsJson(ring)) } })

    private fun parseTerritory(o: JSONObject) = TurfTerritory(
        o.getString("id"), o.getString("ownerId"), o.getJSONArray("rings").let { rings -> (0 until rings.length()).map { parsePoints(rings.getJSONArray(it)) } },
        o.getDouble("areaM2"), runCatching { TurfStatus.valueOf(o.optString("status", "SECURE")) }.getOrDefault(TurfStatus.SECURE),
        o.getLong("capturedAt"), o.optString("activityId"),
    )

    private fun activityJson(a: TurfActivity) = JSONObject()
        .put("id", a.id).put("playerId", a.playerId).put("sport", a.sport).put("distanceM", a.distanceM)
        .put("capturedM2", a.capturedM2).put("stolenM2", a.stolenM2).put("createdAt", a.createdAt).put("route", pointsJson(a.route))

    private fun parseActivity(o: JSONObject) = TurfActivity(
        o.getString("id"), o.getString("playerId"), o.optString("sport", "ride"), o.optDouble("distanceM", 0.0),
        o.optDouble("capturedM2", 0.0), o.optDouble("stolenM2", 0.0), o.optLong("createdAt"), parsePoints(o.optJSONArray("route") ?: JSONArray()),
    )

    private fun pointsJson(points: List<Pt>) = JSONArray().also { a -> points.forEach { p -> a.put(JSONArray().put(p.lat).put(p.lon)) } }
    private fun parsePoints(a: JSONArray) = (0 until a.length()).mapNotNull { i -> runCatching { a.getJSONArray(i).let { Pt(it.getDouble(0), it.getDouble(1)) } }.getOrNull() }

    companion object {
        @Volatile private var instance: TurfStore? = null
        fun get(context: Context): TurfStore = instance ?: synchronized(this) {
            instance ?: TurfStore(context.applicationContext).also { instance = it }
        }
        private fun territoryJson(t: TurfTerritory) = JSONObject()
            .put("id", t.id).put("ownerId", t.ownerId).put("areaM2", t.areaM2).put("status", t.status.name)
            .put("capturedAt", t.capturedAt).put("activityId", t.activityId)
            .put("rings", JSONArray().also { rings -> t.rings.forEach { ring -> rings.put(JSONArray().also { a -> ring.forEach { a.put(JSONArray().put(it.lat).put(it.lon)) } }) } })
    }
}

object TurfDemo {
    const val YOU = "player-you"
    const val NOVA = "player-nova"
    const val YOU_COLOR = "#4C8DFF"
    const val NOVA_COLOR = "#A88BFF"
    const val CONTESTED_COLOR = "#FFC857"
    val CENTER = Pt(37.7749, -122.4194)

    fun initial(now: Long = System.currentTimeMillis()): TurfSnapshot {
        val players = listOf(TurfPlayer(YOU, "Anirudh", "Night Shift", YOU_COLOR, true), TurfPlayer(NOVA, "Nova", "Afterglow", NOVA_COLOR))
        fun square(cx: Double, width: Double, height: Double, id: String, owner: String, color: String, offsetY: Double = 0.0): TurfTerritory {
            val ring = listOf(point(cx - width / 2, offsetY - height / 2), point(cx + width / 2, offsetY - height / 2), point(cx + width / 2, offsetY + height / 2), point(cx - width / 2, offsetY + height / 2), point(cx - width / 2, offsetY - height / 2))
            return TurfTerritory(id, owner, listOf(ring), width * height, TurfStatus.SECURE, now - 86_400_000L, "seed-$id")
        }
        val territories = listOf(
            square(-220.0, 340.0, 400.0, "seed-you", YOU, YOU_COLOR),
            square(220.0, 340.0, 400.0, "seed-nova", NOVA, NOVA_COLOR),
        )
        return TurfSnapshot(players, territories, emptyList(), listOf(TurfEvent("welcome", "NIGHT SHIFT · AFTERGLOW · Turf is in play", now, YOU_COLOR)))
    }

    fun captureRoute(): List<Pt> = rectangle(-15.0, -5.0, 280.0, 270.0)
    fun stealRoute(): List<Pt> = rectangle(25.0, 5.0, 235.0, 220.0)

    fun point(xMeters: Double, yMeters: Double): Pt = Pt(
        CENTER.lat + yMeters / 110_574.0,
        CENTER.lon + xMeters / (111_320.0 * cos(CENTER.lat * PI / 180.0)),
    )

    private fun rectangle(cx: Double, cy: Double, width: Double, height: Double): List<Pt> = listOf(
        point(cx - width / 2, cy - height / 2), point(cx + width / 2, cy - height / 2),
        point(cx + width / 2, cy + height / 2), point(cx - width / 2, cy + height / 2), point(cx - width / 2, cy - height / 2),
    )
}
