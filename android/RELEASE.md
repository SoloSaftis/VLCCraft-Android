# Android TV release procedure

Use a fresh, clean checkout of the **public commit** produced by the maintainer's
`android/publish-public.sh`. Run the commands from its root. The public tree must
contain the key file page and libaacs. No Blu-ray keys or key database are included.
The page can download one after a warning.

The TV manifest supplies both version values. Raise versionCode for each new
release. Version 0.1.0 uses code 2, following test code 1. Check the code of any
test installation that needs to migrate.

## Prepare the host

Follow [Build](README.md#build) on Linux x86_64. Use Python 3.12 or newer,
GNU tar, xz, Git, JDK 21, Android platform 35, build tools 35.0.0 and NDK
28.2.13676358. Install Rust nightly with Cargo. Even the standard source
archive includes oadec and its locked crates. For the renderer also install
the nightly Android targets and Rust documentation.

Use a local disk for android/.work and a checkout without spaces. Do not share
native output directories. A cold build fetches missing inputs. Use the
installed SDK and JDK under android/.work or set their absolute paths.
Use a backed-up release keystore with a single signing entry. Its store and
key passwords must match. Put the password alone on the first line of a
protected file. Keep both files outside every checkout and release directory.

```sh
export JAVA_HOME="$PWD/android/.work/jdk"
export JOBS=5 VLCCRAFT_OBJECTS=0
export RELEASE_KEYSTORE=/secure/vlccraft/release.p12
export RELEASE_PASSWORD_FILE=/secure/vlccraft/release.pass
android/release.py
```

Choose 0 for standard or 1 for experimental local object audio. Build once.
The latter includes libcraftobjects.so in both APKs. Describe its PCM output,
possible downmix and fallback in the notes. Atmos output is unverified.

For the owner's full build run `android/release.py --personal` from a separate
clean internal checkout with the **same release credentials**, app ID and
version policy. Its personal directory is private. Neither build uses vendor SDKs.

## Move an existing installation to the release key

Keep the exact old signing key. Check the device ABI and installed certificate.
For a 32-bit test install run this **in place of** the normal release command,
with the same environment as above. For 64-bit use arm64-v8a.

```sh
export OLD_KEYSTORE=/secure/vlccraft/old.p12
export OLD_PASSWORD_FILE=/secure/vlccraft/old.pass
android/release.py --rotate armeabi-v7a
```

Keep the migration directory private. It contains the signing lineage and one
extra APK. Back up data where possible. On Android 9 or later install that APK
as an update over the matching test build, without uninstalling. Check the data
and signature before installing the next ordinary release. Android 8 sees only
the old signer on this APK and cannot transition to the new key this way.
A different old key or a downgrade can also prevent updating. Uninstalling
erases app data. Test the update on the intended device before relying on it.

## Review the output

```sh
cd android/.work/VLCCraft-Android-TV-0.1.0-standard/public
sha256sum -c SHA256SUMS
```

For the renderer replace standard with objects. Check CERTIFICATE-SHA256.txt
against the independently recorded release certificate. Review the per-ABI
manifest, FFmpeg settings, VLC modules and linked archive members. The notices
include a conservative set of contribs, including build tools. Review the
actual link reports for omissions and mixed licences. Verify artwork, movie
data and format rights and test the exact signed files before distribution.

The source step runs automatically. To repeat just that step in the matching
public build checkout, with the same environment and caches, run
`android/source-release.py android/.work/source-review`. The archive contains
BUILD.txt and SOURCE-SHA256SUMS. Check them after extraction. Preserve hidden
directories when copying the sources. Keep the source archive, GPLv3 text,
notices, certificate fingerprint and checksums alongside both APKs. Retain
the public commit and all artifacts for each release.

## Offline packaging rehearsal

With cached engines, contribs, libaacs repository and optional renderer,
use disposable credentials outside the repository and run
`android/release.py --package-only --rotate armeabi-v7a`. This rebuilds the
bridge, libaacs and UI. It skips the engine build and source archive. The
rehearsal directory can contain internal code. Never distribute it.
