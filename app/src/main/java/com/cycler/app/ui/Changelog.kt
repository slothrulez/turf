package com.cycler.app.ui

/** What changed in each TURF release, newest first. */
object Changelog {
    class Version(val version: String, val lines: List<String>)

    val versions: List<Version> = listOf(
        Version(
            "1.0.0 · TURF",
            listOf(
                "Map-first territory-conquest game.",
                "Closed GPS loops claim ground; overlapping routes transfer ownership.",
                "Two-player takeover demo works without location access or another device.",
                "Run and ride recording use the background GPS service and activity history.",
                "Optional Supabase accounts sync territories and player and team leaderboards.",
            ),
        ),
    )
}
