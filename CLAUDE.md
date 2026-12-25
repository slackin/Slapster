# Slapster

An Android app that runs on a music player, browses the music on local
network servers and downloads it to the player's storage.

## Status

Project skeleton only: it builds and shows a placeholder server list. No
protocol, browsing or transfer code exists yet. Keep this section current.

## Decisions

- Runs on the player itself. The main target is the Hicel STAR 1 (Innioasis
  G5); other Android devices should work too, so don't hardcode its details.
- Protocols: SMB/Samba first (the owner's server), then NFS and DLNA. Each one
  implements `MusicSource`; browsing and transfer code must not depend on a
  specific protocol.
- Kotlin and Jetpack Compose, one `:app` module, minSdk 26.

## Main target: STAR 1

- Android 12 (API 31), arm64, 2.7 GB RAM, no root.
- 480x800 screen at 210 dpi (about 366x610 dp), so layouts must be compact.
- Music lives in `Music` on an exFAT SD card. Get the card's location from
  Android, never a fixed path: its ID differs per card.
- exFAT rejects characters that servers allow. Pass every downloaded file and
  folder name through `safeFileName`.

## Building

- `./gradlew :app:assembleDebug :app:testDebugUnitTest`
- Under WSL, the Linux `adb` can't see USB devices on Windows, and it answers
  on port 5037 for the Windows `adb.exe` too. Run the Windows one on its own
  port: `adb.exe -P 5038 devices`.

## Guiding principles

- Keep signing keys, keystores and file server logins out of git. This
  repository is public.
