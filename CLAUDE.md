# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

An iOS-style camera roll (`net.jkraemer.photos`): a vertical timeline grid of
`DCIM/Camera/` with three pinch zoom levels, and a detail view with film strip,
share and trash. Kotlin, Compose, minSdk 35.

## Commands

Build with JDK 21 (sources target JVM 17):

```sh
./gradlew test                        # all unit tests (core on the JVM, app with Robolectric)
./gradlew :app:testDebugUnitTest --tests '*GridScreenTest*'   # one test class
./gradlew assembleDebug
```

Unit tests run on the debug variant only: Compose UI tests need
`ui-test-manifest`'s activity, which only the debug variant merges.

Local release build (installs over a CI-signed release, which a debug APK cannot):

```sh
./gradlew assembleRelease -PversionCode=$(git rev-list --count HEAD)
```

Signing reads `RELEASE_KEYSTORE`, `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`,
`RELEASE_KEY_PASSWORD` from the environment; without them `assembleRelease`
produces an unsigned APK.

## Module seam

- **`core`** (plain Kotlin/JVM) decides: `TimelineGrid` (entries and headers
  per `ZoomLevel`), `DateLabels`, `newestFullyVisible`, `stripScrollFor`,
  `centredItem`, `neighbourAfterRemoval`, `MediaAccess`, `LocationAsk`,
  `findLinks`/`cleanRecognisedText`/`scaledToLongEdge` (recognised text);
  `PhotoInfo.kt` holds the info panel's model and wording (`MediaMetadata`,
  `InfoFormat`, `placeName`, `geoUri`, `panelOpenAfterDrag`);
  `Immich.kt` holds the albums' model and rules (`ServerVersion`,
  `ImmichAlbum`, `ImmichAsset`, `ImmichAssetDetails`, `matchLocalTwin`,
  `albumItems`, `albumsInDisplayOrder`, `nextCover`);
  `LibraryTimeline.kt` merges the Library (`ServerTimeline`, `libraryItems`:
  twins once, DNGs and hidden stack members out; `monthsToReload`);
  `GridRows`/`cellSpans` turn the grid's entries into the lazy grid's
  lines (a cell each, or whole rows at 15 columns) and split a row's width;
  `MediaId` is `Local` (MediaStore id) or `Remote` (Immich asset id);
  `Presence` says whether an item is on the phone, the server or both.
- **`app`** touches the system: `MediaStoreRepository` (query + observer
  flow), `MediaThumbnailFetcher` (Coil, via `ContentResolver.loadThumbnail`),
  `MediaActions` (share, trash request, map intent), `MediaStoreMetadataSource`
  (MediaStore + EXIF + video container), `GeocoderPlaceNames`,
  `MlKitTextRecognizer`,
  `PermissionGate`, `GridScreen`, `DetailScreen`, `FilmStrip`, `InfoPanel`,
  `ImmichClient` (server API), `ConnectionStore`, `ApiKeyInterceptor`,
  `AlbumRepository` (stored albums), `TimelineRepository` (stored server
  timeline), `StoredJson` (their files), `LibraryRepository` (camera roll +
  server timeline), `ExifCaptureOffsets`, `MediaStoreLocalFiles`, `MediaSources`
  (phone file or server, per item), `PhoneOrServerInfoSource`,
  `PhoneOrServerTextRecognizer`,
  `AlbumsViewModel`, `SectionSwitch`, `AlbumsScreen`, `AlbumScreen`,
  `ConnectionForm`; `PhotosApplication` owns the connection, the HTTP client,
  the caches, the `TimelineRepository` and the `ExifCaptureOffsets`,
  `VideoPage`. `MainActivity` is the composition
  root; the detail view overlays the grid, and a hidden section (Library or
  Albums) stays composed but unmeasured, so each grid keeps its scroll state.

## Constraints that shape the code

- **Library versions are capped by compileSdk 36 / AGP 8.13.2.** Compose BOM
  2026.08+, lifecycle 2.11+ and Coil 3.6+ demand compileSdk 37 (Compose 1.12
  also AGP 9.1). Check a library's `aar-metadata.properties` before bumping.
- **`GridScreen` lays out from the built model's level, not the requested
  one.** Switching columns before the new entries exist scrolls the old grid
  and loses the position the new model is about to restore.
- **At 15 columns `GridScreen` draws each row as one canvas** (`ThumbnailRow`),
  so the lazy grid's items are rows, not cells. A composed cell per
  thumbnail (Box, `AsyncImage`, semantics) made every row scrolling in cost
  15 small UI trees, and a fling could not keep up. Drawn cells have no
  semantics nodes (TalkBack opens photos at 3 or 5 columns); taps, pinch
  focus and anchors map positions through `GridRows` and `cellSpans`, which
  split a row exactly like a lazy grid splits its columns. The rows depend on
  the column count, so a width change lays the timeline out in new rows and
  keeps the top row's items in view. The timeline itself is built outside
  `BoxWithConstraints`, which a hidden section never measures, so it stays
  current while hidden. A row enqueues its Coil requests on the main thread
  when remembered, meant to let memory-cache hits draw in its first frame
  (not verified on the device yet).
- **`GridScreen` moves only on a changed `GridAnchor.revealRequest`.** The
  caller echoes reports back, and mid-fling an echo can be older than the
  latest report; its own reports carry the request unchanged, so even a stale
  one never moves the grid. Whoever sets an anchor from outside (closing the
  detail view, opening an album) increments the request; the view models
  drop a report stamped with an older request, since it was made before the
  request reached the grid and would replace the anchor to reveal.
- **`DetailScreen` reads items through `rememberUpdatedState` inside
  `BoxWithConstraints`.** The pager's page count updates before that
  subcomposition, so a captured list goes out of bounds when an item arrives.
- **EXIF goes through androidx's `ExifInterface`.** The platform class
  (API 36) has no LensModel tag; the androidx one ships with Coil anyway.
- **`INTERNET` serves the Immich server and the system geocoder.** On GrapheneOS an app without it
  gets `isPresent() == false` and "geocoding requires
  android.permission.INTERNET", even with the Geocoder setting on.
- **Album membership comes from `/timeline/bucket`; search only adds
  details.** The timeline is what Immich's own album view uses; metadata
  search (`filter.albumIds`, `withExif`) supplies file names, sizes and EXIF
  for local-twin matching and the info panel.
- **Timeline bucket timestamps are UTC without a zone suffix.**
- **The API key is added per hop by a network interceptor**, only for the
  configured server's origin: from the request's `ImmichConnection` tag (a
  connection being checked) or else the stored connection. A redirect to
  another host leaves it behind.
- **The cache is 2 GiB: 1.5 GiB images (Coil) + 0.5 GiB videos** (Media3
  `SimpleCache`, one per process, in `PhotosApplication`). Local files never
  enter either.
- **The connection lives in `noBackupFilesDir`**, and the key field is not
  saveable state, so the key reaches neither a backup nor a saved bundle.
- **`GridScreen` takes an optional header that scrolls with it.** Index maths
  subtract it; no floating date shows while it is visible.
- **Locations need `ACCESS_MEDIA_LOCATION` and `setRequireOriginal`.**
  Without both, Android strips GPS from EXIF and video metadata; a revoked
  permission makes the original read throw `SecurityException`.
- **ML Kit's telemetry is stripped in two places**, with no opt-out offered:
  - It uploads `FIREBASE_ML_SDK` events through Google DataTransport to
    `firebaselogging.googleapis.com`. `AndroidManifest.xml` removes the CCT
    backend meta-data, `JobInfoSchedulerService` and
    `AlarmManagerSchedulerBroadcastReceiver`; `TelemetryTest` allowlists the
    merged manifest's services, receivers and providers, so a new one fails
    until reviewed.
  - It reports each run to Play services over IPC (`TelemetryLogging`,
    "mlkit:vision"); GrapheneOS makes Play services force-queryable, so only
    code removal helps. The release build runs R8 (`-dontobfuscate`):
    `proguard-rules.pro` drops ML Kit's wrapper `zzue.zzc` (Google's
    obfuscated name) and Play services' `TelemetryLoggingClient.log`, and a
    `-checkdiscard` fails `assembleRelease` if any send survives, e.g. after
    an upgrade renames `zzue`. Unit tests run on debug and never see R8's
    output, so smoke-test a release build on the phone after dependency bumps.
  - After an ML Kit upgrade, check on the device: `setprop
    log.tag.TransportRuntime VERBOSE`, run OCR, expect "Transport backend
    'cct' is not registered", no DataTransport job in `dumpsys jobscheduler`,
    and no `common.telemetry.service.START` bind in logcat after the run.
- **The APK is `arm64-v8a` only**, for the size of ML Kit's native library.
- **No phone file outside `DCIM/Camera/` is ever changed or deleted** (Jens's
  rule, for later features too). Copies elsewhere (Syncthing) are there on
  purpose; they are only read, to spare downloads.
- **The Library's server timeline refreshes on every return to the
  foreground** (`LifecycleStartEffect` in `LibraryScreen`), never blocking:
  the stored timeline shows first. A refresh is the overview with its ETag,
  one changed-since metadata search (watermark from the server's `Date`), and
  only the months either marks. A rotation is an ON_START too; single-flight
  in `PhotosViewModel` and `TimelineRepository` keeps it to one at a time.
  Stored data names its server: another server's is never shown or refreshed
  from, and a refresh whose server is switched meanwhile stores nothing. It
  lives in `filesDir/immich-timeline`, apart from albums' `filesDir/immich`:
  clearing it deletes every file there.
- **The detail view follows its item by id.** Other apps (Immich freeing
  space) remove items while it is open; it then lands on the older neighbour.

## On the device (Pixel 10 Pro, GrapheneOS)

- Google Camera saves a RAW shot as `….RAW-01.COVER.jpg` plus
  `….RAW-02.ORIGINAL.dng`, both directly in `DCIM/Camera/`; only the MIME
  filter keeps the DNG out.
- telephoto 0.19.0 leaks one file descriptor per full-size photo it checks
  (`SubSamplingImageSource.exists()` never closes its `peek()` stream).
  The system logs "A resource failed to call close" when it is finalized.
  This comes from the library; the app's own code doesn't cause it.
  Reported as https://github.com/saket/telephoto/issues/182.
- Measure performance on a release build that is compiled. `adb install`
  leaves the app uncompiled (`dumpsys package dexopt`: `run-from-apk`), so
  Compose runs in the interpreter and a zoom-level change stalls for 100–300 ms.
  Launch the app once after installing (it writes its baseline profile a few
  seconds after start, logged as `ProfileInstaller: Installing profile`), then
  run `adb shell cmd package compile -m speed-profile -f net.jkraemer.photos`;
  without the profile the compile stops at `verify`. Android does the same
  in the background on its own.
- Robolectric attaches activities to the application's `ContextImpl`, so a
  leak of an activity through its `ContentResolver` cannot be reproduced
  there; check `adb shell dumpsys meminfo net.jkraemer.photos` (`Activities:`)
  after rotating instead.

## Testing notes

- Robolectric screens run at density 1: a 412dp screen is 412px wide, so
  gesture coordinates must stay inside that.
- The grid builds its entries on `Dispatchers.Default`, which the Compose test
  clock does not track; tests wait with `waitUntil`.
- ExoPlayer always looks up the `media_metrics` service; `VideoPageTest`
  registers a no-op one so Robolectric does not print a stack trace.
- Before adding a test, name the production change that would make it fail.

## Releasing

User-visible changes go under `## [Unreleased]` in `CHANGELOG.md`, in the same
branch as the change. To release: rename `[Unreleased]` to `[X.Y.Z] - <today>`
leaving a fresh empty `[Unreleased]` above it, commit, tag `vX.Y.Z` (lightweight),
and push the branch and tag to **both** remotes — `origin` is the primary forge,
`gh` is the GitHub mirror where the release workflow lives.

## Conventions

- Comments say WHAT and WHY, never what changed or when.
- `docs/superpowers/` holds design specs and plans and is deliberately untracked
  (excluded by a global gitignore) — leave it that way.
