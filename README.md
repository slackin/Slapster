# Slapster

An Android app for music players: download music from your local network
servers straight to the player, and play it.

**[Get it on Google Play](https://play.google.com/store/apps/details?id=tel.halcyon.slapster)**, or from the
[releases](https://github.com/slackin/Slapster/releases/latest) on devices without it.
The website has more, including help: https://halcyon.tel/slapster/

## What it does

- Finds SMB/Samba, NFS, DLNA and SSH (SFTP/SCP) servers on your Wi-Fi network
- Finds the ones at home through your own VPN too, if you turn that on
- Opens your chosen server and folder, with a remembered login
- Marks the files and folders that are already on your device, even if you've
  moved or renamed their folders, or keep them in several places
- Downloads files or whole folders to internal storage or an SD card, in the
  folder you pick, also with the screen off or after the app was closed
- Shows what was added to a folder since last time, to download it in one go
- Plays from the server without downloading
- Plays the music and videos on the device, with artists, albums, folders,
  search, a queue, an equalizer, a sleep timer, and lock screen and headset control
- Lets your car browse your music over Bluetooth, by playlist, artist, album, song
  or folder, if the car supports it and the phone doesn't block it. Samsung phones
  and some Motorola phones only let cars browse a few apps that were chosen for them,
  and no other app can change that. [More about cars](https://halcyon.tel/slapster/support/#car)
- Moves, copies, renames and deletes files and folders on the device, for example
  from internal storage to the SD card, in the folders you let it manage
- Finds missing album covers online, if you ask it to
- Makes playlists, as standard .m3u8 files that other players can use, and plays
  the ones already on your device

## NFS servers

Slapster needs NFS version 3. Linux servers refuse apps unless the folder has the
`insecure` option in `/etc/exports`, because apps can't use the ports that NFS
expects by default:

```
/srv/music 192.168.1.0/24(ro,insecure)
```

## SSH servers

Slapster lists and reads files through SFTP, which is what `scp` uses these days
too. OpenSSH has it turned on by default. You can log in with a password or a
private key. Slapster looks for servers on port 22.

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

## License

Copyright (C) 2026 the Slapster contributors

Slapster is free software: you can redistribute it and/or modify it under the terms
of the [GNU General Public License](LICENSE), version 3, as published by the Free
Software Foundation. It is distributed in the hope that it will be useful, but
without any warranty; without even the implied warranty of merchantability or
fitness for a particular purpose.

Slapster [doesn't collect anything about you](https://halcyon.tel/slapster/privacy/),
except what you choose to send as feedback.

## Third-party code

Besides the libraries in `gradle/libs.versions.toml`, the app includes
`app/libs/media3-decoder-ffmpeg.aar`. It contains
[Media3's FFmpeg decoder](https://github.com/androidx/media/tree/release/libraries/decoder_ffmpeg)
(Apache License 2.0) and [FFmpeg](https://ffmpeg.org) 6.0 (LGPL 2.1 or later).
`scripts/build-ffmpeg-decoder.sh` builds it from their source code. All licenses are
in the app, under About Slapster.
