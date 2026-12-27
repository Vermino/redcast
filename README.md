# Redcast

An unofficial, open-source Android client for RedGIFs, with Chromecast and autoscroll that keeps
going on the TV.

**18+ only.** Redcast shows adult content from RedGIFs. It isn't affiliated with or endorsed by
RedGIFs, and it hosts no content of its own. The API it uses is unofficial and may change or stop
working at any time.

## Features

- **Sign in** with your own RedGIFs account, or browse as a guest
- **Chromecast** with a continuous queue: clips play one after another, and the phone can be locked
- **Autoscroll** to the next clip, or loop the current one. Redcast remembers your choice
  when you reopen the app, including when you start casting from the gallery
- **Player controls** slide away after three seconds and stay hidden across clips. Tap the
  video to show or hide them. Use the play/pause button to stop or resume playback.
  In **Settings → Playback**, change the timeout, start hidden, or switch back to tap to
  pause. In that mode the eye button hides controls and the first tap brings them back.
  Choose when to show the creator, tags and timeline separately. Cast controls stay visible.
- **More options** in the player can collapse tags, switch between minimal and full
  controls, or lock gestures. The open padlock restores touch controls. Under
  **Settings → Playback**, choose Fit or Fill and optionally hide controls when turning
  sideways. Fill crops the phone video without changing the TV picture.
- **Share a link** with the player share button, or long-press a gallery tile for
  Share clip, Copy link and Share creator. These options also appear under More.
  Redcast accepts public HTTPS RedGIFs watch and creator links via Android's Share
  menu. A shared clip opens as a preview so you decide when to play it. Redcast
  doesn't control RedGIFs' domain verification, so a normal tap may open your browser.
- **Seek** by tapping or dragging the timeline. Drag to preview the time and release to
  jump, on the phone or on a connected TV that supports seeking
- **My Mix:** a feed ranked on your phone from what you like, finish, skip and pin
- **Pull to refresh My Mix** or tap refresh to rotate interests and prioritize clips
  outside the previous 30. Recent activity carries more weight and fades over 30 days.
  Use **Explore more** at the end for a broader selection. Repeat still loops a selected clip.
- **Not interested** in the clip menu teaches My Mix to suggest fewer similar clips. Undo
  reverses the feedback. Pinning an interest updates the mix without interrupting playback.
  Signed-in likes teach the mix after RedGIFs confirms the change.
- **Tune My Mix** lets you adjust discovery, change tag and creator weights, pin or remove
  interests, and clear recent boosts without losing your library. Open **Why this clip?**
  from a My Mix clip's menu to see the original reason for its selection.
- **Feeds, Explore, Library:** three places in a bottom bar, under one header that is the same on
  every page. Feeds has My Mix, Trending and For You, each with a shuffle button in the same place;
  creator and tag pages open from clips
- **Search builder:** several tags at once, words to leave out, and a sort order, narrowed further
  from related tags. Trending, newest, top and most viewed are RedGIFs' own orders; longest,
  shortest, most liked and likes per view it doesn't have, so the phone sorts each page of results
  as it loads, and says so
- **Saved searches** in the Library, each showing how many clips are new since you last looked
- **Muted words** that hide clips everywhere; mute or hide a tag straight from the player
- **Fewer repeats:** a feed leaves out a re-upload of a clip it already has, judged from the listing
  alone: the same length, and either the same poster file or the same creator, size and tags (the
  second not for a length that's a whole number of seconds). Liked, History and the clips in your
  saved lists all show
- **More like this** ranks tag matches and service recommendations together using tag
  rarity, creator, viewing preferences, duration and orientation. **Discover** widens the
  search to newer clips. **Same creator** opens the profile.
- **Likes** that work signed out too (kept on the phone, and they still teach My Mix), **saved
  lists**, watch history and search history, all in the Library
- **Picture in picture:** leaving the app while a clip plays, by Home or the back gesture, shrinks
  the player into a window the shape of the clip, with play/pause and next; autoscroll carries on.
  Not while casting, the app lock still applies, and Settings can turn it off
- **Player rail:** like, save, mute, autoscroll, similar clips and a clip menu that opens as a
  sheet, with the sleep timer as one row
- **Similar clips** in the player: tap one to play it next, on the phone and on the TV, and the
  feed carries on after it
- **Settings** groups pages under Watching, Browsing and App. Find loudness leveling under
  Sound, feed restrictions under Clip filters, and import and export under Data and backup.
- **Hide** clips, creators and tags, and manage them in Settings
- **Layouts:** grid, staggered grid (2 to 4 columns), or a list that plays in place
- **Landscape:** on its side the gallery has wide tiles and its own column count (3 to 6), the list
  fits a whole clip on screen, the bottom bar becomes a rail down the side and the top bar slides
  away as you scroll
- **Themes:** System, Light, Dark, AMOLED, Midnight, Sunset and Forest
- **Video quality:** Auto, HD or SD
- **Hold to sort** a clip into a collection, and collections that carry on into more like them
- **Updates:** checks GitHub releases and offers new versions; you choose whether to install, and
  a download that doesn't match the checksum published with the release is never installed
- **Preloading:** the starts of the next few clips are fetched ahead so each one can begin at once,
  then the nearest three whole on Wi-Fi. It waits while the clip on screen is buffering, fetches
  only the next clip's start on a metered connection and nothing with Data Saver on, and an HD clip
  that stalls carries on in SD
- **Even out loudness:** quiet clips are turned up and loud ones down, so one clip isn't much
  louder than the last
- **Gallery filters** apply across feeds, the player and the TV. Tap **Any length** above the
  gallery, choose **5s** under **Shortest clip** and tap **Apply** to skip clips shorter than
  five seconds. Use **Match screen** and **Sound only** to narrow the results further.
  Unknown values pass. Scroll the row to **Clear filters** without changing hidden or muted items.
- When RedGIFs asks the app to wait, the gallery and player show when requests will resume.
- **App lock**, sleep timer, and JSON export and import of your data
- **Says when RedGIFs changes its API** instead of showing empty feeds

History, lists and taste stay on your phone unless you export them.

## Build

```bash
./gradlew :app:testDebugUnitTest :app:assembleRelease
```

The unit tests include UI tests that run the whole app under Robolectric against a fake RedGIFs
(`app/src/test/java/com/oak404/redcast/ui`), so they need no device or network.

Needs JDK 17 and Android SDK platform 37. The APK lands in `app/build/outputs/apk/release/`. It is
signed with the local debug key, so builds from different machines won't install over each other.

## Dependencies

Forgejo runs Android CI for pull requests into main and pushes to main on the existing
`heavy-linux` runners. The workflow runs the debug tests, including Robolectric, and builds
both variants. It uses an ephemeral debug key, has no release credentials and publishes nothing.
The CI-only Gradle init script prefers Google's Maven Central mirror. Check a revision with
`forge-ci status <sha> Vermino/redcast` and inspect a failed job with
`forge-ci why <sha> Vermino/redcast` before retrying.

Library versions are locked in `app/gradle.lockfile`, and every file Gradle downloads is checked
against the checksums in `gradle/verification-metadata.xml`. A build that would pick up anything
else fails instead. After adding or updating a dependency or a build plugin, write both again and
commit them with the change:

```bash
./gradlew :app:dependencies --write-locks
```

```bash
./gradlew --write-verification-metadata sha256 :app:testDebugUnitTest :app:assembleRelease :app:assembleDebug
```

A task that isn't in that list (lint, say) may need files the list doesn't cover yet; add the task
to the second command and run it again.

Run the second command against an empty Gradle home (for example `GRADLE_USER_HOME=/tmp/gradle-cold`,
deleted afterwards). With a warm cache Gradle reuses parent POMs and BOMs it resolved earlier and
never records them, so the metadata looks complete but a fresh checkout or CI runner fails on them.

## Releasing

Bump `versionCode` and `versionName` in `app/build.gradle.kts`, commit, then:

```bash
scripts/release.sh "What changed"
```

It builds and tests the APK, tags the commit, and publishes a GitHub release with the APK and a
`SHA256SUMS` file (`sha256sum` format) attached. Installed copies find it through the releases API
and offer it as an update. Android only installs an update signed with the same key, so every
release has to come from the same signing key.

When someone taps Update, the app downloads `SHA256SUMS` and the APK into its own cache and
compares the APK's SHA-256 with the published one before opening Android's installer. If they
differ, the APK is deleted and the dialog says it wasn't installed.

**A release without a checksum is refused.** Every release published before this check has none.
The app says so in the dialog, downloads nothing and points to the releases page, where the APK can
still be installed by hand. This strands no one: copies from before the check install updates
without it, so they can still update to the first release that has a checksum. A release published
by hand, without `scripts/release.sh`, must have `SHA256SUMS` attached too, or installed copies
won't take it.

What the checksum does and doesn't protect against: it comes from the same release as the APK, so
it catches a download that was corrupted, cut short or swapped on the way. It does not catch a
compromised release, because whoever can replace the APK there can replace `SHA256SUMS` too. The
signing key is the protection against that; choosing a proper release key is tracked separately.

## How it works

- **Guest browsing:** `/v2/auth/temporary` tokens, cached because RedGIFs limits how often they can
  be requested.
- **Sign-in:** the real site runs in a WebView because login sits behind a Cloudflare captcha. A
  script limited to `www.redgifs.com` reads the bearer token the site attaches to its own API calls.
  The app never handles the password, and an off-screen WebView renews the token from the site's
  session cookie.
- **Phone autoscroll:** the feed is one ExoPlayer playlist, and the pager follows the player.
- **Cast:** the media host refuses Chromecast's default media receiver, so `CastRelay` serves clips
  from the phone over the local network, behind a random token and limited to the media host.
  `CastController` keeps a short window queued, tops it up as clips finish, and loops a finished
  feed. `CastKeepAliveService`, a foreground service, keeps that going with the phone locked.

## License

[MIT](LICENSE)
