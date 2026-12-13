# Privacy Policy — HEiXA PLAY

*Last updated: 13 December 2026*

HEiXA PLAY is a free, open-source media player for Android (based on [mpvRx](https://github.com/Riteshp2001/mpvRx) by Riteshp2001, licensed under AGPL-3.0). It is maintained by Shivam Sony ([@sonaaar9n](https://github.com/sonaaar9n)).

## Summary

- No ads, no analytics, no tracking SDKs.
- No account is needed to play local media.
- The app does not send your media files, library or playback history to the developer.
- Optional features that connect to a server only send what that feature needs, and are governed by that service's own privacy policy.

## Data stored on your device

Settings, playback history, playlists, favourites and any credentials you enter for servers (Jellyfin, Navidrome, Subsonic, network shares, AI providers) are stored locally on your device. Credentials are stored encrypted on the device. Uninstalling the app removes this data.

## Android permissions

| Permission or capability | Why it is used |
| --- | --- |
| Internet | Network streams, metadata, subtitles, lyrics, servers, casting, update checks and any AI provider you configure. |
| Video and audio access / storage access | Build and browse your local media library and perform file operations you request. |
| Modify audio settings | Playback volume and audio routing. |
| Foreground services | Ongoing playback and user-started downloads. |
| Wake lock | Keep playback running while the screen is off. |
| Notifications | Media controls, progress and downloads. |
| Microphone | Optional audio-visualisation and speech features, processed on the device unless you explicitly use a configured speech provider. |
| Install packages | Hand a downloaded HEiXA PLAY update to Android's package installer (not used by the Play Store build). |
| Biometrics | Optional secure-folder unlock, handled by Android. |
| USB host | Optional access to compatible attached storage. |

Denying an optional permission only limits the related feature.

## Network features

The following features contact external services only when you use or enable them:

- **Update check:** contacts the GitHub Releases API of this project (`github.com/sonaaar9n/HEiXA-PLAY`) to look for a newer version. GitHub receives your IP address and the usual request headers.
- **Subtitles, metadata, lyrics, artwork:** requests are sent to the provider you select.
- **yt-dlp and torrent streaming:** contact the sites or peers you choose. Torrent use exposes normal peer-to-peer network activity.
- **Google Cast:** exposes the selected local media through a temporary, tokenised link on your local network while casting.
- **AI features:** text you submit is sent to the AI provider whose API key you configure.

## Crash reports and logs

If the app crashes, a report is saved **on your device only**. It is shared only if you choose to copy or send it.

## Children

The app is not directed at children and does not knowingly collect personal data.

## Changes

This policy may be updated; the latest version is always at <https://github.com/sonaaar9n/HEiXA-PLAY/blob/master/PRIVACY.md>.

## Contact

Open an issue at <https://github.com/sonaaar9n/HEiXA-PLAY/issues>.
