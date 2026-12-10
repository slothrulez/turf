# TURF privacy

This page describes how TURF stores activity data and what it sends when you use online
features.

## Local play and GPS recording

The demo uses sample coordinates around San Francisco and synthetic players. It works
without location access or an account. Recorded routes, activity details, and locally
claimed polygons are stored in Android app storage. Android cloud backup is disabled.

Location permission is requested when you choose to record, not to open the demo. The
foreground location service records while the screen is off and filters inaccurate or
implausible fixes. A closed-loop claim is calculated on the device. TURF does not upload
GPS history for anonymous/local play.

## Optional online multiplayer

You can create or sign into an email account if the build is configured with your Supabase
project. When signed in, a finished activity sends:

- activity type and distance;
- up to 150 sampled route coordinates;
- the closed-loop territory polygon when the route qualifies;
- the time the activity ended.

Supabase stores player profiles, shared territories, activity summaries, and conquest events
for that project. This is needed to show other players' claims and update the shared
leaderboard. Sign out to stop syncing and return to local demo data. Account deletion and
data retention are managed in the Supabase project by its operator.

The Android app uses only the Supabase URL and publishable/anon key. Do not put a service
role key in the build. Auth refresh tokens are kept in private app preferences so the user
stays signed in; Android's app sandbox protects those files.

## Other network requests

| Feature | Destination | Information used |
| --- | --- | --- |
| Map display | OpenFreeMap or CyclOSM | Map tile coordinates for the area viewed |
| Weather in the recorder | Open-Meteo | A rounded current location, refreshed at most every 15 minutes |
| Route planning | BRouter | Start, end, and optional route waypoints |
| Place search | Photon | Search text and a coarse current location |
| Traffic signals | Overpass API | A route bounding box |
| Anonymous usage stats | Disabled by default | Not sent unless a build explicitly sets `statsUrl` |

Planning, weather, place search, and traffic requests go to their listed services when you
use those features. They are not needed to record routes or play the demo.

TURF is licensed under MIT. See [LICENSE](../LICENSE) and
[THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md).
