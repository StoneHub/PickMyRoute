# PickMyRoute

An Android app for people who care which road they take. Navigation apps ask where you're going. This one asks
**which roads you want to drive**, then builds the route around them and never swaps them out behind your back.

| Pick | Drive | Wander off |
|---|---|---|
| ![The Cherohala Skyway picked on the map](docs/pick.jpg) | ![Driving the picked road](docs/drive.jpg) | ![Off your line: take me back, or skip this road](docs/off-your-line.jpg) |

- **Tap a road** and the whole stretch on screen lights up. Drag its ends to make it longer or shorter.
- **Draw** along several roads with a finger, and the line snaps to them.
- Drag the roads into the order you want. The gray links between them are the app's job.
- **Drive** gives you turn-by-turn with voice. Leave a gray link and it quietly finds another way. Leave a road
  you picked and it asks: *Take me back* or *Skip this road*.
- **Save** a drive with its map and route for places with no signal.
- Send it to Google Maps if you'd rather, though Google may choose its own roads between the points.

No account, no ads, no tracking and no API key. Drives stay on the phone.

## In the truck

| Driving | Off your line |
|---|---|
| ![Turn card and the picked road on the truck's screen](docs/truck.jpg) | ![Take me back or Skip this road](docs/truck-off-your-line.jpg) |

Pick roads on the phone before you set off. Android Auto then lists your saved drives and whatever is on the phone's
map. Tap one, look it over, press **Drive**. The phone and the truck share one drive, so you can start or end it on either.

Android Auto in a real vehicle only shows apps like this one when they came from Google Play. A private test track or
Internal App Sharing counts. A copy installed straight from a computer runs on the phone and in Google's
[Desktop Head Unit](https://developer.android.com/training/cars/testing/dhu), but won't show up in the truck.

## Build

JDK 21 and the Android SDK (platform 37.1).

```sh
./gradlew installDebug        # or assembleRelease, which is far smaller
./gradlew testDebugUnitTest lintDebug
```

The tests replay real map tiles and real route answers saved in `app/src/test/resources`, so they need no network.
To save answers for a new test, run them once with `RECORD=1`.

## With no signal

A saved drive keeps its map and its finished route, so it can be driven with no signal. Finding a new route, *Take me
back* and *Skip this road* need one. Without it, drive back to the line on the map and guidance picks up again.

## How it keeps you on your road

A single point on a road only makes a route touch it. So `core/Planner.kt` puts several points on each picked
stretch, facing the way you'll drive it, then measures how much of the stretch the answer covers. If any is
missing, it adds a point in the gap and asks again. If part of a road can't be driven, the app says so.

`core` is plain Kotlin with no Android in it. `data` talks to the phone and the network. `ui` is Compose. `car` is the truck's screen.

## What it uses

- Map: [MapLibre](https://maplibre.org) with [OpenFreeMap](https://openfreemap.org) tiles
- Routes: [Valhalla](https://github.com/valhalla/valhalla) on the [FOSSGIS](https://valhalla.openstreetmap.de)
  public server
- Search: [Photon](https://photon.komoot.io) by komoot. It gets your position rounded to about 10 km.
- All map data © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors

The public servers are free and shared. Before giving the app to many people, tell the people who run them or host your own.

MIT licensed. See [LICENSE](LICENSE).
