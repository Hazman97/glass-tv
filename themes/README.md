# Themes

A theme is a folder with a `config.json` and, optionally, a `wallpaper.jpg`. Pushing one changes the
launcher's dock, layout and look on the TV without rebuilding the APK: the launcher reads
`config.json` as an overlay over its built-in `config.xml` the next time it starts.

```bash
TV_HOST=192.168.1.50 tools/theme.sh themes/aurora          # push a theme and restart Home
TV_HOST=192.168.1.50 tools/theme.sh --reset                # back to the built-in config.xml
powershell -ExecutionPolicy Bypass -File tools\theme.ps1 -TvHost 192.168.1.50 themes\aurora
```

| Theme | What it does |
|---|---|
| `default/` | The built-in look written out as JSON, as a starting point for your own |
| `aurora/` | A dark aurora wallpaper (teal and violet on navy, darker at the bottom) with a matching background colour |
| `six-columns/` | Six smaller tiles per row and one grid row visible under the dock |
| `console/` | The console layout: one row of apps at the top, the focused app's colours behind everything, its name and category with Open, Options and All apps under it, a glass clock, recent apps at the bottom, and an ambient clock over the week's place after two minutes idle. Add the keys below for prayer times, weather, Malay, night mode and the dimmer |

## Keys

Every key is optional; a missing key keeps the value from `config.xml`, an unknown or wrongly typed key
is ignored, and a file that doesn't parse is ignored as a whole, so a theme can never break Home.

| Key | Type | Meaning |
|---|---|---|
| `places_from` | `""` or `"malaysia"` | Where the places pictures come from. Empty: Bing's pictures of the week, worldwide. `"malaysia"`: quality-reviewed photos of Malaysia from Wikimedia Commons (mosques, beaches, islands, waterfalls, skylines…), a new random set each week, each credited with its photographer and licence as CC BY-SA asks |
| `prayer_pause` | boolean | With `prayer_zone`: when a prayer's time begins, pause what is playing (Netflix, YouTube…) as the remote's pause button would |
| `azan` | https URL | With `prayer_zone`: an azan recording, downloaded once into the launcher's folder, played when a prayer's time begins while the TV is on (not for Imsak or Syuruk); it stops when the announcement is closed. E.g. a freely licensed one from Wikimedia Commons |
| `weather_at` | `"lat,lon"` | The weather under the greeting (console layout): temperature now, and rain or a thunderstorm due in the next six hours, from Open-Meteo (no key), fetched at most every half hour and only while Home is in front |
| `auto_dim` | 0 to 80 | With `prayer_zone`: at Isyak the dimmer turns on at this percent until Subuh, unless it is already on. `0` (default) never |
| `cameras` | list of `{"name", "url"}` | House cameras (console layout): the Home chip by the clock, or `"camera"` as a `remote_buttons` target, opens the Home panel over any app (the camera live beside the devices) and closes it again; OK on the camera makes it full screen, where Left and Right change camera, or with `"ptz": true` (a camera that turns, e.g. Tapo C200/C210) the arrows turn it over ONVIF, and Channel up/down change camera. `url` is the camera's stream on the home network, e.g. Tapo: `rtsp://192.168.1.20:554/stream1` (`stream2` is the lighter one). The sign-in never goes in the theme: set it once with `am broadcast -n com.gathin.tvhome/.ThemeReceiver --es camera_auth user:password`. Nothing is fetched while the cameras are off |
| `tapo` | list of addresses | Tapo plugs and power strips on the home network, e.g. `["192.168.1.30"]`: each socket (each outlet of a strip such as the P304M) is a tile in the Home panel beside the camera; OK turns it on or off. Spoken to directly on the home network, not through TP-Link's servers. The Tapo account is typed once on the TV (Sign in to Tapo in the panel) and kept in the launcher's private storage. In the Tapo app, turn on Me → Third-Party Services → Third-Party Compatibility |
| `night_mode` | boolean | Console layout: from 10 pm to 6 am the picture behind the apps goes darker and warmer |
| `language` | string, e.g. `"ms"` | The launcher's own language, whatever the TV's: its words, and the days and months its clocks spell out. `"ms"` is Bahasa Melayu |
| `prayer_zone` | string | Malaysian prayer times from JAKIM's e-Solat for this zone (e.g. `"WLY01"` Kuala Lumpur, `"SGR01"` Petaling/Gombak): the next prayer by the clock (console layout), and when a prayer's time begins a full-screen announcement on Home, or a one-minute banner over any other app. The month's timetable is fetched from e-solat.gov.my; nothing is fetched without this key. The banner needs `appops set com.gathin.tvhome SYSTEM_ALERT_WINDOW allow` once over adb |
| `remote_buttons` | object, key name → package | Remote buttons that open an app from anywhere, e.g. `{"BUTTON_3": "com.google.android.youtube.tv"}`: the shortcut buttons the stock launcher handled. `"all_apps"` as the target opens the console layout's grid of every app. `"camera"` turns the house cameras on and off (see `cameras`). `"dim"` opens the dimmer: a panel over any app whose arrows make the screen darker or lighter (a layer over the picture, as a box cannot reach the TV's backlight), until 6 am. Needs the launcher's Home button helper on (`HOME_KEY_SERVICE=1` at install); to find a button's name, run `logcat -s TvHome.Keys` on the TV and press it. Mi Box S 2nd gen: YouTube `BUTTON_3`, Netflix `BUTTON_6`, Prime Video `BUTTON_7`, Apps `ALL_APPS` |
| `layout` | `"classic"` or `"console"` | `"console"`: one row of app tiles at the top (in `dock_apps` order, then A to Z), the focused tile grows and its colours fill the screen, its name large with Open and Options (hold OK: Move, Hide from Home, App info), All apps opens every app in a grid; the next prayer, network, dimmer, sleep timer and Settings sit as small chips by the clock, and the bottom shows the last apps opened and the name of the place behind Home. After two minutes without a key it shows the place picture full-screen with a large clock; any key brings the apps back. `columns`, `rows_below_dock` and module cards apply to the classic layout only |
| `dock_apps` | list of package names | The dock row, in order; missing apps are skipped. Once someone arranges the apps on the TV (hold OK, then Move), their order is used instead. A phone-only app named here (no TV entry, e.g. the phone Play Store some boxes ship) is shown too, with its icon; phone-only apps not named stay hidden |
| `hidden_apps` | list of package names | Never shown as tiles |
| `live_tv_package`, `live_tv_action` | string | The Live TV app and, if it has no leanback entry, the action to start it with |
| `source_panel_service`, `source_panel_action` | string | The TV's own source panel, for sets with no TvInputManager |
| `input_action` | string | Action sent with an HDMI/AV row's channel URI when nothing handles the standard `VIEW` (XGIMI: `com.xgimi.action.hdmiPlayer`) |
| `columns` | 1 to 8 | Tiles per row; tiles shrink to fit from 5 up |
| `rows_below_dock` | 0 to 3 | Grid rows left visible under the dock |
| `shamsi_date` | bool | Show the Solar Hijri date above the Gregorian one |
| `module_cards` | bool | Look for module cards and ask about them (`true`); `false` turns the feature off |
| `reduced_motion` | bool | Calmer motion for weak GPUs: stiff highlight spring, no tile overshoot, short fades, no entrance replay |
| `vpn_app` | string | App the network pill opens when a VPN is configured; also shows a red "VPN off" badge while no VPN is up |
| `show_home_settings_shortcut` | bool | The "Default home" tile, where the TV has a home picker |
| `show_network_pill` | bool | The Wi-Fi / Ethernet pill in the top bar; `false` hides it |
| `show_live_tv` | bool | The Live TV row in the Inputs menu; `false` leaves only the HDMI and AV inputs |
| `background_color` | `#RRGGBB` | Colour behind everything; black by default |
| `wallpaper` | bool | Show `wallpaper.jpg` from the theme folder (`true`), or ignore it (`false`) |
| `wallpaper_seconds` | 5 to 86400 | Seconds between pictures; when set, it wins over `wallpaper_minutes` |
| `wallpaper_minutes` | 0 to 1440 | Minutes between pictures when the theme has a `wallpapers/` folder; 0 changes only when Home starts. Default 30 |
| `cache_clean_days` | 0 to 90 | Days between clearing the TV's app caches, which the TV does itself (default 15); `0` turns it off. See [docs/cache-clean.md](../docs/cache-clean.md) |
| `places` | bool | Pictures of places to visit (Bing's daily images, no key), renewed weekly with last week's deleted, each named with its country and a few lines about it; pictures with people in them are skipped. On by default, and they replace the theme's own pictures. `false`: the theme's own pictures, and the launcher never goes online |

## Wallpapers

`wallpaper.jpg` is drawn full screen behind the launcher, centre-cropped. Keep it dark, 1920×1080 and
under about 300 KB: the text, the hero name and the dock band are designed for black, and a 1 GB TV
decodes the picture into memory on every Home start. Pictures larger than the screen are downsampled.

## Reduced motion

`"reduced_motion": true` keeps the look but calms the movement: the highlight spring is stiff instead
of bouncing, tiles zoom without overshoot, fades are shorter, and Home does not replay the tile
entrance when you come back to it. Use it on TVs whose GPU cannot keep up; a MediaTek MT5895 on
Android 10 is the known case. The default, `false`, keeps the normal motion.

```json
{ "reduced_motion": true }
```

## Adding a theme

Open a PR with a new folder here, a one-line row in the table above and a screenshot from a real TV
in the PR description. Keep the dock list generic (the big streaming apps) unless the theme is for a
specific TV, and say which TV you tried it on.
