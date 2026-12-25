# Slapster

An Android app for music players: browse the music on your local network
servers and download it straight to the player.

**Status:** early development. There is nothing usable yet.

## Planned

- Browse and download from SMB/Samba, NFS and DLNA servers
- Save to internal storage or an SD card
- Layouts that work on small player screens

The main target is the Innioasis G5 (reported by Android as "STAR 1"), but
Slapster is meant to work on other devices running Android 8.0 or later.

## Building

Needs JDK 17 and the Android SDK.

```
./gradlew :app:assembleDebug
```
