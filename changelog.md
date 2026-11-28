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
