# Privacy policy

*Slapster for Android. Last changed December 25, 2026.*

**Slapster doesn't collect anything about you.** There are no accounts, ads,
analytics or trackers, and its developers never receive any data from it.

## What stays on your device

- **Your music and videos.** Slapster reads them to list and play them.
- **Your settings**, including playlists, the play queue, and how far you
  watched each video.
- **Album covers** that were found online.
- **Logins to your own servers**, if you choose to have them remembered. They are
  encrypted with a key that can't leave the device, and aren't included in backups.

Uninstalling Slapster removes all of this, except for downloaded files and
playlists, which are ordinary files in the folders you chose.

## What it sends over the network

Slapster connects to devices on your own local network:

- When you look for servers, it checks the addresses on your Wi-Fi network for
  file and media servers.
- When you open a server, it sends that server your login and requests for files.

What a server does with this is up to whoever runs it, which is usually you.
SMB logins are never sent as readable text. NFS and DLNA have no logins, and
like many things on a home network, they aren't encrypted.

There is one exception, and it only happens when you tap **Find missing covers**.
For albums and songs without a cover, Slapster then sends their names and artists
over an encrypted connection to [MusicBrainz](https://musicbrainz.org), a free music
database, and downloads the covers from the
[Cover Art Archive](https://coverartarchive.org), which is kept by the
[Internet Archive](https://archive.org). As with any website, they can see your
internet address. They also see that the request comes from Slapster, and its
version. Nothing else is sent, and nothing that says who you are. What they
do with it is in the privacy policies of the
[MetaBrainz Foundation](https://metabrainz.org/privacy) and the
[Internet Archive](https://archive.org/about/terms.php).

## Permissions

| Permission | Why |
|---|---|
| Music and audio, videos | To list and play what is on the device |
| Notifications | To show downloads and playback controls |
| Network access | To reach your servers, and to find covers if you ask for that |
| Running in the background, keeping the device awake | To finish downloads and other long work, and keep playing with the screen off |

Slapster can only change files in the folders you pick: the one for downloads and
playlists, and any you add in the Files tab. It only moves, copies, renames or
deletes your files when you ask it to.

## Children

Slapster is for everyone, and collects nothing from children either.

## Changes and questions

Changes to this policy appear on this page, and its history is public.
For questions, [open an issue](https://github.com/slackin/Slapster/issues).
Please don't include private information there, because everyone can read it.
