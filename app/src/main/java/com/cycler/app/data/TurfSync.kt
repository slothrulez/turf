package com.cycler.app.data

import android.content.Context
import com.cycler.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class TurfAccount(val playerId: String, val email: String, val handle: String, val team: String)

/** Optional Supabase Auth + PostgREST sync. The local game never depends on this connection. */
class TurfSync private constructor(private val context: Context, private val store: TurfStore) {
    private val prefs = context.getSharedPreferences("turf-online-session", Context.MODE_PRIVATE)
    private val _account = MutableStateFlow(readAccount())
    val account: StateFlow<TurfAccount?> = _account
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message
    val configured: Boolean get() = BuildConfig.SUPABASE_URL.isNotBlank() && BuildConfig.SUPABASE_ANON_KEY.isNotBlank()

    suspend fun signIn(email: String, password: String): String = withContext(Dispatchers.IO) {
        requireConfigured()
        val json = request("/auth/v1/token?grant_type=password", "POST", JSONObject().put("email", email.trim()).put("password", password), auth = false)
        acceptSession(json, email)
        ensureProfile(_account.value!!)
        syncSnapshot()
        "Connected as ${_account.value?.handle ?: email}"
    }

    suspend fun signUp(email: String, password: String, handle: String, team: String): String = withContext(Dispatchers.IO) {
        requireConfigured()
        val metadata = JSONObject().put("display_name", handle.trim()).put("team_name", team.trim())
        val json = request("/auth/v1/signup", "POST", JSONObject().put("email", email.trim()).put("password", password).put("data", metadata), auth = false)
        if (json.optString("access_token").isBlank()) {
            return@withContext "Check your email to verify the account, then sign in."
        }
        acceptSession(json, email)
        ensureProfile(_account.value!!)
        syncSnapshot()
        "Crew profile created · welcome, ${_account.value?.handle ?: handle}"
    }

    suspend fun refresh(): String = withContext(Dispatchers.IO) {
        if (_account.value == null) return@withContext "Sign in to sync territory with other players"
        syncSnapshot()
        "Territory board synced"
    }

    suspend fun publish(activity: TurfActivity, polygonGeoJson: JSONObject?) = withContext(Dispatchers.IO) {
        val token = ensureSession() ?: return@withContext
        val body = JSONObject()
            .put("p_activity_id", activity.id)
            .put("p_sport", activity.sport)
            .put("p_distance_m", activity.distanceM)
            .put("p_created_at", java.time.Instant.ofEpochMilli(activity.createdAt).toString())
            .put("p_route", JSONArray().also { arr -> activity.route.forEach { arr.put(JSONObject().put("lat", it.lat).put("lon", it.lon)) } })
            .put("p_claim_polygon", polygonGeoJson ?: JSONObject.NULL)
        request("/rest/v1/rpc/claim_territory", "POST", body, bearer = token)
        syncSnapshot(token)
    }

    suspend fun signOut() = withContext(Dispatchers.IO) {
        runCatching { ensureSession()?.let { request("/auth/v1/logout", "POST", JSONObject(), bearer = it) } }
        prefs.edit().clear().apply()
        _account.value = null
        _message.value = null
        store.resetDemo()
    }

    private fun acceptSession(json: JSONObject, email: String) {
        val access = json.optString("access_token")
        val refresh = json.optString("refresh_token")
        val expires = json.optLong("expires_at", (System.currentTimeMillis() / 1000) + json.optLong("expires_in", 3600))
        val user = json.optJSONObject("user") ?: throw IllegalStateException("Authentication response did not include a player profile")
        val metadata = user.optJSONObject("user_metadata") ?: JSONObject()
        val account = TurfAccount(
            user.getString("id"), email, metadata.optString("display_name").ifBlank { email.substringBefore('@') },
            metadata.optString("team_name").ifBlank { "Independent" },
        )
        prefs.edit().putString("access", access).putString("refresh", refresh).putLong("expires", expires)
            .putString("account", JSONObject().put("id", account.playerId).put("email", account.email)
                .put("handle", account.handle).put("team", account.team).toString()).apply()
        _account.value = account
    }

    private fun readAccount(): TurfAccount? = runCatching {
        if (prefs.getString("refresh", null).isNullOrBlank()) return null
        val o = JSONObject(prefs.getString("account", "{}")!!)
        TurfAccount(o.getString("id"), o.optString("email"), o.optString("handle", "Rider"), o.optString("team", "Independent"))
    }.getOrNull()

    private fun ensureSession(): String? {
        if (!configured) return null
        val access = prefs.getString("access", null)
        val refresh = prefs.getString("refresh", null) ?: return null
        if (!access.isNullOrBlank() && prefs.getLong("expires", 0) > System.currentTimeMillis() / 1000 + 45) return access
        val response = request("/auth/v1/token?grant_type=refresh_token", "POST", JSONObject().put("refresh_token", refresh), auth = false)
        acceptSession(response, _account.value?.email.orEmpty())
        return response.optString("access_token").takeIf { it.isNotBlank() }
    }

    private fun syncSnapshot(token: String? = ensureSession()) {
        if (token.isNullOrBlank()) return
        val json = request("/rest/v1/rpc/turf_snapshot", "POST", JSONObject(), bearer = token)
        val remote = parseSnapshot(json)
        if (remote.players.isNotEmpty()) store.replace(remote)
        _message.value = "Synced · ${remote.players.size} players on the board"
    }

    private fun ensureProfile(account: TurfAccount) {
        request(
            "/rest/v1/rpc/upsert_turf_profile",
            "POST",
            JSONObject().put("p_handle", account.handle).put("p_team", account.team),
        )
    }

    private fun parseSnapshot(root: JSONObject): TurfSnapshot {
        val accountId = _account.value?.playerId
        val players = root.optJSONArray("players")?.let { arr ->
            (0 until arr.length()).mapNotNull { i -> runCatching {
                val o = arr.getJSONObject(i)
                TurfPlayer(
                    o.getString("id"), o.optString("name", "Rider"), o.optString("team", "Independent"), o.optString("color", "#46F0C8"),
                    o.getString("id") == accountId, o.optDouble("distance_m", 0.0),
                    o.optInt("territories_captured", 0), o.optInt("territories_stolen", 0),
                )
            }.getOrNull() }
        }.orEmpty()
        val territories = ArrayList<TurfTerritory>()
        root.optJSONArray("territories")?.let { arr ->
            for (i in 0 until arr.length()) runCatching {
                val row = arr.getJSONObject(i)
                val geometry = row.getJSONObject("geometry")
                val type = geometry.optString("type")
                val coords = geometry.getJSONArray("coordinates")
                val multipolygon = type == "MultiPolygon"
                val polygonCount = if (multipolygon) coords.length() else 1
                repeat(polygonCount) { part ->
                    val ringsJson = if (multipolygon) coords.getJSONArray(part) else coords
                    val rings = (0 until ringsJson.length()).map { r ->
                        val points = ringsJson.getJSONArray(r)
                        (0 until points.length()).mapNotNull { k ->
                            runCatching { points.getJSONArray(k).let { Pt(it.getDouble(1), it.getDouble(0)) } }.getOrNull()
                        }
                    }
                    if (rings.isNotEmpty()) territories.add(
                        TurfTerritory(
                            row.getString("id") + if (polygonCount > 1) "-$part" else "", row.getString("owner_id"), rings,
                            row.optDouble("area_m2", 0.0) / polygonCount, runCatching { TurfStatus.valueOf(row.optString("status", "SECURE")) }.getOrDefault(TurfStatus.SECURE),
                            runCatching { java.time.Instant.parse(row.getString("captured_at")).toEpochMilli() }.getOrDefault(System.currentTimeMillis()), row.optString("activity_id"),
                        )
                    )
                }
            }
        }
        val activities = root.optJSONArray("activities")?.let { arr -> (0 until arr.length()).mapNotNull { i -> runCatching {
            val o = arr.getJSONObject(i)
            val route = o.optJSONArray("route") ?: JSONArray()
            TurfActivity(
                o.getString("id"), o.getString("player_id"), o.optString("sport", "ride"), o.optDouble("distance_m", 0.0),
                o.optDouble("captured_m2", 0.0), o.optDouble("stolen_m2", 0.0),
                runCatching { java.time.Instant.parse(o.getString("created_at")).toEpochMilli() }.getOrDefault(0L),
                (0 until route.length()).mapNotNull { j -> runCatching { route.getJSONObject(j).let { Pt(it.getDouble("lat"), it.getDouble("lon")) } }.getOrNull() },
            )
        }.getOrNull() } }.orEmpty()
        val events = root.optJSONArray("events")?.let { arr -> (0 until arr.length()).mapNotNull { i -> runCatching {
            val o = arr.getJSONObject(i)
            TurfEvent(o.getString("id"), o.getString("message"), java.time.Instant.parse(o.getString("created_at")).toEpochMilli(), o.optString("color", "#46F0C8"))
        }.getOrNull() } }.orEmpty()
        return TurfSnapshot(players, territories, activities, events, demoMode = false)
    }

    private fun request(
        path: String,
        method: String,
        body: JSONObject,
        auth: Boolean = true,
        bearer: String? = null,
    ): JSONObject {
        requireConfigured()
        val conn = URL(BuildConfig.SUPABASE_URL + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 8_000
            conn.readTimeout = 12_000
            conn.setRequestProperty("apikey", BuildConfig.SUPABASE_ANON_KEY)
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/json")
            val token = bearer ?: if (auth) prefs.getString("access", null) else null
            if (!token.isNullOrBlank()) conn.setRequestProperty("Authorization", "Bearer $token")
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val message = runCatching { JSONObject(text).optString("msg").ifBlank { JSONObject(text).optString("message") } }.getOrNull()
                throw IllegalStateException(message?.ifBlank { null } ?: "Online request failed ($code)")
            }
            if (text.isBlank()) return JSONObject()
            return if (text.trimStart().startsWith("{")) JSONObject(text) else throw IllegalStateException("Unexpected online response")
        } finally {
            conn.disconnect()
        }
    }

    private fun requireConfigured() {
        check(configured) { "Online multiplayer is not set up. Add supabaseUrl and supabaseAnonKey to your local build properties." }
    }

    companion object {
        @Volatile private var instance: TurfSync? = null
        fun get(context: Context, store: TurfStore): TurfSync = instance ?: synchronized(this) {
            instance ?: TurfSync(context.applicationContext, store).also { instance = it }
        }
    }
}
