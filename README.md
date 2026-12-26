# VLCCraft for Android TV

A media player for Android TV and Google TV, built on VLC 4 and the desktop player
[VLCCraft](https://github.com/SoloSaftis/VLCCraft). It has its own interface for the
remote control and plays files, network media, live TV and USB discs.

**This is a development version.** There is no download yet: build it from source.
It has been tried on one device, the Google TV Streamer (4K), and on an emulator.

## What it does

- Plays local and USB files, with resume, playlists, bookmarks, chapters and two subtitles
- Reads DVD and Blu-ray discs from a USB drive. Blu-ray Java menus are not supported
- HDR10 output on displays that support it
- SMB, SFTP, FTP, HTTP and DLNA sources, podcasts and live TV with a programme guide
- GPU upscaling, picture adjustments, equalizer and music visualizations
- HDMI audio with passthrough or decoding to PCM
- Themes and accent colours

Some features have only been tested on the emulator. The app contains no disc keys.

## Build

See [android/README.md](android/README.md) for the requirements, build steps and remote
control reference. In short, on Linux x86_64:

```sh
android/setup-sdk.sh --accepted-sdk-terms
android/build-tv.sh
android/deploy-tv.sh
```

## Source and licence

The Android app is in [`android/`](android). The rest of the tree is the VLC 4 based
engine, including the desktop sources it shares with VLCCraft. See [COPYING](COPYING)
and [COPYING.LIB](COPYING.LIB) for the licences, and the notices in each file.

This is an unofficial project. It is not made or endorsed by VideoLAN or Google.
