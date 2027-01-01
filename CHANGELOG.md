# Changelog

User-visible changes, in the spirit of [Keep a Changelog](https://keepachangelog.com).

## [Unreleased]

## [0.4.0] - 2027-01-01

### Added

- Selecting photos: a long press on a photo in the Library or an album starts
  a selection, and taps tick more. The selected photos are shared together in
  one share sheet; photos only on the server are downloaded first, with their
  progress shown.
- Deleting photos that are backed up or only on the server, from the photo
  view or a selection in the Library: they go to the Immich trash, and the
  phone's copies to Android's trash, RAW DNGs along with their JPEG. This
  needs an API key with the `asset.delete` permission. Stacks are deleted in
  the Immich app.

## [0.3.0] - 2026-11-06

### Added

- Albums from an Immich server, next to the Library behind the switch at the
  bottom left. An album opens with a large cover that changes to another of
  its photos every 2 seconds, then shows its photos in the same timeline
  grid and detail view as the Library, without Delete. Photos also on the
  phone load from the phone; the rest is cached (2 GB).
- With an Immich server connected, the Library shows all your photos in
  Immich together with the phone's camera roll; a photo in both places
  shows once. It shows at once from what was stored last time and catches
  up with the server in the background when the app starts and each time
  you come back to it.
- A crossed-out cloud marks photos that are only on the phone, not backed
  up yet.
- Stacks show as their main photo, with a stack icon and the number of
  photos in the stack.
- The info panel shows where a photo is: on the phone and in Immich, only on
  the phone, or only in Immich.
- Days and months follow the time zone each photo was taken in, in the
  Library and in albums; the info panel shows the local time it was taken.
  Photos whose time zone is unknown show in the phone's time zone, and
  follow it at once when it changes.

### Changed

- Delete is offered only for photos that are only on the phone.
- The 15- and 30-column zoom levels are replaced by a month view: pinching
  out from 5 columns shows each month as a few varied photos with their day
  of the month, leaving out videos, and screenshots and (with an Immich
  server, which reads their text) photos of documents while the month has
  other photos. It opens at the month under your fingers; pinching in on a
  month shows it at 5 columns, and tapping a photo shows it at 3 columns, in
  the middle of the screen. Albums stop at 5 columns.

### Fixed

- A fling through the grid keeps going instead of stopping and jumping back,
  sometimes to the newest photo.

## [0.2.0] - 2026-10-28

### Added

- "Recognise text" in a photo's info panel reads the text in the photo
  and shows it there to select or copy. Phone numbers open the dialer,
  email addresses the mail app, links the browser. Recognition runs on the
  phone with ML Kit (Latin script); none of ML Kit's usage statistics
  leave the phone.

### Changed

- The APK now runs on 64-bit ARM phones only, and is smaller (about 18 MB).

### Fixed

- A tap on a playing video hides the top bar and film strip along with the
  player's controls, as a tap on a photo does; they come back together too.

## [0.1.0] - 2026-10-27

### Added

- Library grid of the camera folder (`DCIM/Camera/`) only, photos and videos,
  oldest at the top and newest at the bottom; the app opens on the newest.
- Pinch between four zoom levels (3, 5, 15 and 30 columns) without losing
  your place: a floating day or month label at 3 and 5 columns, month and
  year headlines ("Oct 2026" with the year subdued, "2026") at 15 and 30,
  laid over the photos, that stay pinned at the top while their month or
  year scrolls by. Landscape keeps the thumbnail size.
- New photos appear while the app is open.
- Detail view: swipe between items (older to the left), pinch or double-tap
  to zoom, tap to hide everything but the photo, swipe down to go back.
- Film strip under the photo that moves along as you swipe; fling it to
  scrub through the timeline, tap a thumbnail to jump.
- Share through the Android share sheet and move to the system trash.
- Inline video playback with sound.
- Swipe up on a photo or video for its details: date, file, camera, lens,
  size, exposure and where it was taken, as a place name from the system
  geocoder (GrapheneOS: Settings → Location → Location services → Geocoder)
  or as coordinates. Tap the place to open it in a maps app. The app asks
  for access to photo locations the first time you swipe up.
