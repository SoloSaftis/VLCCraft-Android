# VLCCraft for Android TV 0.1.0 — development preview

Play video and music from local storage, USB drives and network shares with a TV remote. You can resume playback, load external subtitles, listen to podcasts and watch live streams.

## Sideload on Android TV or Google TV

1. Check that you have Android 8 or later. Choose **armeabi-v7a** for 32-bit Android or **arm64-v8a** for 64-bit Android. Some 64-bit processors run 32-bit Android.
2. Download the matching APK. Check its SHA-256 against SHA256SUMS and copy it to the TV, for example on a USB stick.
3. Open the APK in a file manager. If prompted, allow that app to install unknown apps. Choose Install, then turn that permission off again.

If Android rejects an update over a test build, check with the maintainer before uninstalling. Uninstalling erases app data.

## What we tested

On a Google TV Streamer (4K) with Android 14, development builds of this version played local video and music and one 4K HDR10 Blu-ray from a USB drive, with a key file. On that disc we tested PGS subtitles, switching the subtitle language, chapters, stretching and filling the screen, and ejecting. Other discs and drives can behave differently.

On emulators with Android 11 and 16 we tested the menus, first start, opening slow streams and folders, and Back. On Android 11 we also tested pausing and returning from Home, repeat, picture size per film, two subtitles at once, generated DVD and Blu-ray folders, SMB, FTP, SFTP, podcasts, background music and picture-in-picture. Most of these tests used development builds, not the release APKs.

## Known limits

- With two subtitles, a newly chosen track appears from its next line.
- Stretch and Fill can leave a thin black line of about 1% at the top and bottom edges.
- If Android ends the app in the background, the queue and the open page are lost. Saved places in films are kept.
- USB disc reading is experimental. Some discs stopped during reading. Blu-ray Java menus are unsupported.
- The public build includes libaacs. No Blu-ray keys or key database are included. You can choose your own key file, or download one in the app after a warning. We suggest using this only for science and research, with discs you own. Protected Blu-rays do not play without a key file.
- Direct HDR gave a black picture on one video. OpenGL compatibility mode showed it in SDR.
- DTS passthrough lost receiver lock. TrueHD and Atmos bitstream output remain unverified.
- GPU upscaling, long playback and 64-bit ARM hardware need more testing.

## Privacy and licence

History and Android TV Watch Next start enabled. Android TV can receive titles and playback progress. Online searches can send titles, identifiers or a media fingerprint. Some protocols are unencrypted. See [Privacy](../README.md#privacy).

The combined Android app is licensed under [GNU GPL version 3](../COPYING.GPLv3). See the accompanying source archive and THIRD-PARTY-NOTICES.txt for changes and component terms. This independent project is unaffiliated with VideoLAN and Google.
