# Cap Flix

Cap Flix is an Android app that plays the movies and TV shows on your own computer. It signs in to a [Jellyfin](https://jellyfin.org/) server that you run, reaches it over [Tailscale](https://tailscale.com/), and plays video with libVLC, the engine inside VLC.

Version 1.0.1. Built with Kotlin and Jetpack Compose.

## How it works

```
Movies and TV folders ──> Jellyfin on your PC ──Tailscale──> Cap Flix on your phone
                          matches titles, finds artwork,      browses, plays, resumes,
                          tracks progress, converts video     picture-in-picture
```

| Part | What it does |
| --- | --- |
| Jellyfin server | Reads your folders, matches files to titles, downloads artwork, tracks watch progress, and converts video when a file is too large to stream. |
| Tailscale | Connects your phone to your PC over an encrypted private network, so you never open a port on your router. |
| Cap Flix | Shows your library, plays video with libVLC, and reports progress back to Jellyfin. |

## Requirements

- A computer that runs Jellyfin and stays on while you watch. The setup steps below use Windows.
- Tailscale on the computer and on the phone, signed in to the same account.
- An Android phone with Android 8.0 (API 26) or newer and a 64-bit ARM processor (`arm64-v8a`). The build includes only that processor type to keep the APK small.
- To build the app: Android Studio with JDK 21.
- Optional: an NVIDIA graphics card, for faster video conversion.

## Quick start

New to this? [Get started with Cap Flix](docs/getting-started.md) walks through the whole setup, from Tailscale to your first movie.

## Set up Jellyfin

### 1. Name your files the way Jellyfin expects

Jellyfin matches titles by file and folder name. Rename files before you add the folders so that it only ever sees clean names. Follow the Jellyfin guides for [movies](https://jellyfin.org/docs/general/server/media/movies/) and [shows](https://jellyfin.org/docs/general/server/media/shows/).

### 2. Install Jellyfin

1. Download the Windows installer from [jellyfin.org/downloads/windows](https://jellyfin.org/downloads/windows). Use the stable release. If Windows Smart App Control blocks the installer, confirm that it came from jellyfin.org or GitHub, then allow it.
2. Choose **Basic Install**. Jellyfin then starts with Windows.
3. Open `http://localhost:8096`. The setup wizard starts.

### 3. Run the setup wizard

1. Set the language to English.
2. Create a user with a strong password. Cap Flix signs in with this account.
3. Select **Add Media Library** for each folder:
   - Content type **Movies**, display name `Movies`, and your movies folder. Under **Movie options**, turn on **Automatically add to collection** to group series such as Alien or Star Wars.
   - Content type **Shows**, display name `TV Shows`, and your TV folder.
   - Set language to English and country to United States for both libraries.
4. On the remote access page, keep **Allow remote connections** on, because Tailscale connections count as remote. Leave automatic port mapping **off**.
5. Let the first library scan finish. A large library takes a while.

To check your work, open `http://localhost:8096` and confirm that titles appear with artwork.

### 4. Turn on hardware conversion (optional)

Jellyfin converts a video when the original is too large for the connection. An NVIDIA card does this much faster than the processor.

In **Dashboard > Playback > Transcoding**:

1. Set **Hardware acceleration** to **NVIDIA NVENC**.
2. Turn on hardware decoding for H264, HEVC, MPEG2, VC1, VP8, VP9, HEVC 10bit, VP9 10bit and AV1. The RTX 30 series supports all of these.
3. Turn on **Enable hardware encoding**.
4. Turn on **Allow encoding in HEVC format**. Phones play HEVC, and it needs about half the data of H.264.
5. Turn on **Enable tone mapping**. It converts HDR and Dolby Vision to normal colors when a file has to be converted.
6. Save.

### 5. Allow your phone through the Windows firewall

Open PowerShell as administrator and run:

```powershell
New-NetFirewallRule -DisplayName "Jellyfin (Tailscale + home)" -Direction Inbound -Protocol TCP -LocalPort 8096 -RemoteAddress 100.64.0.0/10,LocalSubnet -Action Allow
```

The rule accepts connections to port 8096 only from Tailscale addresses (`100.64.0.0/10`) and your home network (`LocalSubnet`).

### 6. Add the Intro Skipper plugin (optional)

With the plugin installed, Cap Flix shows a **Skip Intro** button, and the "Up next" card waits until the credits start.

1. In Jellyfin, open **Dashboard > Plugins > Repositories** and add `https://intro-skipper.org/manifest.json`.
2. Open **Catalog**, install **Intro Skipper**, and restart Jellyfin.
3. Wait while it scans your episodes in the background.

## Build and install the app

1. In Android Studio, select **File > Open** and choose this folder. Let Gradle sync. The project uses Android Gradle Plugin 8.11.1, Kotlin 2.2.0, and Gradle JDK 21.
2. Select **Build > Build App Bundle(s) / APK(s) > Build APK(s)**. The APK is at `app/build/outputs/apk/debug/app-debug.apk`.
3. Copy the APK to your phone and install it. Or connect the phone and select **Run**.

## Sign in

1. Turn Tailscale on, on the phone.
2. Open Cap Flix and enter your server address:
   - Your PC's Tailscale name, for example `http://my-pc:8096`.
   - Or its Tailscale address, for example `http://100.x.x.x:8096`.
3. Enter the Jellyfin username and password from the setup wizard.

If you leave out the port, Cap Flix uses `8096` for `http` addresses.

Plain `http` is accepted only on private networks: Tailscale (`100.64.0.0/10`, `*.ts.net`, or a machine name with no dot), your home network (`10.x.x.x`, `172.16.x.x` to `172.31.x.x`, `192.168.x.x`), and this phone. Any other address must use `https`. The app stores a sign-in token and never your password.

## Features

### Browse

- Home screen with a billboard (logo art, Play, My List, Info), Continue Watching with progress bars, Next Up, Recently Added, My List, "Because You Watched", Top Rated Not Yet Seen, Collections, and rotating genre rows.
- Home, Movies and TV Shows tabs. Full-list grids sort by recently added, A to Z, newest, top rated, or random.
- Title pages with a backdrop, logo, rating, year, runtime, format badges (4K, HDR, Dolby Vision, 5.1, Atmos), overview, cast, director, My List, Watched, and More Like This.
- For shows, a season picker and an episode list with stills, progress and watched marks. **Play** starts the right episode: the next one or the one in progress.
- A **Version** picker for movies that you keep in more than one cut, such as a director's cut and a theatrical cut.
- Search as you type, and a genre directory.

### Play

- Plays what VLC plays: MKV, MP4, AVI, WMV, HEVC 10-bit and AV1 video, DTS and TrueHD/Atmos audio, and ASS, PGS and SRT subtitles.
- Resumes where you stopped. Progress syncs to Jellyfin every 10 seconds, so the PC and phone agree.
- **Audio and Subtitles** panel. English audio is chosen automatically, which fixes releases that default to another language. Subtitles default to foreign-language parts only. Picture-based subtitles (PGS) can be burned in when a video is converted.
- **Skip Intro** (with the plugin), an **Up Next** card with a 10-second countdown over the credits, and **Watch Credits**.
- Double-tap the left or right side to jump 10 seconds back or forward. Drag up or down on the left side for brightness and on the right side for volume.
- Fit, Fill and Crop zoom, speeds from 0.75x to 2x, and picture-in-picture (press Home while a video plays).

### Streaming quality

The default setting is **Auto**. You can change it for all videos in **Settings**, or for one video from the player.

| Setting | Behavior |
| --- | --- |
| Auto | Streams the original file on unmetered Wi-Fi, and converts to 8 Mbps on mobile data or any metered connection. |
| Original file, always | Never converts. |
| 40 Mbps (4K) | Converts to this limit. |
| 20 Mbps (1080p, best) | Converts to this limit. |
| 10 Mbps (1080p) | Converts to this limit. |
| 8 Mbps | Converts to this limit. |
| 4 Mbps (720p) | Converts to this limit. |
| 2 Mbps (data saver) | Converts to this limit. |

If the original file will not stream, the app falls back to a converted stream.

### Downloads

Download movies and episodes to the phone and watch them with no connection to the PC: on a plane, in the car, or anywhere Tailscale can't reach home.

- **Where:** a **Download** button on every movie page, a download icon on every episode, and **Download season** next to the season picker.
- **Sizes:** you pick a size each time, and the dialog shows how big each one is and how much room the phone has.

| Size | What you get |
| --- | --- |
| Original file | The file on the PC, byte for byte, with every audio and subtitle track. |
| High (1080p) | About 3.7 GB an hour, converted by your PC at 8 Mbps. |
| Medium (720p) | About 1.9 GB an hour, at 4 Mbps. |
| Small (480p) | About 0.8 GB an hour, at 1.5 Mbps. |

A smaller copy is only offered when it saves real space. It keeps one audio track (your language from Settings) and saves text subtitles as separate files. A 4K Dolby Vision file that the phone can't show in the right colors defaults to the 1080p copy, which fixes the colors.

- **One at a time:** downloads queue up and run one after another, so a whole season doesn't start twenty conversions on the PC at once. A notification shows progress.
- **Picks up where it stopped:** if the connection drops, the PC sleeps or the phone restarts, the download continues from the last piece saved instead of starting over. It keeps trying for a few hours, then shows **Retry**.
- **Wi-Fi only by default.** Turn off **Download over Wi-Fi only** in Settings to also use mobile data.
- **Room check:** a download that won't fit (with 1 GB kept free for the phone) isn't started.
- **Downloads tab:** everything saved, with its size and progress. Tap to play, or delete one title, a whole show, or everything (in Settings). Deleting only removes the copy on the phone.
- **Offline playback:** a downloaded title always plays from the phone, even when the PC is reachable. With no connection, Cap Flix opens straight to Downloads, keeps your place on the phone, plays the next downloaded episode, and tells Jellyfin where you stopped once it's back online.

Finished downloads go in the phone's **Movies > Cap Flix** folder, with a folder for each show and readable names like `Heat (1995).mkv` and `The Office S02E05 - Halloween.ts`. File apps and other video players can see them, and they stay if Cap Flix is uninstalled. No storage permission is needed (Android 11 and newer; older phones keep downloads in the app's own folder). Subtitle files saved for smaller copies stay inside Cap Flix, so other players show those copies without subtitles. Smaller copies are `.ts` files, which VLC plays; some gallery apps don't.

## Troubleshooting

| What you see | Likely cause | What to do |
| --- | --- | --- |
| "Use your Tailscale address or an https address." | The address is a plain `http` address outside a private network. | Use your PC's Tailscale name or address, or an `https` address. |
| "Can't reach (address). Is Tailscale on and Jellyfin running on the PC?" | Tailscale is off on the phone or PC, Jellyfin is stopped, or the firewall blocks port 8096. | Turn Tailscale on for both devices. Confirm that the Jellyfin service is running. Check the firewall rule in step 5 of the Jellyfin setup. |
| "Wrong username or password." | Jellyfin rejected the sign-in. | Use the account from the setup wizard. |
| "Jellyfin answered with error (number)." | Jellyfin returned an error other than a sign-in failure. | Open Jellyfin on the PC and check its logs under **Dashboard**. |
| Purple and green picture in some 4K videos | The file is Dolby Vision Profile 5, which phones without Dolby Vision cannot show correctly in any player. | Cap Flix detects these files and asks the server to convert them. This needs working transcoding, so check step 4 of the Jellyfin setup. |
| No **Skip Intro** button | The Intro Skipper plugin is missing or has not finished scanning. | Complete step 6 of the Jellyfin setup and wait for the scan. |
| A download says "Waiting for Wi-Fi" | **Download over Wi-Fi only** is on and the phone is on mobile data. | Connect to Wi-Fi, or turn the setting off in Settings. |
| A download says "Jellyfin said no" | Your Jellyfin user isn't allowed to play videos that need converting. | In Jellyfin, open **Dashboard > Users**, pick your user, and turn on **Allow video playback that requires transcoding**, or download the original file. |
| A smaller copy never starts | The PC can't convert videos. | Check step 4 of the Jellyfin setup, or download the original file. |

## Planned

- A TV app for Google TV and Fire TV, with a remote-friendly interface.
- Profiles ("Who's watching?").
- Thumbnails while scrubbing, and Chromecast.
- A yearly "Wrapped" summary built from Jellyfin's play history.

## Project layout

```
app/src/main/java/com/derek/capflix/
  data/      Jellyfin API client, data models, saved sign-in and settings
  data/downloads/  Download queue (DownloadWorker), saved list, offline playback helpers
  player/    PlayerController (original or converted playback, tracks, progress reports, next episode),
             PlayerScreen (controls), PlayerActivity (full screen and picture-in-picture)
  ui/        Screens: home, detail, browse, search, settings, login, downloads
```

Run the download logic's unit tests with `gradlew test` (no phone needed).

## Credits

The Bungee wordmark font is bundled under the SIL Open Font License, as in Cap Tunes.
