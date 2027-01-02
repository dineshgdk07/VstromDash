# Changelog

All notable changes to Bumblebee. Versions follow [Semantic Versioning](https://semver.org/);
0.x releases are betas.

## [Unreleased]

### Added
- **3D buildings in ride videos.** Switch on "3D buildings" in the Studio's World section and
  towns along the route rise as buildings on the terrain, lit by the ride's sun, with windows
  that glow after dark. Footprints come from open map data (Overture Maps and OpenStreetMap, no
  key needed) in a band about 400 m either side of the route, and are cached so the same area
  works offline next time. Heights come from the map where it has them and are estimated where
  it doesn't. When there's no building data, or it can't be fetched, the video shows terrain
  only and the Studio says so. Off by default.
- **Roads, water and parks on the ground in ride videos.** Switch on "Roads, water and parks"
  in the Studio's World section and the ground shows the real road network (wider, lined roads
  for highways), rivers, lakes, parks, forests and built-up areas, from OpenFreeMap's
  OpenStreetMap tiles, with no key. Off by default.
- **Measured building heights.** Where the map has no height for a building, ride videos now
  use the height measured from satellite images in Google Open Buildings 2.5D, so towns stop
  looking like rows of equal boxes. Falls back to the estimate when the data can't be fetched.
- **Sun shadows.** Buildings and hills cast shadows from the ride's sun ("Sun shadows" in the
  World section, on by default). Exports take a little longer with shadows on.
- **Low chase camera.** "Low chase camera, closer to the road" flies about a hundred metres
  behind the bike and much lower, so the road and the bends feel close. Off by default.
- **Speed you can feel.** When the ride is fast, the view widens a little and the edges of the
  frame streak, more the faster you went (from 60 km/h, full at 120). On by default.
- **Riding highlights.** The video can now pause on the hardest corner (with its speed and the
  lean it needed), the quickest pull-away from a stop (0–50 km/h time) and the longest straight,
  all read from the GPS, each with its own camera move.
- **Town pauses.** The video slows over the busiest built-up stretch or two of the route and the
  camera comes down over them, so buildings show even in a long ride's video, where the camera
  otherwise flies too high for them.
- **Trees and landmarks.** With roads, water and parks on, woods and parks near the route get
  simple trees, and places of worship, lakes and peaks near the road get small name tags.
- **Records on the closing card.** Lines like "Your 3rd longest ride", "Your highest top speed
  yet" or "12 min quicker than last time on this road", from the same records as the ride's
  badges.

### Fixed
- **No crash when Nearby devices isn't allowed.** After a reinstall that restores a backup, the
  saved bike came back but Android's Nearby devices permission didn't, and opening the app
  crashed as it reconnected to the bike. The app now asks for Nearby devices at start when a
  bike is saved, checks it before every Bluetooth call, and until it's allowed shows "Allow
  Nearby devices" on the Cockpit and in the bike notification instead of crashing.

## [0.2.2] - 2026-10-26

### Fixed
- **Backups (Transfer) work, and show their progress.** Packing could fail on a missing number
  (an average over a zero-length ride) and leave an empty ".bin" file behind; it now saves a
  normal .zip, removes the file if anything goes wrong, and says why. Packing and bringing in
  show the step, a progress bar and a timestamped log, and finish with a summary. A ride still
  being recorded, or a paper whose scan is gone, is left out and said, instead of blocking the
  pack. Bringing a pack into a phone that had never saved a garage paper no longer fails.
- **Backups carry all settings:** besides rides, fuel, service, papers and the bike link, a pack
  now holds every setting (bike profile and SOS message, saved places, share, Studio, advanced and
  the rest). Media stays out to keep packs small: rendered videos and cards, photos picked for
  ride videos and the music. Navigation API keys stay behind too: they're locked to the phone
  they were entered on.
- **Crash texts are followed until they go out.** Each text now reports back from the phone
  network; with no signal it's retried for about 25 minutes, and the alarm shows how many got
  through, which are still being tried, or which couldn't be sent, instead of saying "texted"
  as soon as the text was queued.
- **Big backups import without running out of memory:** document scans in an incoming pack are
  kept on storage, not in memory, and exports read scans one at a time.

### Changed
- **Shared GPX leaves out the first and last 500 m,** like share cards and videos, so a track
  doesn't lead to your door. "Share full GPX" still gives the whole track.
- **Faster as rides pile up:** the last odometer reading and each ride's bike data no longer
  scan every sample ever recorded (database upgrade 9 → 10, data kept).
- Release builds no longer write routine Bluetooth details to the system log, and the ride
  video renderer reuses its buffers instead of allocating new ones every frame.

## [0.2.1] - 2026-10-26

### Changed
- **Unlocking notification access and SMS:** on Android 13+, a downloaded install has both
  locked ("App was denied access"). The app now guides you through it with a picture of where to
  tap, opens App info for you, and carries on by itself once they're unlocked.

## [0.2.0] - 2026-10-26

### Added
- **Ride video (beta):** Share → Share video makes a 3D flyover of the ride on the phone: real
  terrain, light from the ride's time of day, a camera that dives in, chases the route, pauses on
  highlights and circles the finish, with live stats and a closing card. 9:16, 16:9 or 1:1, saved to
  Movies/Bumblebee.
- **Ride Video Studio:** styles, live preview, and settings for story (cold open, chapters, map
  reveal), camera, world (time of day, clouds, water, town names) and you (your bike as the
  marker, a cluster-style dash, ride tags, your photos as postcards).
- **3D bike in the ride video:** the default marker is now a 3D bike in your paint, with an
  optional rider. It points along the road, leans into bends based on your real speed, casts a
  soft shadow and turns its headlamp on after dark. The glow dot and the bike photo are still
  options.
- **Ride video motion and music:** the trail can be coloured by your speed or the gradient,
  with a key; titles type themselves on and numbers count up; round distances and heights get a
  burst of light. Add a song from your phone: the app finds its beat, starts it so the drop hits
  as the camera dives in, lands the cuts on the beat and pulses the trail with it, with volume,
  fades and start point adjustable. The preview plays it in time.
- **Share card photos:** move and zoom your photo behind the card (drag and pinch, with a thirds
  grid), and reset it with one tap.
- **Install help:** a step-by-step install guide, and in-app help when Android greys out
  notification access ("Restricted setting") for a downloaded install.

## [0.1.0] - 2026-10-25

First public beta.

### Added
- **Cockpit:** readiness check (fuel, weather, link, service), live trip computer, ride
  suggestions, odometer milestones, "on this day" and where you parked.
- **Ride:** recording over the cluster link or GPS only, live splits, fuel ahead, break nudges and
  a ghost of your usual pace; afterwards a ride score, replay map, speed and elevation chart.
- **Journey:** cluster turn arrows from Google Maps notifications, with arrow fixes you can teach;
  optional in-app navigation with your own Google or OpenRouteService key, with a key health check;
  trip log, saved places, arrival memory, night and rain layout.
- **Explorer:** ride calendar, monthly goal, records, year heatmap, territory map, badges,
  challenges, riding DNA and ride compare.
- **Garage:** bike health, fuel log and insights, documents with expiry reminders, service plans
  and history, parts wear, cost of ownership and a bike passport.
- **Safety:** crash alerts with an "I'm OK" countdown, editable SOS message with a preview, up to
  three emergency contacts, practice alarm and test SMS.
- **Onboarding:** bike colour with a matching accent (or your own), registration number, contacts.
- **Home-screen widgets:** seven widgets in the new look.
- **Share cards:** four designs with map, photo or transparent backgrounds.
- **Transfer:** single-file backup and restore.
- **Advanced settings and developer options:** nav and alarm tuning, map cache, data clean-up,
  live link view, database counts and a shareable debug report.

### Known limitations
- Tested on the V-Strom 250 SX cluster only.
- Crash detection is a best-effort aid, not a certified emergency device.
