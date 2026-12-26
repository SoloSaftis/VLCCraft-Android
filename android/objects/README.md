# Optional Android TV object renderer

From the checkout root, use `VLCCRAFT_OBJECTS=1 android/build-tv.sh armeabi-v7a`.
Replace the ABI with `arm64-v8a` or `x86_64` as needed. The build uses the NDK,
Rust nightly and its matching Android target. See build-objects.sh for the
pinned GPL-3.0-only oadec revision. Keep Cargo.lock with these sources.
The normal build omits the renderer. No media or server connection is required
to render objects during playback.

Home → Object audio lets the user select Auto, stereo, 5.1 or 7.1. Auto
keeps the existing HDMI policy. A manual layout requests PCM for VLC video
and leaves audio track selection to the user. Select a 48 kHz TrueHD Atmos
track. The renderer decodes objects locally into conventional speaker
channels. It cannot deliver individual height objects to the AVR. Android
may further mix the channels. The current implementation handles up to 16
object-program columns. A rejected render falls back to ordinary decoding.
Use logcat with the CraftObjects tag to verify actual rendering.

The separate TrueHD passthrough path uses the FFmpeg spdif muxer for timed
MAT framing on Android when the selected route accepts eight channels at
192 kHz and TrueHD passthrough is allowed. It preserves the original encoded
track. It cannot encode arbitrary object PCM to Dolby MAT 2.x.

## Host tests

Use a short, locally provided 48 kHz TrueHD Atmos elementary stream starting
with a major sync, up to four seconds, with at least two major-sync groups.
After building the optional Android renderer, from android/ run

```sh
cargo +nightly build --locked --manifest-path objects/Cargo.toml --release --target-dir .work/objects-target
python3 objects/test-render.py "$SAMPLE" .work/objects-target/release/libcraftobjects.so
cc -g -fsanitize=address,undefined objects/test-mux.c -o .work/test-mux $(pkg-config --libs --cflags libavformat libavcodec libavutil)
.work/test-mux < "$SAMPLE" > .work/test.spdif
ffmpeg -v error -f truehd -i "$SAMPLE" -c copy -f spdif -y .work/ref.spdif
cmp .work/test.spdif .work/ref.spdif
```
