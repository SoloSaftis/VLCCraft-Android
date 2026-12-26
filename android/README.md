# VLCCraft for Android TV

Development build for Android TV and Google TV (Android 8.0 or later), with earlier tests on the Google TV Streamer (4K). This VLC 4 fork plays local and network media and has experimental USB disc support. The public build includes libaacs. No Blu-ray keys or key database are included. You can choose your own key file, or download one in the app after a warning. We suggest using this only for science and research, with discs you own. Protected Blu-rays do not play without a key file. See [release notes](RELEASE_NOTES.md), [privacy](../README.md#privacy) and [GPLv3](../COPYING.GPLv3) for the combined app.

## Build

From the repository root on Linux x86_64, use Git, Python 3.12 or newer, JDK 21, GNU build tools, binutils, curl, unzip, OpenSSL and the build prerequisites in the desktop README. The bootstrap builds missing VLC host tools locally. Set JAVA_HOME to your JDK or unpack one at android/.work/jdk. Keep the test signing key in a writable XDG_RUNTIME_DIR outside the checkout.

After accepting the [Android SDK terms](https://developer.android.com/studio/terms), run the following once. Leave ANDROID_HOME and ANDROID_NDK unset to use the local SDK.

```sh
android/setup-sdk.sh --accepted-sdk-terms
```

Build both test-signed ARM packages with one command. It fetches pinned VideoLAN build scripts and builds this checkout's VLC engine, JNI bridge and TV application. Set JOBS to limit parallelism. A cold build requires network access and substantial disk space. The bootstrap may regenerate po/Makefile.in.in. Keep generated changes out of commits.

```sh
android/build-tv.sh
```

For a combined 32-bit and 64-bit ARM test APK, run `android/package-arm.sh` after building both targets with matching options. This checks both signing certificates and common contents, then signs and audits `android/.work/tv/VLCCraft-Android-TV.apk`. The standard build omits the [optional local object renderer](objects/README.md). To include it, install the Rust nightly Android targets, run `VLCCRAFT_OBJECTS=1 android/build-tv.sh both`, then repeat the packaging step.

The individual development APKs are in android/.work/tv. Pass arm64-v8a or armeabi-v7a for one target, or --emulator for x86_64. For UI-only changes after the engine builds, use `android/build-tv.sh both --package-only`. Open the project folder as source in Android Studio and use the terminal for these scripts. There is no Gradle project yet.

The test key and its generated password live in the current login runtime directory under vlccraft-probe. A new login may require uninstalling the previous APK, losing its local data. For permanent signing see [release builds](RELEASE.md).

## Install and play

Enable debugging on the TV and authorize the computer. Run `adb devices` and verify the target is listed as device. With one connected TV, run the following. To select among devices, append the adb serial to the script command.

```sh
android/deploy-tv.sh
```

The script reads the model, Android version and ordered ABI list, installs the first matching individual ABI build and starts VLCCraft. Use Open file for the system picker, Browse device videos for indexed files, or open media from a file manager.

## Remote controls

Choose **Browse device videos** or **Browse music** for Android-indexed media, including removable drives. The first row has focus. Move up to search, sort, filter or save the displayed files as a playlist. Hold OK on a row to toggle a favourite. Music advances through the current list. Returning to a video resumes the saved position unless it was within five seconds of either end.

| Remote | During file playback |
|---|---|
| Up or Info | Toggle live VLC statistics, source HDR tags, audio policy and current display rate |
| Down or Menu | Choose audio track, subtitles including Off, audio output, chapters, Go to time, delays, speed, queue, repeat, bookmarks and timer |
| Left or Right | Seek ten seconds. While paused, queue the seek for resume |
| OK | Reveal controls or toggle pause |
| Audio Track or Captions | Open the matching track selector when available |
| Play, Pause, Stop, Next or Previous | Control playback through Android MediaSession. Next and Previous require a queue |
| Back | Hide statistics or controls, then stop and return home |

DVD menus take priority over directional keys. For files with a known duration, **Go to time** lets you select hours, minutes and seconds with Left and Right. Adjust with Up and Down, confirm with OK or cancel with Back. Music can continue in the background and video can continue in picture-in-picture.

- **Audio and subtitle languages** on Home sets preferences for the next file. Choose VLC defaults, the device language or a preferred language. Subtitles also offer Off. Use Down to override tracks during playback.
- **Video** options under Down include picture size, aspect ratio, crop and zoom. Where available, Picture adjustments offers brightness, contrast, hue, saturation, gamma and deinterlacing. Save video frame captures eligible local VLC playback to Pictures/VLCCraft on Android 10 or later, or app storage on older versions.
- **Queue** lets you jump to an item or use shuffle and repeat. Down also offers restart, bookmark, A–B loop and sleep timer controls when applicable.
- **Recently played** combines up to 50 local videos and songs. Press OK to play or resume, or hold OK to restart. Confirming **Clear history** also deletes saved resume positions.
- **Open network stream** accepts HTTP, HTTPS and RTSP addresses. Choose Play for one-time use. Save only simple public addresses without credentials or tokens. **Favourites** lets you play, rename or remove a saved stream. Query strings and fragments are excluded from saving.
- **Music** has Visualizations, Visual resolution, Equalizer, Saved EQ profiles and Audio effects under Down. Save the current EQ by name, apply a saved curve or confirm deletion. Choose embedded Album art or a reactive effect. Full HD (1920×1080) is the default effect resolution. HD (1280×720) reduces GPU load. Optional 4K (3840×2160) may stutter. Use Up to inspect playback while an effect is active.
- **Phone and tablet** controls are experimental. Tap for controls, double-tap the left or right third to seek ten seconds, double-tap the centre to play or pause, or hold to open options. The same build includes touch buttons on touchscreen devices outside TV mode.

## USB discs

Choose **Open USB disc  ·  DVD / Blu-ray** on Home or under **Browse mounted discs**.
Select the optical drive and allow USB access. Both lists then show the disc type
and name, for example **Blu-ray  ·  Movie** or **DVD  ·  Film**. Unnamed audio
and video CDs show **Audio CD** or **Video CD**.

On a DVD or Blu-ray page, **Disc contents**, **Eject disc** (when supported)
and **Unmount disc** stay above the playback options while titles load.
**Unmount disc** releases the drive without ejecting. After ejecting, insert
another disc and choose **Open USB disc  ·  DVD / Blu-ray** again.
VLCCraft reads the disc without copying it. The mount is private to VLCCraft.
The reader uses libudfread 1.2.0 (LGPL-2.1-or-later), bundled with the existing
VideoLAN libbluray 1.4.1 contrib. Keep the matching contrib build for packaging.

## Mounted discs

On the TV home screen choose **Browse mounted discs**. This lists app-visible
UDF and ISO 9660 mounts and, on Android 11 or later, public removable volumes.
The OS must mount the filesystem and grant read access to VLCCraft. A block
device alone is insufficient. The app does not mount filesystems, request
root or open raw devices.

Choose a volume, then **Play DVD Movie**, **DVD Menu**, **Play Blu-ray Movie**
or an individual video. Folder detection looks for VIDEO_TS/VIDEO_TS.IFO or
BDMV/index.bdmv. The app also recognizes these layouts in subfolders of its
own external Movies directory. Back moves up one folder while browsing.
Android controls filesystem caching and drive speed for mounted media.
The USB test app remains separate for unmounted devices.

## USB diagnostic

Run `android/build-probe.sh` to build a separate diagnostic that launches the TV player for DVDs and Blu-rays. It uses the same disposable test key.

```sh
adb install -r android/.work/probe/VLCCraft-USB-test.apk
adb shell am start -n io.github.solosaftis.vlccraft.probe/.ProbeActivity
```

Use a known working, independently powered optical drive and an unprotected data DVD or BD. [Google's USB setup guide](https://support.google.com/chromecast/answer/13988807?hl=en) covers powered hubs for storage. Disconnect other storage. Select Scan again, choose only the optical device, then grant USB access. A worker attempts a Bulk-Only inquiry, capacity check and sector 16 read. Compare the SHA-256 digest with a known sector from the same disc. Never put sector contents or device serials in logs.

Check power, cable and port if no device appears. A UAS-only drive requires a different transport. A no-medium sense response calls for checking the disc. Investigate firmware only if a repeatable OS restriction prevents opening, claiming or transferring on verified hardware. No root or firmware change is part of this build.

### In-app licensed SDK variant

The TV APK can compile one private, non-exported vendor activity for DVD or Blu-ray. There is no external player. Default builds
use libVLC. No vendor SDK or credentials are included.

For a DVD SDK set `VLCCRAFT_DVD_SDK` to the adapter directory. Supply
`DvdActivity.java` matching `tv/standard/DvdActivity.java` and the library layout
below. The DVD activity receives `video/dvd` and a boolean `dvdFeature` (true
for direct playback, false for the menu). It runs in the TV app. The URI
offers file reads and seeks only. If a vendor requires direct USB access,
this interface alone cannot provide it. Confirm Android armv7 support,
drive compatibility and licensing with the vendor before integration.

For an authorized Blu-ray SDK, set `VLCCRAFT_BD_SDK` to an absolute directory
outside version control containing the replacement `DiscActivity.java`,
optional `libs/*.jar` and optional `jniLibs/<abi>/lib*.so`. Keep the package,
class and static `available()` signature shown in the standard source.
Return true only when the SDK is available. The activity owns the vendor UI,
playback and cleanup. It receives the original read-only disc content URI
via `getIntent().getData()` with a single open. Other media continue to use libVLC.
SDKs needing other device access, resources, manifest changes or AAR processing
require additional vendor-specific integration. Check vendor and project
licensing before distributing any combined build.

```sh
VLCCRAFT_BD_SDK="$SDK_ADAPTER_DIR" android/build-tv.sh armeabi-v7a --package-only
```

This uses a previously built engine and writes to `android/.work/tv-sdk/`.
Standard deployment scripts only select `android/.work/tv/`.

### DVD source

Android builds stage VideoLAN VLC 4 dvdnav and its two matching headers from
[53e81c5d](https://github.com/videolan/vlc/tree/53e81c5d2dfab87729c031eb99066e35636e8e72/modules/access)
with source notices retained. Only include paths change. The staging script
verifies the hashes. Desktop sources are untouched.

### Optical buffering

The standard TV player uses an 8 MiB DVD or 64 MiB Blu-ray prefetch ring. It
targets three seconds of unread data using recent consumption. This is an
estimate that changes with bitrate. Playback may start before the ring fills.
Blu-ray requests start at 12 MB/s and can rise to 20 MB/s, the reported PC
maximum. DVD prefetch is capped at 2 MB/s and USB DVD reads at 1.5 MB/s. These are decimal byte rates for
VLC requests, not spindle controls or guaranteed USB throughput. Android may
combine or split requests. If a title sustains a rate above the measured drive
throughput, playback will eventually stall.

The USB app caches the last read in memory, limits transfers to 32 KiB for
DVD and 64 KiB for Blu-ray, and reports errors per read without disabling later requests.
Incomplete sector transfers get up to two retries after 250 and 500 ms. Device refusals are never automatically retried. Return to the USB app to see the error and scan again. The physical drive
must support the inserted medium. Capacity tests do not establish format,
codec, menu or protected playback support.

## HDMI audio and receiver checks

Set **Audio output** on Home or during playback. **HDMI auto** tries only formats Android advertises on the route. **Multichannel PCM** requests decoded audio. **Stereo** requests two channels. Changing playback speed or enabling music EQ, effects or reactive visualizations requests PCM under HDMI auto.

Under **HDMI auto formats**, choose Allow passthrough or Decode to PCM separately for Dolby Digital, Dolby Digital Plus, DTS, DTS-HD and TrueHD. Unavailable means the route did not advertise that format. Restore device defaults clears these overrides. **Dolby transport** chooses which AC-3/E-AC-3 path to try first for the next file, Android codec or IEC 61937. **Android sound settings** opens system-wide controls that affect other apps.

### Optional receiver readout

**Receiver readout** defaults to Off. For a compatible Onkyo receiver, enter its private LAN IPv4 address on Home. **Test** reads the current audio input once without saving. **Enable** saves the address and checks about every five seconds while Up / Info statistics are visible. **Off** removes the address. The AVR line separates input codec, channels and sample rate from listening mode. A dash means the receiver left that field blank.

For a one-time audio and video report from the PC, replace the placeholder with the receiver's numeric LAN address during playback.

```sh
python3 android/receiver-check.py RECEIVER_LAN_IP
```

The app queries eISCP IFA. The PC tool queries IFA and IFV and prints JSON. Both require TCP port 60128 and use read-only queries without device discovery. The PC report separates input and output. A missing reply or blank codec leaves the received format unknown.

**Stereo speaker test** starts silently. Set a low listening volume first. Select Left or Right and press OK for a single 0.6-second PCM tone. Back or Close ends the test. The app does not change volume.

## Display and CEC

Run `android/cec-check.sh` on the authorized Streamer to inspect system routing. With multiple devices, set ANDROID_SERIAL. Use `android/cec-check.sh --activate` only to request One Touch Play, which can wake the TV and switch inputs. Android handles CEC. On Home, **Video decoder** defaults to Automatic. **Match video refresh rate** requests a matching display mode when available.

**HDR video** defaults to Automatic for new installs. It selects OpenGL compatibility on the Google TV Streamer or when matching HDR support is missing. Manual choices include direct output, OpenGL compatibility and a 1080p diagnostic mode. OpenGL can deliver SDR from an HDR source. The source and supported formats shown by Up do not measure panel output. Dolby Vision playback requires an identified compatible source, matching Android decoder and Dolby Vision display. The experimental platform path for profiles 5 and 8 lacks VLC subtitles, chapters, frame stepping, manual audio routing and delay controls. Verify output on real hardware before relying on it.

### Track choice and quality display

**Prefer best audio in the same language** is optional. On a new local movie it compares tracks with the same explicit language, preferring more channels, then known lossless codecs, then an allowed HDMI format. Unknown track roles can be ambiguous. Change tracks manually to override it. The badge in playback controls reports source dimensions and HDR metadata. It does not imply HDR output or indicate a receiver lock.
