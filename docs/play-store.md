# Publishing on Google Play

What to fill in, in the order the Play Console asks for it. The rules were checked
in December 2026. The texts and pictures are in `fastlane/metadata/android/en-US`.

## 1. Create the app

- Name: `title.txt`. Language: English (United States). App, not game. Free.
- The package name is `tel.halcyon.slapster`. It can never change after this.

## 2. Signing

The app was published with a key that Google made, which can't be changed after the
first release. Our own key only signs the GitHub version and what we upload. So people
can't switch between the two without uninstalling, which the website's help explains.

## 3. App content

| Question | Answer |
|---|---|
| Privacy policy | `https://halcyon.tel/slapster/privacy/` |
| Ads | No |
| App access | Some features need a login. See the instructions below |
| Content rating | Category: utility or all other apps. No to every question about content |
| Target audience | 13 and older. Including children brings extra rules, for no benefit |
| News, health, finance, government | No |
| Advertising ID | Not used |

**Instructions for app access:**

> Playing music and videos on the device needs no login. Slapster has no accounts of
> its own. The Servers tab connects to file servers (SMB or SSH) on the user's own local
> network, with that server's username and password. To try it, share a folder from
> any Windows, Mac or Linux computer on the same Wi-Fi network, and open the Servers
> tab. NFS and DLNA servers need no login.

## 4. Data safety

- Does the app collect or share any of the required user data types? **Yes**, because of
  "Find missing covers", which sends the names of albums, songs and artists to
  MusicBrainz, and feedback.
- Encrypted in transit? **Yes.** Can users request deletion? **Yes**, since feedback was
  added in 1.4.0: `https://halcyon.tel/slapster/privacy/#delete`
- **Files and docs**, which includes information about files, for the covers:
  - **Collected**, not shared: Google doesn't count it as sharing when the user starts
    it and expects it, and the app explains it above the button.
  - Not processed ephemerally, as we can't promise that for MusicBrainz.
  - **Optional**: users can choose.
  - Purpose: **App functionality**.
- For feedback, all **collected**, not processed ephemerally, **optional**:
  - **Personal info > Email address**, not shared, for developer communications.
  - **App activity > Other user-generated content**, the message and the picture of the
    screen, for app functionality and developer communications. Also **shared**, as we
    may post the message on GitHub.
  - **App info and performance > Diagnostics**, the versions, the device's model and the
    open tab, for app functionality. Also **shared**, for the same reason.

Google counts all data that leaves the device as collected, even if the developers
never get it. Which type the names belong to isn't clear from its page, so this is our
reading.

The login to the user's own server isn't declared: it only goes to that server, when
they open it. Google's page doesn't mention servers that users run themselves. If a
reviewer disagrees, add "User IDs" as collected, required, for app functionality.

## 5. Permissions that need a declaration

**Photo and video permissions** (`READ_MEDIA_VIDEO`), frequent use:

> Slapster is a media player. Its Videos tab lists all videos on the device so that
> the user can browse and play them, and shows how far each one was watched. The
> photo picker can only hand over single files that the user picks each time, so a
> video library can't be built with it. Slapster doesn't access photos.

**Foreground service: data sync**, "Other" under both network and local processing:

> Downloads music and videos that the user picked from a server on their local
> network. The user starts each download by tapping the download button. Albums can
> take minutes, and the user expects them to finish with the screen off. If the
> system stopped it, files would be missing. A notification shows the progress, and
> downloads can be cancelled in the app at any time. Moving or copying files between
> internal storage and an SD card, which the user starts in the Files tab, and finding
> missing album covers use it in the same way.

**Foreground service: media playback**, "Media playback":

> Plays music that the user started, with the screen off or while using other apps.
> Interrupting it stops the music. It has a media notification with controls.

Both need a link to a video:

- Data sync: `https://halcyon.tel/slapster/assets/demo-data-sync-1.mp4`
- Media playback: `https://halcyon.tel/slapster/assets/demo-playback-1.mp4`

## 6. Store listing

- Category: Music & Audio. Tags: music player, file sharing.
- Email address: `appdev@colonialpool.co`, as on the website. Visible to everyone.
- Website: `https://halcyon.tel/slapster/`. Terms: `https://halcyon.tel/slapster/terms/`
- Texts, icon, feature graphic and screenshots: from the metadata folder.

## 7. Testing before release

Personal developer accounts made after November 13, 2023 need a closed test first,
with at least 12 testers who stay opted in for 14 days in a row. After that, apply
for production access. Organization accounts don't need this.

## Making a release

1. Raise `versionCode` and `versionName` in `app/build.gradle.kts`, and add
   `changelogs/<versionCode>.txt`.
2. `./gradlew :app:bundleRelease :app:assembleRelease`
3. Upload `app/build/outputs/bundle/release/app-release.aab` to Google Play. It has the
   lists that turn shortened names and addresses in crash reports back into real names. Keep
   `app/build/outputs/mapping/release/mapping.txt` for the GitHub version.
4. Put `app/build/outputs/apk/release/app-release.apk` on GitHub.
5. If the site changed, `scripts/deploy-site.sh`.

This needs the signing folder, and `signing.properties=/path/to/signing.properties`
in `local.properties`.
