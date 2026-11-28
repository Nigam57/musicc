---v0.2.0
Listen Together has been rebuilt, and Spotify sync can now run in the background.

Everyone in a room needs 0.2.0. Rooms now run on Neuma's own server, so people still on 0.1.0 won't be able to join rooms made with this version, or the other way round.

### Listen Together
- Invite links now open Neuma instead of another app's website. You can also share a room as a QR code.
- No more Connect button. Tap Start or Join and it connects on its own.
- Opening an invite asks before joining, and tells you your current music will stop.
- The room screen shows what's playing, who's listening, what's up next and who suggested it.
- As host you can let people in, add or skip suggested songs, hand the room to someone else, or remove someone.
- If you're listening along and tap skip or pause, Neuma tells you only the host can do that, and offers to suggest a song instead.
- When you leave a room, your music pauses instead of carrying on out of sync.

### Fixed
- Listening along stopped syncing after you switched apps or turned the screen off. It now keeps up in the background.
- Rooms sometimes fell apart when the host changed or reconnected.
- After losing signal, Neuma now reconnects as soon as the network is back.
- Pause and skip buttons in the notification or on headphones could fight the host. They no longer do for listeners.
- Error messages say what went wrong, for example when too many rooms were started from your network.

### Spotify
- Syncing liked songs runs in the background with a progress notification, so you can leave the app while it works.
- It carries on where it stopped if it's interrupted, and later syncs only pick up what changed.
- Matching is several times faster.
- Songs it isn't sure about aren't liked automatically. They wait in a review list where you can confirm or pick the right song.

---v0.1.0
First real release after the 0.0.1 beta. Most of the work went into things that were quietly broken, plus a new setup screen and a faster app overall.

**Before you update:** if you have the 0.0.1 beta, uninstall it first. That build was a debug build with a different package name and signature, so this version installs as a separate app and can't take over its data.

### Fixed
- The setup screen no longer flashes up for a second on every launch, and the settings you pick in it actually apply now.
- Playback resumes where you left off after the app is closed or killed.
- The play button works again after a song fails to load.
- If you lose your connection, songs that are already partly cached keep playing, and the mini player tells you you're offline instead of failing silently.
- Lyrics show up in about a second and a half instead of up to nine. A lyrics source that keeps failing is skipped for a few minutes rather than holding up the others.
- Liked songs stopped flipping between liked and unliked when syncing with YouTube Music or Spotify.
- Searching your library for text with % or _ in it works properly.
- The saved queue can't get corrupted by a crash mid-save anymore.
- "New version available" no longer shows up when you're already on the latest version.

### New
- A new setup screen: seven short pages covering theme, accounts, player, navigation, audio and content. You can skip it.
- ListenBrainz scrobbling, under Settings > Integrations.
- Songs can be shared as song.link links, so people can open them in whatever music app they use.
- YouTube's own captions can be used as a lyrics source.
- Songs can be swiped out of the queue even when it's locked.
- Albums and playlists you save can download automatically if you turn it on in the player settings.
- After a crash you can open a pre-filled bug report on GitHub. Nothing is sent unless you submit it yourself.

### Faster
- Starts noticeably quicker (around 15-20% in testing) and uses about 35 MB less memory.
- Switching between tabs is smoother. Home doesn't reload and reshuffle every time you go back to it; pull down to refresh it. Library syncs with your account at most every 30 minutes.

### Other
- The proper Neuma logo is used throughout the app, including the setup screen, About and shared lyric images.
- Links inside the app now point to this repository, and the app shows its own name in every language.
- Links opened from other apps are checked more strictly.

---v0.0.1
First beta.
