# Optional anonymous usage stats

Standard TURF builds leave the `statsUrl` Gradle property blank. In that configuration,
the app does not show an opt-in switch and sends no analytics. A build can set `statsUrl`
to an HTTPS endpoint operated by the person or organization building it.

When an endpoint is configured and the user opts in, the app sends a weekly aggregate with
a random installation ID, app version, active days, activity counts and distances, and
feature-use counts. A separate report contains coarse start and end cells of about 10 km,
without the installation ID. Names, routes, exact locations, notes, photos, and health data
are not sent. The current fields are listed in `app/src/main/java/com/cycler/app/ui/SettingsScreen.kt`
and implemented in `app/src/main/java/com/cycler/app/analytics/UsageStats.kt` and
`StatsSender.kt`.

Before enabling analytics, document the endpoint's retention and deletion process in the
privacy policy for that build. Do not configure a service operated by someone else unless
you are authorized to send data to it.
