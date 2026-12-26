# VLCCraft for Android TV

A media player for Android TV and Google TV, built on VLC 4 and the desktop player
[VLCCraft](https://github.com/SoloSaftis/VLCCraft). It has its own interface for the
remote control.

![Sintel playing in VLCCraft with the controls, timeline and chapter marks](doc/screenshots/android/player.webp)

**0.1.0 is a development preview** for Android 8 or later. See the
[release notes](android/RELEASE_NOTES.md) for sideloading, earlier device tests and known limits.

## What it does

- Plays local and USB files with resume, playlists, bookmarks, chapters and external subtitles. Two subtitles can be shown at once.
- Opens SMB, SFTP, FTP, HTTP and DLNA sources, podcasts and live TV with a programme guide.
- Offers picture adjustments, experimental GPU upscaling and HDR, an equalizer and music visualizations. Try OpenGL compatibility mode for SDR if HDR gives a black picture.
- Decodes audio to PCM. HDMI passthrough depends on Android, the device and receiver.
- USB DVD and Blu-ray playback is experimental. Blu-ray Java menus are unsupported. The public build includes libaacs. No Blu-ray keys or key database are included. You can choose your own key file, or download one in the app after a warning. We suggest using this only for science and research, with discs you own. Protected Blu-rays do not play without a key file. To use your own, copy `KEYDB.cfg` to a USB stick or the Download folder, choose it under **Blu-ray disc keys** and open the disc again. Blu-ray support uses [libaacs by VideoLAN](https://www.videolan.org/developers/libaacs.html) ([source copy, no keys](https://github.com/SoloSaftis/libaacs)). The DVD library includes DVD player keys.

## Pictures

Taken in the app on an Android TV emulator at 1920×1080.

### Home and library

<table>
<tr>
<td width="50%"><img src="doc/screenshots/android/home.webp" alt="Home page with four large tiles and a list of sources"><br>Home</td>
<td width="50%"><img src="doc/screenshots/android/library.webp" alt="Grid of films with pictures, lengths and watched marks"><br>Your videos as a grid or a list</td>
</tr>
<tr>
<td width="50%"><img src="doc/screenshots/android/continue.webp" alt="Library page with half-watched films and progress bars"><br>Continue watching</td>
<td width="50%"><img src="doc/screenshots/android/library-light.webp" alt="The film grid with a light theme and a blue accent"><br>Light or dark, with your own accent colour</td>
</tr>
</table>

### Playback

<table>
<tr>
<td width="50%"><img src="doc/screenshots/android/menu.webp" alt="Playback menu beside a paused film"><br>The playback menu stays beside the film</td>
<td width="50%"><img src="doc/screenshots/android/chapters.webp" alt="List of eight chapters beside the film"><br>Chapters</td>
</tr>
<tr>
<td width="50%"><img src="doc/screenshots/android/subtitles.webp" alt="A film scene with a Spanish and an English subtitle"><br>Two subtitles at once</td>
<td width="50%"><img src="doc/screenshots/android/statistics.webp" alt="Technical details on top of a playing film"><br>Playback statistics</td>
</tr>
<tr>
<td width="50%"><img src="doc/screenshots/android/picture.webp" alt="Menu with upscaling, HDR, colour, detail and effects"><br>Picture and upscaling</td>
<td width="50%"><img src="doc/screenshots/android/music.webp" alt="Purple visualization with a sun and mountains above the music controls"><br>Music with a visualization</td>
</tr>
</table>

### Wide films on a TV

<table>
<tr>
<td width="33%"><img src="doc/screenshots/android/fit.webp" alt="A wide film with black bars above and below"><br>Fit: the whole film, with black bars</td>
<td width="33%"><img src="doc/screenshots/android/stretch.webp" alt="The same film stretched over the whole screen"><br>Stretch: every edge, but a changed shape</td>
<td width="33%"><img src="doc/screenshots/android/fill.webp" alt="The same film enlarged with the sides cut off"><br>Fill: the right shape, but cut sides</td>
</tr>
</table>

### Live TV, podcasts, discs and settings

<table>
<tr>
<td width="50%"><img src="doc/screenshots/android/guide.webp" alt="Programme guide with five channels and what is on now and next"><br>Programme guide for live TV</td>
<td width="50%"><img src="doc/screenshots/android/podcasts.webp" alt="List of podcast episodes with dates and lengths"><br>Podcasts</td>
</tr>
<tr>
<td width="50%"><img src="doc/screenshots/android/disc.webp" alt="Page for a Blu-ray with play, disc menu and chapters"><br>Page for an unprotected Blu-ray</td>
<td width="50%"><img src="doc/screenshots/android/settings.webp" alt="Settings with categories on the left and video options on the right"><br>Settings</td>
</tr>
</table>

The [picture credits](#picture-credits) are at the end of this page.

## Privacy

No VLCCraft account is required. The app has no advertising or analytics service.
History, bookmarks, settings and saved connections stay on the device. History and
Watch Next start enabled. Android TV can receive a title, resume address, artwork,
position, duration and time for the home screen. You can turn this off and clear
history in the app. Android also receives current playback details.

Opening media (including shared links), browsing the network, casting, podcasts,
artwork and receiver checks contact servers or nearby devices. Servers see your
IP address, requests and any login you use. Subtitle searches can send a title,
language, episode and file fingerprint to OpenSubtitles or TheSubtitleDB.
Episode and optional disc lookups send names or identifiers to TVmaze, Cinemeta,
GitHub or a configured TMDB account.

Online disc naming and remote control start off. Remote commands and playback
details are unencrypted, as are some media protocols. Use trusted networks.
Optional all-files access lets the app read files outside its folder, including
subtitles, playlists, disc images and a key file you choose.

The key database comes from an independent website that is not part of VLCCraft or
VideoLAN. The app contacts it only after you accept a warning, for each download or
update. The website sees your IP address and the language you chose. In some countries
it is against the law to unlock protected discs, even your own.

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
engine, including the desktop sources it shares with VLCCraft. The combined Android app is licensed under [GNU GPL version 3](COPYING.GPLv3).
Original component terms remain in force. See [COPYING](COPYING)
and [COPYING.LIB](COPYING.LIB) for the licences, and the notices in each file. See [credits](CREDITS.md) for the tiger artwork and About for third-party notices.

This is an unofficial project. It is not made or endorsed by VideoLAN or Google.

## Picture credits

The films in the pictures are open films from the Blender project. The pictures show them inside the app, with menus and controls on top, and sometimes cropped or stretched by it.

| Film | Credit | Licence |
| --- | --- | --- |
| [Big Buck Bunny (2008)](https://peach.blender.org) | © 2008 Blender Foundation, www.bigbuckbunny.org | [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/) |
| [Sintel (2010), also as a Blu-ray image](https://durian.blender.org) | © Blender Foundation, www.sintel.org | [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/) |
| [Tears of Steel (2012)](https://mango.blender.org) | (CC) Blender Foundation, mango.blender.org | [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/) |
| [Elephants Dream (2006)](https://commons.wikimedia.org/wiki/File:Elephants_Dream_(2006)_1080p24.webm) | Blender Foundation | [CC BY 2.5](https://creativecommons.org/licenses/by/2.5/) |
| [Caminandes: Llama Drama (2013)](https://commons.wikimedia.org/wiki/File:Caminandes-_Llama_Drama_-_Short_Movie.ogv) | Blender Foundation | [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/) |
| [Caminandes: Llamigos (2016)](https://commons.wikimedia.org/wiki/File:Caminandes_3_-_Llamigos_-_Blender_Animated_Short.webm) | Blender Foundation | [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/) |
| [Glass Half (2015)](https://commons.wikimedia.org/wiki/File:Glass_Half_-_Blender_Open_Movie-full_movie.webm) | Blender Studio | [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) |
| [Hero (2018)](https://commons.wikimedia.org/wiki/File:HERO_-_Blender_Open_Movie-full_movie.webm) | Blender Studio | [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) |
| [Spring (2019)](https://commons.wikimedia.org/wiki/File:Spring_-_Blender_Open_Movie.webm) | Blender Studio | [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) |
| [Coffee Run (2020)](https://commons.wikimedia.org/wiki/File:Coffee_Run_-_Blender_Open_Movie-full_movie.webm) | Blender Studio | [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) |
| [Sprite Fright (2021)](https://commons.wikimedia.org/wiki/File:Sprite_Fright_-_Blender_Open_Movie-full_movie.webm) | Blender Studio | [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) |
| [Charge (2022)](https://commons.wikimedia.org/wiki/File:Charge_-_Blender_Open_Movie-full_movie.webm) | Blender Studio | [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) |
| [Wing It! (2023)](https://commons.wikimedia.org/wiki/File:WING_IT!_-_Blender_Open_Movie-full_movie.webm) | Blender Studio | [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) |

Music: "Morning Mood" by Edvard Grieg, recorded for [Musopen](https://archive.org/details/MusopenCollectionAsFlac), public domain.
The TV channels, programmes and podcast in the pictures are invented. The makers of the films and music have no connection with VLCCraft.
