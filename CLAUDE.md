# Slapster

An Android app that runs on a music player. It browses the music on local
network servers, downloads it to the player's storage, and plays it.

## Status

Asks for the user's folders when it's first opened. Shaking the device sends feedback.

Works, for SMB, NFS, DLNA and SSH servers: scanning the network, also through a VPN (not
for DLNA), browsing, a default
server and folder, downloading files or whole folders in the background (also
after the app was closed), marking what is already on the device, finding what
was added since last time, and playing without downloading.

Plays the music and videos on the device: library by artist, album, song, folder
and playlist, search, queue, shuffle, repeat, equalizer, sleep timer, and
background and headset control. Cars can browse the library over Bluetooth.

Manages the files in the folders the user picks: browse, move, copy, rename,
delete, and create folders.

Shows covers from the files, from images next to them, or found online when the
user asks for that.

Not built: subtitles from separate files, NFS version 4, SSH servers on other ports than
22, and matching DLNA files with ones that were downloaded another way, as DLNA doesn't
give file names.
Keep this section current.

## Decisions

- Runs on the player itself. The main target is the Hicel STAR 1 (Innioasis
  G5); other Android devices should work too, so don't hardcode its details.
- Protocols: SMB/Samba (the owner's server), NFS, DLNA and SSH. Each one implements
  `MusicSource`; browsing and transfer code must not depend on a
  specific protocol.
- SMB uses smbj, plus Rapid7's dcerpc to list shares.
- SMB is signed and encrypted by `NativeCrypto`, not smbj's own Java code, which
  held the STAR 1 to 0.2 MB/s. On a Moto G Play, it encrypts 240 MB/s instead of 6 to 8.
- SMB is only encrypted if a server insists on it, for all shares or for one. smbj
  encrypts everything or nothing, so `SmbSource` first asks without. A server that
  insists answers "access denied", at the login or when opening a share. Then it tries
  again with encryption, and remembers that until the app is closed.
- Four files download at once: about 7 MB/s on the STAR 1, against 3.6 for one at
  a time. Eight was no faster. Measure speed on the player, as the emulator hides
  slow code.
- Saved logins are encrypted with an Android Keystore key. Never log passwords
  or put them in saved instance state.
- Downloads go to a folder the user picks with Android's folder picker. It is
  the only way to write every file type to an SD card on all supported versions.
- The Files tab also only works in folders the user picks, not with "All files
  access", which Google Play reserves for real file managers.
- Moving, copying and deleting go through `FileOperations`. It never replaces a
  file, and deletes an original only after its copy is complete. A folder that was
  moved is only deleted after looking again that it's empty, because deleting a
  folder on Android takes everything in it along, such as a new download.
- `DownloadService` keeps the app awake for both downloads and file changes.
- Downloads never replace or delete existing files. A file is written as
  "name.part", synced, then renamed, because Android can report a full card only
  when syncing.
- By default, downloads keep the server's folder layout, starting below the
  default folder.
- "On this device" (`DeviceCheck`) goes by name and size, whoever put the file
  there, and is worked out each time, never stored. It looks first where a
  download would go, where a folder needs every file to count as complete, except
  playlists that came with an album, as the user can delete those. Then
  it looks anywhere in all folders the user picked, where only music counts (or
  videos, in folders without music), because the owner rearranges albums into
  artist folders.
- Partly downloaded folders have a button of their own, an orange circle with an arrow,
  as the note under their name was easy to miss when scrolling.
- Downloading a folder skips the music and videos that are anywhere in the user's
  folders (`Downloader.leaveOutCopies`), as the owner moves albums. An album that was
  moved completely is left out with its cover. When in doubt it downloads: a copy
  counts for one album only, so that albums that share a song don't get holes.
- The app starts with choosing the save folder, and others that have music, because
  marks were silently missing until the first download. It can be skipped, as the
  picker doesn't work everywhere. Then the Servers tab keeps suggesting it. Whoever
  has a save folder already never sees it (`Settings.needsSetup`).
- Starting a download always shows where it will go, with the choice of another
  or a new folder inside the save folder. New folders are only created by the
  download itself.
- Playback is Media3 in `PlaybackService`; one player does both music and videos.
  The library comes from Android's media index, which reads tags by itself.
- Cars browse `MusicTree` over Bluetooth (AVRCP). Android's Bluetooth asks
  `PlaybackService` for it like any media browser, gives up on a folder after three
  seconds, starts and stops the service for each one, and only offers apps whose first
  level has something in it. So that level is fixed, and `CarLibrary` keeps the rest
  in memory. Android 12 makes its list of apps when Bluetooth is turned on.
- Cars find the playing song in their lists by its number, so songs have the same one in
  `MusicTree` and in the queue (`QueueNumbers`). It's made from the songs of the list, so it
  stays the same after a restart. Media3 counts from 0 in every queue and has no setting for
  it, so `app/build.gradle.kts` changes it while building. A test fails if Media3 changes there.
  Qualcomm's Bluetooth reads the number from the ID, as the third part between commas, and
  otherwise makes up its own: a BMW then kept showing the first album. Folders have no number.
- IDs in `MusicTree` must not have slashes: Qualcomm's Bluetooth takes the names of folders from
  them, and crashed when a BMW asked again while it was inside a folder.
- A BMW pauses before it picks a song from the queue, so `PlaybackService` starts playing then.
- A BMW marks the song in the queue at the place that the picked one has in its folder. So songs
  come first in the lists of `MusicTree`. A part of a long list starts the queue.
- Known, and not solved here: the list in a BMW's head-up display is that of the album announced
  before. The phone gives the car the right list each time. The car only loads that one when it
  connects, or when the phone says that another app plays. Announcing the list or the song again,
  later, or twice didn't help.
- Lists for cars are split at 150 entries, as Media3 cuts them off at 256 KB. There
  are no entries to shuffle or repeat: that's up to the car's own buttons, or the app, as the
  owner decided. Only the system and apps that may
  read the music get to browse.
- Some phones only let cars browse apps with certain package names, whatever other apps
  offer, and nothing in the app can change that. Checked on both in December 2026:
  - Samsung (Android 17): Samsung Music, its China version and the old Google Play Music.
    See also https://support.symfonium.app/t/15068
  - Qualcomm's Bluetooth (Moto G Play 2021, Android 11): `INTEROP_BROWSE_PLAYER_WHITE_LIST`
    in `/system_ext/etc/bluetooth/interop_database.conf`. Its code is `Avrcp_ext`. In
    Qualcomm's published code, Android 11 and 12 have the list, and 10 doesn't.
  `dumpsys bluetooth_manager` shows it: "List of Browsers" on Samsung, and on Qualcomm
  whether the app has feature bit 59.
- When a device starts, Bluetooth and Android ask for music before the storage is there, and
  `MediaIndex` waits for it. To test that, play a song and restart the emulator.
- To test cars without a car: Google's Bumble can pair with the emulator (over netsim)
  and send AVRCP browsing commands.
- Albums are grouped by `MusicLibrary`, not by Android's album ID, which splits
  compilations by singer.
- Every picture goes through `ArtLoader`, also for the notification
  (`SongArtLoader`). A song's own picture comes first, then its album's. Loose songs
  (`Album.isLoose`) never lend each other pictures, because Android files them under
  their folder's name as if they were an album.
- Missing covers come from MusicBrainz and the Cover Art Archive, only when the user
  starts it, as only that and feedback leave the local network. Only exact names
  count: no cover is better than a wrong one. They are kept inside the app
  (`CoverStore`), so music files keep their size and their "on this device" marks.
- MusicBrainz allows one search per second, asks apps to identify themselves with a
  way to reach their makers, and is often too busy, so failed searches are repeated.
- A search for covers never checks anything twice, also after the app was closed:
  `CoverStore` remembers what has a picture of its own and what has none online, until
  the user checks all again. Something that can't be looked up is left for the next time,
  and only three failures in a row end the search, as one album used to stop it for good.
- `MediaExtractors` lets FLAC files have empty bytes between the tags and the music,
  which some tag editors leave behind. Media3 refuses those, other players don't.
- Dolby and DTS sound need FFmpeg, as most devices can't decode them. Ready-made
  builds follow other Media3 versions, so
  `scripts/build-ffmpeg-decoder.sh` makes our own, under the LGPL, `app/libs/*.aar`. Rebuild
  it when changing the Media3 version. It keeps the names of its functions, which the
  release build moves to the file for Google Play, for readable crash reports.
- Playlists are .m3u8 files in "Playlists" in the save folder, so that they
  survive reinstalling and work in other players. Other .m3u files
  are only read, or deleted: directly in folders the user picked, elsewhere with
  Android's own question from version 11 on, and not at all before that.
- Feedback (shaking, or the About page) is POSTed to `site/feedback/index.php`, which
  emails it to the support address and keeps nothing. It needs no secret, as this
  repository is public. Everything that is sent is shown first, and what is sent has to
  match the privacy policy and Google Play's data safety form. It says which tab was
  open, never the names of servers or folders.
- "What's new" compares with a list of what was there last time (`SeenFiles`),
  because the owner doesn't download everything, and dates on servers mislead.
- NFS is a small client of our own, version 3 only. Android apps can't use ports
  below 1024, so servers need the "insecure" option.
- SSH was added for people who asked for SCP. SCP can't list folders, so `SftpSource` uses
  SFTP, as the `scp` command does since 2022. Servers without it, such as Dropbear, get a
  message that says so.
- JSch only does the SSH part. `SftpConnection` reads files by itself, because JSch's own
  SFTP client can take a lost connection for the end of a file, or pass on bytes that never
  arrived. It asks for up to 16 parts ahead, and the files of a download share one connection.
- The user has to trust an SSH server's key once (`HostKeys`), and again when it changes.
  Until then, no login is sent. The key stays when logging out.
- The network behind a VPN is only searched when the user turns that on (`VpnSearch`), as it
  could be an employer's, where it looks like an attack. It's remembered for each VPN by its
  addresses, because Android doesn't tell apps its name. Nothing may be sent into a VPN by
  scanning Wi-Fi either: many VPNs, such as WireGuard's app, don't let apps go around them,
  and then what is meant for Wi-Fi ends up in the VPN (`LocalNetwork.nearby`).
- `VpnLink` works out where to search: near servers that were used before, then where the VPN
  says it leads, then near its DNS server. Only private addresses, and at most 1024.
- `LocalNetwork.useFor` picks the network for a server before each connection. If it could be
  in both, it tries Wi-Fi first, as a café can have the same addresses as home. What goes to
  the internet (covers, feedback) uses the VPN if there is one.
- Only one attempt to log in is made at a time (`MaxAuthTries`), as OpenSSH 9.8 and later
  blocks addresses after wrong logins. That looks like the server hanging up.
- Logins are saved per protocol and address (`nameForLogin`), as one machine can offer both
  SMB and SSH. SMB's are still under only the address, from before there was SSH.
- DLNA links are always opened at the server's known address, as servers with
  several addresses can send another one.
- Kotlin and Jetpack Compose, one `:app` module, minSdk 26.
- The app ID is `tel.halcyon.slapster`, and can't change any more once the app is on
  Google Play. Up to 1.2.1 it was `io.github.slackin.slapster`, which the code's
  packages are still called: `tel.halcyon.slapster/io.github.slackin.slapster.MainActivity`.

## Website

- `site/` is https://halcyon.tel/slapster/: home, help, privacy policy and terms.
  Publish it with `scripts/deploy-site.sh`, which reads the server from
  `local.properties`.
- The app's About page and Google Play link to it. The privacy policy only exists
  there, so change it together with what the app does.
- The server only allows styles, scripts, fonts and media from itself, and no style
  attributes. Files are cached for a week, so give changed ones a new name.
- Only made-up bands on the site, as in the store pictures.

## Releases

- License: GPL 3 only. Libraries have to be compatible with it, and belong in
  `app/src/main/assets/licenses` when they are added.
- `docs/play-store.md` has the steps for releases and for Google Play.
- On Google Play since December 26, 2026:
  https://play.google.com/store/apps/details?id=tel.halcyon.slapster
- The release key is in a folder outside the project that only the owner has. It
  signs the GitHub version, and uploads to Google Play. Google signs what people
  install from there with its own key, so the two versions can't update each other.
- The videos in `site/assets/demo-*.mp4` are linked in the Play Console. Keep them.
- Never use real album covers or artists in store pictures.

## Main target: STAR 1

- Android 12 (API 31), arm64, 2.7 GB RAM, no root.
- A headset's Play button starts the app after it was closed, but not right after
  installing it over USB. Open it once first.
- The owner's player has about 30 unused system apps turned off, and location and
  background scanning. If something odd happens there, that's worth checking:
  `adb shell pm list packages -d`.
- 480x800 screen at 210 dpi (about 366x610 dp), so layouts must be compact.
- Music lives in `Music` on an exFAT SD card. Get the card's location from
  Android, never a fixed path: its ID differs per card.
- exFAT rejects characters that servers allow. Pass every downloaded file and
  folder name through `safeFileName`.
- Installing over USB makes the Play Store scan the app, and on this device the
  scan can get stuck and use several processor cores until the Store is stopped.
  The Store is disabled on the owner's player for that reason. To check:
  `adb shell pm list packages -d`. To undo: `adb shell pm enable com.android.vending`.

## Samba names

SMB can't carry `? : " * < > |` in names. Samba sends "A6CZ2G~9" instead, which
no client can undo. With Samba's `catia` module on the share, it sends stand-in
characters, which `SmbSource` turns back into the real ones.

## Building

- `./gradlew :app:assembleDebug :app:testDebugUnitTest`
- Install `:app:assembleDaily` on the player for real use. It replaces the debug
  build and keeps its data. Debug builds run several times slower, which costs
  battery and makes speed measurements misleading.
- `SmbSourceTest` has tests against a real server, skipped unless
  `SLAPSTER_TEST_SMB_PORT` is set. Use real Samba: impacket's fake server
  refuses dcerpc's share listing. Run them again with `server smb encrypt = required`
  for everything and for only the share, and with AES-CCM. `DlnaSourceTest` and
  `NfsSourceTest` work the same way, with `SLAPSTER_TEST_DLNA_PORT` and
  `SLAPSTER_TEST_NFS=1`. MiniDLNA and NFS-Ganesha are fine for those. `SftpSourceTest`
  uses `SLAPSTER_TEST_SSH_PORT` and what its comment says. Try it with OpenSSH 10 too, as
  that has newer key exchanges and blocks addresses after wrong logins.
- Under WSL, the Linux `adb` can't see USB devices on Windows, and it answers
  on port 5037 for the Windows `adb.exe` too. Run the Windows one on its own
  port: `adb.exe -P 5038 devices`.
- Release and daily builds go through R8, as Google Play wants large apps to be
  optimized, shrunk and obfuscated from February 2027 on. It took the app from 20 to
  7 MB. What it has to keep is in `app/proguard-rules.pro`. It breaks things that are
  looked up by name only while the app runs, and the unit tests don't go through it. JSch
  even goes on without what it can't load, and then calls the server outdated. So
  after changing libraries or those rules, try a release build with real SMB, NFS,
  DLNA and SSH servers and a film with Dolby sound.

## Guiding principles

- Keep signing keys, keystores and file server logins out of git. This
  repository is public.
