# TURF — Turn Your City Into Your Territory

**RUN IT. OWN IT. DEFEND IT.**

## Project lineage

TURF is based on the open-source [Cycler Android app](https://github.com/Kunj-Company/cycler), copyright © 2026 Abhiram N J, under the MIT License. It reuses Cycler’s GPS recorder, background tracking, map, route planning, and activity history. TURF adds territory capture, conquest rules, the two-player takeover demo, and multiplayer features. The upstream copyright and MIT terms are preserved in [LICENSE](LICENSE).

<p align="center">
  <img src="docs/images/turf-wordmark.png" alt="TURF" width="520">
</p>

## App screenshots

<p align="center">
  <img src="docs/images/turf-map.jpg" alt="TURF territory map with captured territory" width="190">
  &nbsp;&nbsp;
  <img src="docs/images/turf-record.jpg" alt="Outdoor run and ride recording screen" width="190">
  &nbsp;&nbsp;
  <img src="docs/images/turf-plan.jpg" alt="Loop route planning screen" width="190">
</p>
<p align="center">
  <img src="docs/images/turf-rides.jpg" alt="Recorded rides history" width="190">
  &nbsp;&nbsp;
  <img src="docs/images/turf-activity.jpg" alt="Weekly activity statistics" width="190">
</p>

*TURF map, recording, planning, rides, and activity screens captured on Android.*

## Demo video

<p align="center">
  <a href="https://slothrulez.github.io/turf/video-preview.html">
    <img src="https://img.youtube.com/vi/FQeTJEoj1Dg/hqdefault.jpg" alt="Open the TURF demo player" width="560">
  </a>
</p>
<p align="center">
  <a href="https://slothrulez.github.io/turf/video-preview.html"><strong>▶ PLAY THE DEMO IN TURF</strong></a>
  &nbsp; · &nbsp;
  <a href="https://youtu.be/FQeTJEoj1Dg">Open directly on YouTube</a>
</p>

GitHub README pages do not play external YouTube embeds inline; the preview opens TURF's embedded video player page.

TURF turns outdoor runs and rides into a territory game. Record a GPS route, close a large
loop, and the area inside it becomes yours. A rival's loop can take overlapping ground.

The Android app uses Kotlin, Jetpack Compose, MapLibre, a foreground GPS service, route
planning, and local activity history. TURF adds polygon conquest, a two-player demo,
profiles, leaderboards, and an optional shared backend. License details are in
[LICENSE](LICENSE) and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## Play the demo

1. Install and open the app. The Turf tab opens first; no location permission, account, or
   second device is needed for the demo.
2. Tap **Play Takeover**. You trace and claim a loop, then Nova draws through it and steals
   part of the new territory. Watch the polygon colors, event line, territory totals, player
   table, and team totals change.
3. Tap **Run** or **Ride** to open GPS recording. TURF saves the activity with the existing
   recorder and evaluates its closed loop when you finish.

The demo starts with two teams and two separate territories around a sample San Francisco
map. **Replay** starts the same takeover from that baseline. Demo claims are local sample
data; clearing app storage resets them.

## Capture rules

- The route must close within 75 metres, cover at least 650 metres, and enclose at least
  12,000 m². Loops above 12 km² are rejected.
- Any GPS break rejects the claim. The existing recorder drops poor fixes and filters
  jumps; TURF also simplifies the ring and repairs it before overlay.
- JTS handles polygon validity, intersections, and differences. Existing claims are clipped
  by each new loop before the new owner's polygon is added, so ownership does not double
  count. Net captured area and area taken from rivals are recorded separately.
- Live territory stays on the device unless the player connects an online account. A saved
  run or ride can still appear in activity history when it is too open or small to claim.

## Multiplayer setup (optional)

The local game and demo work without a backend. To connect multiple devices, create a
Supabase project and apply [`supabase/migrations/202612110001_turf.sql`](supabase/migrations/202612110001_turf.sql)
with the Supabase CLI or SQL editor. Enable Email auth in the project. The migration creates
profiles, activities, territories, event history, player and team leaderboard views, and
two authenticated RPCs. Territory updates are serialized in Postgres with PostGIS overlap
operations.

Supply the project URL and **publishable/anon key** at build time. Never use a service-role
key in the Android app.

PowerShell:

```powershell
$env:SUPABASE_URL = "https://your-project.supabase.co"
$env:SUPABASE_ANON_KEY = "your-publishable-key"
.\gradlew.bat assembleDebug
```

Or add these lines to the ignored `local.properties` file:

```properties
supabaseUrl=https://your-project.supabase.co
supabaseAnonKey=your-publishable-key
```

Players can create an email account from the map header. While signed in, a finished
activity and its simplified route are sent to Supabase; a valid loop polygon updates
shared ownership. The map and leaderboard refresh from the shared board. Sign out to return
to the local two-player demo.

## Build and verify

Needs JDK 17 and Android SDK platform 36. The Gradle wrapper is included.

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest
```

The current `com.cycler.app` application ID and source namespace are retained for compatibility
with existing installations. The launcher name, icon, theme, and primary experience are TURF.

## Existing capabilities retained

TURF keeps the background GPS recording and recovery service, MapLibre rendering,
route and loop planning, GPX import/export, activity detail and history, ride stats, bike
care, interval workouts, Health Connect reads, offline map downloads, home-screen widgets,
and route sharing. The Turf screen is the default map-first destination; the existing
record, plan, rides, and activity tabs remain available.

Anonymous stats are disabled by default in TURF builds. Map tile
requests still go to the selected map provider. Optional signed-in multiplayer sends
territory polygons and a simplified activity path to the Supabase project you configure.
More detail is in [docs/PRIVACY.md](docs/PRIVACY.md).
