# Slapster

An Android app for music players: browse the music on your local network
servers and download it straight to the player.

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

## Planned

- NFS and DLNA servers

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
