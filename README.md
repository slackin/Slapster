# Slapster

An Android app for music players: download music from your local network
servers straight to the player, and play it.

**Status:** early development. SMB/Samba servers work; NFS and DLNA don't yet.

## What it does

- Finds servers on your Wi-Fi network
- Browses SMB/Samba shares, with a remembered login
- Opens your chosen server and folder on launch
- Marks the files and folders that are already on your device, even if you've
  moved or renamed their folders
- Lets you pick or create the folder each download goes in
- Downloads files or whole folders to internal storage or an SD card, with the
  screen off, picking up again if the connection drops
- Plays the music and videos on the device, with artists, albums, folders,
  search, a queue, and control from the lock screen and headsets
- Remembers your place in music and videos

## Planned

- NFS and DLNA servers
- Playlists

## Odd folder names?

If a folder shows up as something like `A6CZ2G~9`, its real name has a character
SMB doesn't allow, such as `?` or `:`. Add this to the share in `smb.conf`:

```
vfs objects = catia
catia:mappings = 0x22:0xf022,0x2a:0xf02a,0x3a:0xf03a,0x3c:0xf03c,0x3e:0xf03e,0x3f:0xf03f,0x5c:0xf05c,0x7c:0xf07c
```

The main target is the Innioasis G5 (reported by Android as "STAR 1"), but
Slapster is meant to work on other devices running Android 8.0 or later.

## Building

Needs JDK 17 and the Android SDK.

```
./gradlew :app:assembleDebug
```

Use `assembleDaily` instead for everyday use, as it runs much faster.

## Third-party code

Besides the libraries in `gradle/libs.versions.toml`, the app includes
`app/libs/media3-decoder-ffmpeg.aar`. It contains
[Media3's FFmpeg decoder](https://github.com/androidx/media/tree/release/libraries/decoder_ffmpeg)
(Apache License 2.0) and [FFmpeg](https://ffmpeg.org) 6.0 (LGPL 2.1 or later).
`scripts/build-ffmpeg-decoder.sh` builds it from their source code.
