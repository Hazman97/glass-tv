# Glass TV

**A console-style home screen for Android TV and Google TV, with Malaysian prayer times, the weather and
Bahasa Melayu, on a TV stripped of its bloat and ads.**

Glass TV debloats any Android TV or Google TV over Wi-Fi, with no root and nothing that can't be undone, then
swaps the ad-filled home screen for its own console layout: one row of large app tiles over the selected app's
colours and a picture of a place that changes every week, a large glass clock and, if you want them, the next
prayer time, the weather and a panel for the house cameras and Tapo plugs.

## Screenshots

The console layout on the Android emulator, at the size of a 1080p TV, with the prayer times and the weather
for Kuala Lumpur. The emulator has phone apps, so the tiles show app icons where a TV shows the apps' TV banners.

![Home: the greeting, Hijri date and weather at the top left; the prayer, Home, Wi-Fi, Dim, Sleep and Settings chips at the top right; a row of app tiles with YouTube selected; the glass clock on the right; Recent and All apps at the bottom](docs/screenshots/console-home.webp)

*Home with YouTube selected: its red washes across the screen, with Recent and All apps at the bottom.*

![Prayer Times for Friday 18 December 2026 in Kuala Lumpur, Imsak to Isyak, with Asar in 22 minutes marked](docs/screenshots/console-prayer-times.webp)

*OK on the prayer chip opens today's times from JAKIM e-Solat, with the next prayer marked.*

![All apps: a grid of app tiles, six to a row](docs/screenshots/console-all-apps.webp)

*All apps: every app on the TV, six to a row.*

![The ambient screen: a photo of the Petronas Twin Towers fills the screen, with the date and a large glass clock at the top and the place's name at the bottom left](docs/screenshots/console-ambient.webp)

*After two minutes without a key, the place picture fills the screen.*

The place picture in these screenshots is
[Kuala Lumpur Malaysia Petronas-Twin-Towers-01.jpg](https://commons.wikimedia.org/wiki/File:Kuala_Lumpur_Malaysia_Petronas-Twin-Towers-01.jpg)
by CEphoto, Uwe Aranas, [CC BY-SA 3.0](https://creativecommons.org/licenses/by-sa/3.0/), dimmed by the
launcher and blurred on Home. These four screenshots are shared under the same licence.

## What you get

Home is the console layout (`"layout": "console"` in a theme, [themes/console](themes/console)):

- **One row of apps.** Large tiles across the top, in the order you arranged them on the TV, else in the
  `dock_apps` order, then A to Z. The selected tile grows and gets a white ring, and the tiles after it move
  aside. Its name is shown large below the row, with the kind of app above it (Video, Games, Music & audio…)
  and when you last opened it beneath.
- **The room takes the app's colours.** The selected app's colours wash across the screen over a softened copy
  of the week's place picture, and a soft light in the same colour drifts across the top right.
- **A glass clock.** The time in large, softly graded glass letters behind the apps, with the date above it.
- **At the top**, a greeting (good morning, afternoon or evening) with the Hijri date and the weather under it
  once they are set up; on the right, small chips for the next prayer, the house cameras, the network (Wi-Fi
  name or Ethernet, and VPN when one is up), the dimmer, the sleep timer and Settings.
- **At the bottom**, Recent: the apps you opened last (up to three, with what is playing first), then All apps,
  a grid of every app, six to a row. The name and country of the place behind Home sit at the bottom right.
- **An ambient screen.** After two minutes without a key the place picture fills the screen, with the date and
  a large glass clock at the top and the place's name at the bottom. Any key brings the apps back.
- **Arrange your apps from the remote.** Hold OK on an app for **Move**, **Hide from Home** and **App info**.
  Move picks the app up: it wiggles, Left and Right carry it along the row, and OK puts it down. Hidden apps
  stay in All apps, where holding OK puts them back on Home.
- **Comes back as you left it.** Back from an app, the row is where you left it; Home pressed on Home goes
  back to the first app (closing the ambient screen or All apps first).
- **A new place every week.** Once a week the TV takes the pictures Bing has shown on its home page over the
  past days (landmarks, landscapes, wildlife) and deletes last week's. Pictures with people in them are
  skipped: by the words in their caption, and by Android's own face detector on the TV. No key, no account.
  Home moves on to the next picture when you come back to it after a while.
- **Keeps itself clean.** Every 15 days, while Home sits idle, the TV clears its app caches, where the Play
  Store leaves gigabytes of download leftovers that can make apps open to a blank screen. No computer needed,
  sign-ins and app data are never touched; the TV asks once to allow it.

## Extras

Each one needs a theme key, a one-time command or the Home button helper (see [Setting it up](#setting-it-up));
every theme key is in [themes/README.md](themes/README.md).

- **Prayer times for Malaysia** (`prayer_zone`, from JAKIM e-Solat). The next prayer sits in its chip and
  counts down in its last hour; press OK on it for the whole day's timetable, Imsak to Isyak (tomorrow's after
  Isyak). When a prayer's time begins: a full-screen announcement on Home, or a one-minute banner over any
  other app, optionally pausing what is playing (`prayer_pause`) and playing an azan (`azan`). A reminder 30
  minutes before Jumaat; in Ramadan the chip shows Imsak and Berbuka. `auto_dim` darkens the screen from
  Isyak to Subuh.
- **Weather and the Hijri date** under the greeting: the temperature now, and rain or a thunderstorm due in the
  next six hours (`weather_at`, from Open-Meteo, no key, fetched at most every half hour while Home is in
  front). The Hijri date comes with `prayer_zone`.
- **Bahasa Melayu** (`"language": "ms"`), whatever language the TV itself is in: the launcher's words, and the
  days and months its clocks spell out. Malay is the console layout's only translation; in other languages
  its words stay in English.
- **The Home panel: cameras and Tapo plugs** (`cameras`, `tapo`). The Home chip, or a remote button set to
  `"camera"`, opens it over whatever is on: the camera live on the left, the Tapo plugs on the right, each
  socket a tile that OK turns on or off (every outlet of a power strip too). OK on the camera makes it full
  screen, where Left and Right change camera or, on a camera that pans and tilts (`"ptz": true`), the arrows
  turn it over ONVIF; Channel up and down change camera. Back steps out, then closes the panel, and nothing
  streams once it is closed. Cameras are RTSP streams of H.264 video (no sound), played by the TV's own
  decoder; the plugs are spoken to on the home network, not through TP-Link's servers.
- **A screen dimmer.** A remote button set to `"dim"` (e.g. the Prime Video button) opens a panel over any app;
  the arrows make the picture darker or lighter. It is a layer over the picture, as a box can't reach the TV's
  backlight, and it lifts at 6 am. The moon chip on Home steps it through 25, 45 and 65%.
- **Sleep timer.** The chip on Home steps through 30, 60, 90 and 120 minutes (and off); then the box goes to
  standby.
- **Night mode** (`night_mode`): from 10 pm to 6 am the picture behind the apps goes darker and warmer.
- **Remote buttons** (`remote_buttons`): the shortcut buttons the stock launcher handled open an app of your
  choice from anywhere, or All apps (`"all_apps"`), the Home panel (`"camera"`) or the dimmer (`"dim"`).
- **Now playing**: an app that keeps playing in the background (a music app) shows first in Recent, with its
  title and artist; OK pauses or plays it. YouTube on TV stops playing when you leave it, so it never shows
  here.
- **A photo screensaver** ("Places and clock"): the week's places, each slowly drawing closer, with the date and
  the glass clock at the top and each picture's name, place and credit. The analog clock screensaver is still
  there too.
- **Photos of Malaysia** (`"places_from": "malaysia"`) instead of Bing's pictures: quality-reviewed photos from
  Wikimedia Commons (mosques, beaches, islands, waterfalls, skylines…), a new random set each week, each
  credited with its photographer and licence.

## Setting it up

**Using an AI coding agent** (Claude Code, Codex, Cursor, Copilot…)? Point it at this repository and ask it to
set up your TV. [AGENTS.md](AGENTS.md) tells any agent, even a small model, how to do it safely on any Android TV or Google
TV: it first works out which Glass TV your TV can run (the Android launcher, the LG webOS app, or neither on
Samsung and Roku), then
asks before each change, backs up first, never uninstalls, and checks each step with you as it goes.

The full step-by-step guide for debloating and installing is in
[docs/CLEANYOURTV-README.md](docs/CLEANYOURTV-README.md), and [PROMPT.md](PROMPT.md) lets a coding assistant do
it for you. In short:

```bash
python3 -m venv tools/venv && tools/venv/bin/pip install -r tools/requirements.txt
export TV_HOST=192.168.1.50                                   # your TV's IP address
tools/disable.sh examples/<your tv>/debloat.txt               # debloat
HOME_KEY_SERVICE=1 launcher/build-and-install.sh              # build the launcher and make it Home
tools/theme.sh themes/console                                 # the console layout, or your own theme folder
```

On Windows every script has a PowerShell twin:

```powershell
python -m venv tools\venv; tools\venv\Scripts\python.exe -m pip install -r tools\requirements.txt
powershell -ExecutionPolicy Bypass -File tools\disable.ps1 -TvHost 192.168.1.50 examples\<your tv>\debloat.txt
powershell -ExecutionPolicy Bypass -File launcher\build-and-install.ps1 -TvHost 192.168.1.50 -HomeKeyService
powershell -ExecutionPolicy Bypass -File tools\theme.ps1 -TvHost 192.168.1.50 themes\console
```

- The theme switches the console layout on. Without `"layout": "console"` the launcher falls back to the
  original glass dock layout, which is still in the code.
- Remote buttons, the dimmer (and `auto_dim`) and the sleep timer need the Home button helper
  (`HOME_KEY_SERVICE=1`, `-HomeKeyService`); the sleep timer also needs Android 9 or newer. Android switches
  the helper off whenever the launcher is reinstalled, so pass it on every install.
- The console layout has no Inputs menu. For HDMI and AV, `INPUT_KEY_SERVICE=1` (`-InputKeyService`) at
  install makes the remote's Input button (KEYCODE_TV) open the TV's input switcher from any app.

A few extras need the TV's permission once. Run each line on the TV with
`tools/venv/bin/python -I tools/tv.py '<command>'` (`tools\venv\Scripts\python.exe` on Windows):

```sh
appops set com.gathin.tvhome SYSTEM_ALERT_WINDOW allow                              # prayer banners over other apps
cmd notification allow_listener com.gathin.tvhome/com.gathin.tvhome.MediaListener   # Now playing
settings put secure screensaver_components com.gathin.tvhome/.PhotoDream            # the photo screensaver
am broadcast -n com.gathin.tvhome/.ThemeReceiver --es camera_auth user:password     # the cameras' sign-in
```

The cameras' sign-in never goes in the theme: it is kept in the launcher's private storage. The Tapo account
is typed once on the TV (Sign in to Tapo, in the Home panel) and kept there too.

Glass TV clears the TV's caches by itself every 15 days ([how](docs/cache-clean.md)). To clean several TVs
from one computer instead, [`tools/cache-clean.sh`](docs/cache-clean.md) finds the TVs on your network and
clears their caches, leaving sign-ins and app data untouched.

## Your own theme

Copy [themes/console](themes/console) to a folder of your own, add the keys you want and push it with
`tools/theme.sh <folder>`. For example:

```json
{
  "layout": "console",
  "dock_apps": ["com.google.android.youtube.tv", "com.netflix.ninja"],
  "language": "ms",
  "prayer_zone": "WLY01",
  "prayer_pause": true,
  "auto_dim": 45,
  "weather_at": "3.14,101.69",
  "night_mode": true,
  "places_from": "malaysia",
  "remote_buttons": {"BUTTON_7": "dim"},
  "cameras": [{"name": "Front door", "url": "rtsp://192.168.1.20:554/stream1", "ptz": true}],
  "tapo": ["192.168.1.30"]
}
```

`WLY01` and the coordinates are Kuala Lumpur. Button names differ between remotes (`BUTTON_7` is the Prime
Video button on a Mi Box S 2nd gen): run `logcat -s TvHome.Keys` on the TV and press the button to see its
name. All keys are listed in [themes/README.md](themes/README.md).

Places are on from the start. With `"places": false` the launcher uses the theme's own pictures instead
(`wallpaper.jpg`, or a `wallpapers/` folder to rotate through). It goes online only for what is switched on:
the weekly places pictures, the month's prayer timetable (`prayer_zone`), the weather (`weather_at`) and a
one-time azan download (`azan`). The cameras and plugs are reached on the home network only.

## Which TVs work

Android TV and Google TV, Android 8 or newer, on the TV or on a box plugged into any TV.
[docs/DEVICES.md](docs/DEVICES.md) lists every tested model and how far each was tested: end to end with
Glass TV, with the original launcher, or debloat only, plus what is expected to work and what cannot. Its
end-to-end tests were made with the original glass layout; the console layout is part of the same launcher,
with the same Android 8 minimum.

## LG and Samsung TVs

LG TVs run webOS and Samsung TVs run Tizen; neither can run Android apps, and neither lets any app replace its
home screen or the Home button. For the full Glass TV, plug in a Google TV or Android TV box (Chromecast with
Google TV, Xiaomi Mi Box, NVIDIA Shield): the TV becomes the screen and Glass TV is Home. On LG, a version you
open as an app is in preview in [webos/](webos/README.md); it has the original glass layout, not the console
one.

## Credits and licence

- Built on [CleanYourTV](https://github.com/Gathin23/cleanyourtv) © 2026 Gathin, MIT licence — see
  [LICENSE](LICENSE). Its debloat lists, tools and launcher are the foundation of this project.
- Started from [Glass TV](https://github.com/cocombee/glass-tv), which turned CleanYourTV's launcher into the
  glass one: the original glass dock layout, the weekly places and the webOS preview come from there. The
  console layout and the extras above were added here.
- The Outfit typeface is under the SIL Open Font License (`launcher/FONT-LICENSE-OFL.txt`).
- The Inputs icon is from Google's Material Icons (Apache 2.0).
- Pictures of places and their captions are Bing's daily images (Microsoft) or, with
  `"places_from": "malaysia"`, photos from Wikimedia Commons shown with their photographer and licence. The
  launcher fetches them on your own TV; the screenshots of the original layout in `docs/screenshots` show
  some of them.
- Gotham, used in the original promo pictures in `docs/screenshots` only, is a Hoefler&Co. typeface and is not
  part of this repository.
