# Zapline IPTV

Note: This is AI generated but it's already much better than anything I could find on the market, completely open source, no premium features 

A fast, good-looking IPTV player for Android phones. It's built for big playlists: tens of thousands of channels,
with sane language/country filtering, duplicate merging and a proper TV guide.

> **Zapline is a player only.** It contains no channels, playlists, streams or provider details.
> You bring your own M3U playlist or Xtream Codes login from a provider you are entitled to use.

## Features

**Finding things**
- M3U links, local M3U files and Xtream Codes logins, including multiple saved playlists
- Language and country detection from names, groups (`UK| General`), `tvg-*` tags and flags, with your own overrides and rules
- Duplicate versions of a channel (`HD`, `FHD`, backups) merged into one row, best working version first
- Categories, groups, favourites with your own numbered line-up, and search across channels, the guide, films and series

**TV guide**
- XMLTV guide with now/next on every row and a scrolling grid
- Catch-up (Xtream archive and M3U `catchup` modes), "Start over" on live programmes, reminders with notifications

**Channel health**
- A background check reports which channels in your filters work, plus each version's resolution, codec, audio (5.1/stereo) and bitrate
- It's paced for one-connection accounts: it checks before using a connection, never runs while you watch, and only calls a channel dead after two failed checks

**Player**
- Media3/ExoPlayer: HLS and MPEG-TS, closed captions, audio and quality tracks, speed, sleep timer
- Surf mode (swipe between channels), multiview (two streams), picture-in-picture, portrait mode, rotation lock
- Vertical view with an ambient colour backdrop for films and series
- Signs in to the provider again when a stream is refused, and waits for a free connection when the account is busy
- Chromecast: live MPEG-TS is relayed through the phone as HLS so the TV can play it

**Films, series and sport**
- Film and series libraries, continue watching, and an "up next" countdown between episodes
- Football hub: today's games, which of your channels are showing them, and live stats, line-ups, key moments,
  league tables and live text

## Building

Requirements: JDK 17 and the Android SDK (API 35).

```bash
./gradlew testDebugUnitTest      # unit + Robolectric UI tests
./gradlew assembleRelease        # app/build/outputs/apk/release/app-release.apk
```

Release builds are signed with the debug key unless a release key is configured, either through environment
variables or a git-ignored `keystore.properties` in the project root:

```properties
ZAPLINE_KEYSTORE=/absolute/path/to/release.jks
ZAPLINE_KEYSTORE_PASSWORD=...
ZAPLINE_KEY_ALIAS=...
ZAPLINE_KEY_PASSWORD=...
```

### CI and releases

- `.github/workflows/ci.yml` runs the tests on every push and pull request.
- `.github/workflows/release.yml` publishes a release whenever `main` carries a `versionName` that has no
  release yet. To ship, bump `versionCode`/`versionName` in `app/build.gradle.kts` and push. It also runs for
  `v*` tags and from the Actions tab ("Run workflow").
  It needs these repository secrets: `ZAPLINE_KEYSTORE_BASE64` (the keystore, base64-encoded),
  `ZAPLINE_KEYSTORE_PASSWORD`, `ZAPLINE_KEY_ALIAS` and `ZAPLINE_KEY_PASSWORD`.

## Third-party data

- Football scores and stats come from ESPN's public site API. It's undocumented and may change or stop working
  at any time. Zapline only calls it for today's fixtures and for the single game you're looking at.
- The test fixtures in `app/src/test/resources` are saved responses from that API, kept for parser tests.

## Privacy

There are no accounts, analytics or tracking. Playlists, logins and settings stay on the device unless you export a backup.
Backups include your playlist logins, so keep them private.

## Licence

[GPL-3.0-or-later](LICENSE). You may use, modify and share Zapline, but anything you distribute that's based on it
must also be released under the GPL with its source code.


## Zapline Stream

A second Android app built from the same code (`stream` flavour): films and series through a TorBox account.

- Sources come from Stremio addon links set up with your debrid service (MediaFusion, Torrentio, Comet, AIOStreams…). Pressing Install on an addon's page opens it here. A TorBox key is optional: it's only used when an addon sends plain torrents, to check which are cached and open them.
- Plays from your own TorBox too, with a TorBox API key: downloads that match a film or show turn up in its sources, any other can be added by hand under Sources (or by magnet link), and Library has a TorBox tab. A box set covers every episode in it.
- Downloads to the phone, with everything needed to watch without a connection: details, pictures, subtitles, skip times and your place. Without a connection the app opens to just those (or any time, with offline mode). They're kept inside the app, in the Movies folder or on an SD card, as you choose.
- Playback: subtitles matched to the release with live timing, size and style; clearer voices and night sound; chapters read from the file; skip intro and credits; swaps to a lighter version when the connection can't keep up; each show remembers its audio and subtitles.
- One Play button: the best instant source for this phone (resolution, HDR/Dolby Vision support, audio, language, file size against your connection), falling back to the next one automatically. All sources are listed in plain words.
- Catalogue from Cinemeta, skip intro/recap/credits from TheIntroDB and IntroDB, subtitles from OpenSubtitles.
- Shares Zapline's player: FFmpeg audio decoding (DTS, TrueHD, AC-3), audio sync saved per output device, casting, swipe-through feed, up-next.
- Play on TV: sends only the film to a TV on the same Wi-Fi, using the TV's own player (DLNA: LG, Samsung, Sony and others, no app needed on the TV) or Google Cast. The phone becomes the remote control and can be locked. It resumes at the saved place, picks a version the TV can play, and carries on with the next episode. Audio track, subtitles (the film's own or downloaded) and version are chosen from lists on the phone: a TV's player can't be asked for another track, so the track list at the front of the file is rewritten as it passes through, with the film itself untouched.
- One language setting (English to begin with) for everything: which version is picked, which audio track it starts with, on the phone and on a TV, and subtitles by themselves when a film doesn't have it.
- Seasonal sections (Christmas, New Year, Valentine's, Easter, summer, Halloween) on the home screen while they last, and under Search all year: about 600 hand-picked titles in rows by mood, Christmas episodes of series, and this year's new films. The lists are in `app/src/stream/resources/seasons.txt`.
- Downloads for offline viewing.

Build with `./gradlew assembleStreamRelease` (Zapline IPTV is `assembleIptvRelease`).

## Zapline Books

Audiobooks from a debrid service, with free classics built in, in `books/` (its own app, sharing `core`).

- The catalogue (titles, series, narrators, covers) is Audible's public listing; nothing plays from there. Books play from an audiobook addon link, your TorBox library, magnet links opened with the app, a Torznab indexer you run, or LibriVox. An addon's links are renewed when they run out; with a TorBox key saved, the addon is only needed for searching. **Test** in Settings tries a real search and says what's wrong.
- **Who's that?** listens back over the last minute on the phone (Whisper tiny through sherpa-onnx). With an AI key it says where you are, who's in the scene and what odd words mean, catches you up after a break and answers questions. It gets your place, the words heard, and the series' fan wiki (character list, plot, pages), which is how a misheard name is matched to the right one; it's told to stop at your place unless you ask for spoilers. Without a key it finds the names and says who they are from what you've heard. The book's text (EPUB, added by hand, found in the download, or from Project Gutenberg) makes it exact.
- **Picked for you** and "What are you in the mood for?" ask the same AI for books. Every suggestion is looked up in the catalogue first, so nothing made-up is shown.
- Every edition is listed, dramatised ones included, and "Your sources" searches your own places for any words.
- Chapters from M4B/MP3 files or Audnexus, speed per book, sleep timer with fade and shake, bookmarks that keep the words being read, downloads, listening stats, lock screen and Android Auto.

Build with `./gradlew :books:assembleRelease`.
