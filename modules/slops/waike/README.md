# Waike

[简体中文](README.zh-CN.md)

Waike is a vertical desktop shell for [niri](https://github.com/YaLTeR/niri). Each monitor has its own sidebar and workspaces, with an optional wallpaper. Panels open next to the bar. The launcher, notification center, media controls and clocks are shared across monitors.

## Try it

From the **flakana repository root**, build Waike and render a preview with sample data. The preview runs without Wayland, D-Bus or a GPU.

```sh
nix build .#waike -o result-waike
export PATH="$PWD/result-waike/bin:$PATH"
examples="$PWD/result-waike/share/waike/examples"
waike --preview /tmp/waike.png -c "$examples/fjord.toml" --panel controls
waike --preview /tmp/sidebar.png -c "$examples/dawn.toml" --output eDP-1 \
  --panel settings --page bar --size 1280x800 --scale 1.25
```

`--size` sets the logical dimensions. The second preview is a 1600 × 1000 PNG. With wallpaper disabled the preview draws a landscape, while the live shell leaves your background alone.

Run `waike` in a niri terminal to start with defaults, or `waike -c "$examples/fjord.toml"` to try the [two-monitor layout](examples/fjord.toml). The [light layout](examples/dawn.toml) places the bar flush against the edge. Both examples select Chinese. Set `general.language` to `"en"` or `"auto"` for English or the session locale.

For autostart, install Waike on niri's `PATH` and merge the entries you want from [niri.kdl](examples/niri.kdl). It includes layer rules for the wallpaper and workspace map, and key bindings. Another bar can reserve space on the same edge.

### Home Manager

Import `flakana.homeModules.waike` if your flake input is named `flakana`. The module installs Waike and writes TOML when `settings` is nonempty. Configure autostart in niri separately.

```nix
programs.waike = {
  enable = true;
  settings = {
    theme.preset = "fjord";
    outputs.eDP-1.bar.side = "right";
    launcher.favorites = [ "firefox.desktop" ];
  };
};
```

The built-in locker uses Linux-PAM for the current user. If the system provides `/etc/pam.d/waike` or `/etc/pam.d/swaylock`, Home Manager needs no extra settings or locker package. The [NixOS niri module](https://github.com/NixOS/nixpkgs/blob/master/nixos/modules/programs/wayland/niri.nix) imports [the Wayland session defaults](https://github.com/NixOS/nixpkgs/blob/master/nixos/modules/programs/wayland/wayland-session.nix) which provide the swaylock service. Waike selects swaylock only when waike is absent. A failed authentication never switches policies. If both files are absent, Waike reports an error before requesting a lock.

### NixOS

For a dedicated PAM service, import [Waike's NixOS module](nixos.nix) in your **NixOS system configuration** and rebuild.

```nix
imports = [ flakana.nixosModules.waike ];
```

When imported directly, the NixOS option `programs.waike.enable` defaults to `true` and enables only the `waike` PAM service with the system's default authentication rules. This repository's `common-desktop` imports the module and defaults the option to `flakana.niri.enable`. The Home Manager option of the same name handles installation and user settings.

## Control the running shell

Run these from another terminal in the same session, or bind them in niri.

```sh
waike --toggle launcher
waike --toggle controls --output eDP-1
waike --toggle settings
waike --close
waike --reload
```

Without `--output`, `--toggle` follows niri's focused monitor, then the last bar you used, then the first available bar. Use `niri msg outputs` for connector names and `waike --help` for panel and preview page names.

**Settings → Services → Integrations** shows detected audio, backlight and network issues under each switch. Choose **System diagnostics** to check the running session. Expand a group for details, follow a row with an arrow to its setting, and use **Alt+←** to return. **Ctrl+C** copies the complete report, including collapsed groups, without personal paths or command arguments. Checks run on demand and never start configured programs or change services.

Run `waike --doctor` or `waike --doctor -c FILE` to check settings on disk and available dependencies, even before starting Waike. An invalid configuration fails the command. Unavailable services and skipped checks are reported without changing the exit code.

| Task | Shortcut or gesture |
| --- | --- |
| Open settings | Middle-click the star, right-click empty bar space or press **Ctrl+,** in a panel. The command above also works with every bar hidden. |
| Arrange the sidebar | In **Settings → Modules**, hover over a row to highlight the module on the selected display. Drag its name to reorder it or move it to another section, including empty sections and **Hidden**. You can also use **Move to** and the up and down arrows. Click the name or gear to open its settings. Keep at least one module visible. |
| Search and actions | Type in Home to find apps, windows across all monitors and actions. **Ctrl+Tab** cycles tabs and keeps the query. Prefix a query with `>` for custom shortcuts. |
| Preview a workspace | Hover over it in the bar. Click a window or workspace to switch focus. The map stays open until you move away. |
| Expand the map | Middle-click a workspace, click All workspaces or click a neighboring row in the preview. Once expanded, click an empty workspace to switch to it. |
| Calendar and clocks | Click the clock for the calendar or right-click for the countdown. Ctrl+Tab cycles through the five tabs. A dot marks a timer or stopwatch running in another tab. Home shows running clocks first, then the next alarm or a paused clock. Click the card to open its page or right-click for alarms. |
| Alarms | Add a time and optional label. Select weekdays to repeat, or leave them empty for a single alarm. Click an alarm to edit or delete it. Alarms follow local time and cannot wake the computer. On resume or startup, alarms up to ten minutes late ring, older ones show a missed alert. |
| World clock | Add a city by name or time zone. Each row shows the time there and how its date and time compare with yours. Hover for the time zone and UTC offset. Alarms and the city list are saved separately from GUI preferences under `$XDG_STATE_HOME/waike/` for each config path. |
| Setting a time | Drag an alarm or timer column vertically and release to let it coast. Press again to stop it. Scroll or click an adjacent number to step by one. Click the center to type two digits per column, advancing automatically. Use ↑/↓ to adjust, Tab or Shift+Tab to move between columns, Enter to confirm and Esc to undo the current column. |
| Stopwatch and timer | Record laps while the stopwatch runs. For countdowns, pick a preset or set a duration up to `99:59:59`. Both keep running with the panel closed and reset when Waike exits. |
| System tray | Click **+N** for the N apps hidden on this monitor. Run `waike --toggle tray` for all apps, with those already on the bar listed last. Set **Visible icons** to 0 to open the full list from the tray button. |
| Tray icon order | Right-click **+N** or the tray button, or open **Settings → Modules → System tray**. Drag **Priority** apps or use the arrows to reorder them. **Auto** apps fill spare slots in registration order. **Hide** keeps icons in the list only. |
| Tray menus | Right-click a tray icon or select an app in the tray list and press **→**. Use **↑/↓** to select, **→** to enter a submenu and **Enter** to activate an item. Checkboxes and radio buttons keep the menu open. Press **←** or **Esc** to go back one level or close the menu. |
| Manage notifications | Right-click the bell for Do Not Disturb. Open **Notification settings** at the bottom of the notification center for global options. Right-click a notification to mute its app or edit a rule. Hover to pause dismissal. |
| Browse the notification center | Click the count beside an app to expand its group. **×** dismisses one notification. **Clear group** appears below the expanded list. While reading older messages, click the new notification count in the header to jump to the top. |
| Control playback | In Quick settings, playback controls take the place of the input device when a player is available. Click the cover to open Media. On the bar, right-click the media icon to play or pause and scroll to change tracks. |
| Adjust volume | Scroll over the speaker on the bar to adjust volume. Middle-click to mute or unmute. |
| Change devices | Right-click the speaker or network icon on the bar, or click the device or network name in Quick settings. In Media, **Audio settings** opens Audio devices directly. Middle-click the network icon to copy the primary IPv4 address. |
| Change the wallpaper | In Quick settings, click the arrows, scroll over the wallpaper row or focus it and press **Left** or **Right**. Click the thumbnail or run `waike --toggle wallpaper` to open the grid and pick a wallpaper. |

The wallpaper grid follows this monitor’s playlist. The reset button restores only this monitor’s wallpaper. The old `waike --toggle appearance` command still opens the wallpaper grid.

In **Settings → Wallpaper**, select a monitor and click the large preview to browse wallpapers or enter an image path or solid color. Manage the playlist, rotation and transitions below the preview. **Settings → Appearance** applies the color scheme, corner radius, opacity, animations, fonts and icon theme to all monitors.

From Audio devices, the Network overview or Wallpaper, click the bottom-left arrow or press **Backspace** to return to Quick settings.

**Network** shows the primary connection and its local addresses first. Click an address row to copy it without the prefix length. Open a connection to see all addresses, gateways, DNS servers, default routes and adapter information. IPv4 and IPv6 can have separate default routes. The shield indicates an active tunnel. The bar tooltip hides IP addresses by default. Enable **Show IPv4 on hover** in the Status module or set `modules.network_address = true` to include the primary IPv4 address.

On Ethernet the Wi-Fi list starts collapsed. Expand it to see nearby networks, saved profiles and the hidden network form. Waike only requests a scan on explicit refresh. The switch controls Wi-Fi alone.

Hover over a bar icon to see its status. Linger a little longer to see available gestures. While you scroll, the tooltip shows only the status.

### On-screen displays

Waike shows one OSD at a time. Repeated adjustments update it in place and restart the timer. If you adjust brightness while the volume bar is visible, brightness replaces volume. The volume bar stays dismissed.

Under `[osd]`, `width` sets the fixed width of gauges. Text, toggles and choices fit their contents up to that limit. The panel resizes from the center when the message changes. Turning off animations makes the change immediate.

In **Settings → OSD → Appearance**, choose a gauge, toggle or choice example. Changing the gauge style or **Show value** switches the preview back to a gauge. Enter the duration in seconds with up to three decimal places. TOML still uses milliseconds, so 1.45 seconds corresponds to `duration_ms = 1450`.

The display shown below the preview is where the sample will appear. If the selected display is offline or its sidebar is disabled, the preview uses the display hosting Settings. **Preview** leaves device state unchanged. Use **Sources** to preview individual devices.

You can also set `gauge_style` under `[osd]`.

- `"value"` (default) shows a large number on the right, with the label and bar on the left.
- `"card"` puts the label and number above a continuous bar.
- `"capsule"` fits the icon, bar and number on one line and omits the label.

Turn off **Show value** (`percentage = false`) to hide the number and unit on all gauges, including custom ones. When muted, the bar turns gray and retains the volume or gain level.

#### Built-in sources

In **Sources**, click a row to toggle its OSD. Hover over the play icon beside the switch to see the sample and target display. Click the icon to preview an enabled source without changing the device. All the following `[osd]` switches default to on. Initial snapshots and reconnections are silent. Turning off an OSD leaves the corresponding device and controls available.

If an enabled source needs a service that is off, follow the link to its setting. The page also tells you when niri is disconnected, only one keyboard layout is configured or no keyboard backlight was detected. You can enable a source in advance and preview it with sample data.

| Source | Settings | When it appears |
| --- | --- | --- |
| Speaker and microphone | `speaker`, `microphone` | Volume, gain or mute changes |
| Default audio devices | `audio_output`, `audio_input` | PipeWire switches the default output or input, showing the new device name |
| Display and keyboard backlights | `brightness`, `keyboard_backlight` | Brightness changes, as a percentage of the device maximum |
| Touchpad | `touchpad` | The niri `toggle-touchpad` action |
| Do not disturb | `do_not_disturb` | Right-clicking the notification icon in the bar to toggle quiet mode |
| Keyboard layout | `keyboard_layout` | niri switches XKB layouts |
| Input method | `input_method` | The input method name in the Fcitx5 tray tooltip changes |

Audio sources require `services.audio`. Device names take precedence over levels during a switch. Display brightness feedback requires `services.brightness` and still works when the slider in Controls is hidden (`modules.show_light = false`). Input method changes require `services.tray` and the Fcitx5 tray icon. Icon-only updates are silent.

Waike hides or skips a built-in OSD when a panel on the target display already shows the change. For example, Controls shows microphone mute status, so adjusting the gain still brings up the level. Using a control directly also avoids duplicate feedback on a different display. Panels leave scripted OSDs visible. Do Not Disturb leaves all OSDs available.

Keyboard backlight monitoring is independent of display brightness. Waike watches Linux `/sys/class/leds/*:kbd_backlight/brightness` and the optional `brightness_hw_changed` attribute. Hardware hotkeys require driver notifications. Disabling this source or the OSD master switch stops the keyboard backlight monitor.

#### Show an OSD from a script

Open **Settings → OSD → Custom** and choose Text, Toggle, Choice or Gauge. The preview updates as you type. Use the arrow in the icon field to pick a built-in icon, or type a theme icon name. Pick a theme color or enter `#RRGGBB`. **More options** lets you set an update ID, duration and display for this call.

Click **Preview** or press **Enter** in a field to try the OSD on screen. Click the copy button beside the command or press **Ctrl+C** outside a text field to copy the complete shell command. Editing and copying still work when OSDs are disabled. Each type keeps its own draft until you close Settings. Drafts never change your configuration. For values beginning with `--`, use an equals sign, as in `--label=--help`.

`waike --osd` displays feedback without changing a device or adding a notification to history. By default it follows the `output` setting under `[osd]`. This can follow focus or pin the OSD to a monitor. If the pinned monitor is unavailable, Waike falls back to an available one.

```sh
waike --osd text --label "Copied" --icon copy --output DP-1
waike --osd toggle --label "Touchpad" --state on --icon touchpad --color secondary
waike --osd choice --label "Layout" --value "US" --icon keyboard --color '#73B3FF'
waike --osd gauge --label "Keyboard backlight" --value 75 --icon keyboard-light --color warm --id kbd
waike --osd gauge --label "Fan speed" --value 1800 --max 2400 --unit " RPM" --duration-ms 900
waike --osd gauge --label "Microphone" --value 35 --muted --icon mic-off --color secondary
```

For a gauge, `--value` takes a non-negative integer and `--max` takes a positive integer. Both accept up to 2147483647. The maximum defaults to 100 and the unit to `%`. Above the maximum, the bar stays full and the number shows the actual reading. The unit follows the number exactly as written. Include a leading space inside the quotes for separation or use `--unit ''` for no unit. Use `--muted` to show a muted device with its current reading.

`--icon NAME` looks for a built-in icon first, then searches the current icon theme. Built-in icons use the OSD tint. Theme icons keep their original colors. Waike shows `info` if you omit the icon or it cannot be found or loaded. Run `waike --help` for built-in names. File paths and inline SVG are unsupported.

`--color` defaults to `accent`. Named colors such as `secondary`, `warm` and `danger` follow the active palette. For a fixed color use `'#RRGGBB'`, including the quotes in your shell. The tint applies to built-in icons, toggle states, selected options, bars and numeric values. Titles and backgrounds keep their theme colors.

`--duration-ms` (300–5000 ms) and `--output DP-1` override the settings for one call. If that monitor is disconnected or disabled, the command fails and leaves the current OSD in place. By default the type and label identify the source. Reuse an explicit `--id` to update the same OSD even when the label changes.

Scripts can also call `ShowOsd` on the session bus with a kind, a label and a dictionary of options. This example assumes `WAYLAND_DISPLAY=wayland-0`.

```sh
busctl --user call org.waike.Shell.dwayland_0 /org/waike/Shell org.waike.Shell ShowOsd \
  'ssa{sv}' gauge 'Fan speed' 3 value u 1800 max u 2400 unit s ' RPM'
```

All kinds accept the strings `id`, `icon`, `color`, `output` and the unsigned integer `duration_ms`. A toggle requires a boolean `state`. A choice requires a string `value`. A gauge requires an unsigned integer `value` and accepts an unsigned integer `max`, a string `unit` and a boolean `muted`. The same numeric limits apply as on the command line.

### Workspace map

In the preview, icons show the window layout of neighboring workspaces. Hover over an icon, a gap between windows or an empty workspace to highlight the entire row. Click the row to expand the map, or move from the main row to a neighboring row and pause there.

The map expands next to the workspace group in the bar. Its rows and columns stay in the same place whichever workspace you open it from. Moving focus or loading a thumbnail leaves the click targets in place.

Hover over a workspace number in the expanded map to highlight its active window. **Collapse** previews the workspace you last clicked, including when you clicked one of its windows. If you only hovered, it returns to the original preview.

The map widens from 560 to 760 px as the busiest row grows from five to eight columns. Narrow screens limit the width. If a row still has too many columns to fit, use the arrows at its edges to turn the page. Scroll to reach more workspaces.

When tiled windows extend past the screen, a line under the row marks the visible range. An end curves up where the screen edge cuts through a window. The active workspace has a brighter line.

On supported versions of niri, Waike takes a snapshot when a window becomes visible in the map at preview size. It refreshes the snapshot once the window title or size stops changing. Video playback, focus changes and panning leave the snapshot unchanged. Snapshots stay in memory until the window leaves the map or the map closes. Small tiles and unavailable previews show app icons.

Window snapshots are on by default. To use app icons instead, turn off **Window snapshots** for a display in the Workspaces module or set `workspace_previews = false` under `[modules]`. Window titles remain available.

**Screen sharing.** A window blocked only from screencasts can still appear in a snapshot. On niri 26.12 or later, add the following rule from [niri.kdl](examples/niri.kdl) to hide the map, including its titles, in portal screencasts. Local previews, screenshots, the bar, workspace numbers and the OSD stay visible.

```kdl
layer-rule {
    match namespace="^waike-workspace-map$"
    block-out-from "screencast" kind="hide"
}
```

Keep `kind="hide"` to avoid blacking out the entire output. Viewers see the desktop behind the map. Use `"screen-capture"` instead of `"screencast"` to also cover direct Wayland capture tools and automatic screenshots.

### Searching in Home

Home opens with the search field focused. When the field is empty, click the time on the wallpaper card to open the calendar, or click CPU or RAM to see performance history. Typing replaces the cards with results. Clear the field to bring the cards back.

**Apps** lists installed applications. Right-click an app to pin or unpin it. Drag to reorder pins in **Settings → Favorites**. Pinned apps appear once at the top. Typing ranks matches across the entire list, with a star marking each favorite. Find custom shortcuts in Home and Actions, or type `>` in Apps to search just your shortcuts.

**Actions** lists custom shortcuts first, followed by desktop actions and panel links. Typing ranks matches across all three groups. In either Actions or Home, search for `volume` to open Audio devices, `wallpaper` to open the wallpaper grid, or `dnd` to toggle Do not disturb. Use **↑** and **↓** to select a row and **Enter** to activate it. A chevron opens a panel, a switch shows the current state, and a return arrow runs an action immediately. Search only matches existing entries and never executes the query as a command.

Run `waike --toggle tools` to open Actions directly. Set `menu_tab = "tools"` under `[modules]` to make it the default tab for the sidebar menu.

Type `firefox` to see one row for the app. Its subtitle shows which window **Enter** will focus. Type `github` or `firefox github` to pick a matching window directly. You can also add a workspace name, number or monitor name, as in `firefox DP-1`.

- For equally good matches, Home prefers windows other than the current one, then the local monitor, then the most recently used window. **Enter** closes the panel if only the current window matches. If the app has no windows, **Enter** launches it.
- Click the window count or press **Alt+↓** to expand a group. Use **↑** and **↓** to choose a window. **Alt+↑** or **Esc** collapses the group and returns to the app row with the query intact.
- **Shift+Enter** or a middle click requests a new instance of an identified app. **Apps** always launches, and **Windows** lists individual windows. **Ctrl+F** returns to the search field on the current tab.

### Performance

CPU usage takes two samples to calculate, so the first sample shows “—”. After six consecutive CPU and memory readings, Home shows trends where space permits. Each chart holds up to 20 readings, with the newest on the right.

Click the performance icon on the bar or CPU or RAM in Home to see up to 60 readings, individual logical CPU loads, memory and swap usage. The default five-second interval covers about five minutes. A warm-colored bar marks a logical CPU at 90% usage or higher.

The process list shows the three highest CPU users. Click **Memory** to rank by resident memory (RSS), or **CPU** to switch back. Both the graph and process percentages use the whole machine as 100%. Waike samples processes only while this panel is open. The first results appear after about a second, then refresh every `general.refresh_seconds`. Waike reads short process names and skips command-line arguments.

## Locking, idle and power

Run `waike --lock` to start a standalone foreground locker, even without the shell. It uses [ext-session-lock-v1](https://wayland.app/protocols/ext-session-lock-v1) on all outputs, including hidden bars and new monitors. `waike --lock --wait-ready` starts it in a separate process and exits successfully only after the compositor confirms the lock. Press Enter to submit each PAM response. Esc or Ctrl+U clears your input. Untouched input clears after 30 seconds.

Test unlocking before enabling sleep on a new PAM stack. Reloading or quitting the shell leaves the locker running. A crashed locker leaves niri locked. [The example binding](examples/niri.kdl) lets **Super+Alt+L** start a replacement while locked. You can also run `waike --lock` as the same user from a TTY with the original `XDG_RUNTIME_DIR` and `WAYLAND_DISPLAY`. The replacement still requires authentication.

Under **Settings → Services → Idle and sleep**, select a preset or choose **Custom** to set a duration to the second. Drag, scroll or type two digits per wheel. Presets apply immediately. Custom times apply when saved. The timeline groups simultaneous actions and shows the order they trigger. An empty lock or suspend command disables the corresponding timer. Select the warning to open the command setting.

Each timeout measures seconds since the last input, from 0 to 359999 (`99:59:59`). Zero disables that timer. [ext-idle-notify-v1](https://wayland.app/protocols/ext-idle-notify-v1) respects compositor idle inhibitors. Display-off and wake use niri IPC. Automatic suspend is off by default.

```toml
[idle]
lock_seconds = 300
off_seconds = 600
suspend_seconds = 0
lock_before_sleep = true
```

The top buttons in the session menu lock the screen, suspend or hibernate immediately. Selecting sign out, restart or power off replaces the list with a confirmation prompt. **Cancel** has focus by default. Press **Esc** to return to the list. The gear beside **Settings → Modules → Session** opens the session commands.

Waike checks logind for suspend, hibernate, restart and power-off support. The default `["logind"]` selects the corresponding system D-Bus method. Custom command arrays run directly. An empty array hides an action. Automatic suspend and guarded sleep skip actions that require interactive authorization so the lock screen cannot hide a polkit prompt.

With the shell running and a lock command configured, `loginctl lock-session` for this session requests a lock. Unlock always requires local authentication. With `lock_before_sleep` enabled, Waike cancels its own suspend or hibernate request if the locker has not confirmed the lock. For external sleep requests it holds a [logind delay inhibitor](https://systemd.io/INHIBITOR_LOCKS/) until confirmation, then renews it on resume. **External sleep can still proceed** when permission to delay is denied or logind's deadline expires. Waike retries a failed lock on resume.

Keep `commands.lock = ["waike", "--lock"]` for the built-in locker. A foreground `["swaylock"]` also supports readiness, with Waike supplying `--ready-fd`. Other launch commands can lock manually but cannot confirm guarded sleep. If you keep an external idle daemon, avoid duplicate handlers. To delegate everything, set all three timers to 0, `lock_before_sleep = false` and `commands.lock = []`. Make sure the other daemon locks before sleep.

## Configure Waike

The default file is `$XDG_CONFIG_HOME/waike/config.toml`, usually `~/.config/waike/config.toml`. Every key is optional. [config.example.toml](config.example.toml) lists defaults, ranges, notification rules and custom palettes.

```toml
[bar.modules]
start = ["launcher"]
center = ["workspaces"]
end = ["clock", "notifications", "status", "session"]

[outputs.eDP-1.bar]
side = "right"

[outputs.eDP-1.wallpaper]
source = "aurora"

[[launcher.shortcuts]]
name = "Terminal"
icon = "terminal"
command = ["foot"]
```

- **Monitors** inherit `bar`, `modules` and `wallpaper` values until you override them. Quote names containing dots, as in `[outputs."HDMI.1".bar]`. Set all three module lists together, with at least one module overall and no duplicates.
- **Tray apps** share one policy across monitors. Under `[modules]`, set `tray_apps = { priority = ["Fcitx5", "Chat"], hidden = ["Sync"] }`. Hover over an app name in tray settings to see its ID. Icons with the same app ID share a rule. For generic IDs like `chrome_status_icon_1`, Waike tries to identify the app by its executable name. Apps without a stable ID stay on Auto. Rules and priority order survive app restarts. Each monitor can set its own `tray_limit` and `tray_size`.
- **Commands** take one array entry per argument. Waike expands `~` and `~/` and passes other arguments literally. `[commands]` controls session actions. Set an action to `[]` to hide it. Waike ignores the retired `commands.terminal` and `commands.files` keys. To keep either shortcut, add it under `[[launcher.shortcuts]]` as shown above.
- **Notifications** use the first matching rule. `quiet` keeps a message in the center, `block` drops it and `priority` bypasses Do Not Disturb.
- **Banner position** defaults to `toast_position = "auto"` under `[notifications]`. Banners start in the upper corner opposite the bar. To avoid a panel, workspace map, bar tooltip or OSD, the stack looks for space farther down that edge, then on the other side. If neither side has room, it stays in its preferred corner. Hovering over a banner or holding down a button on it pauses repositioning. Choosing a specific corner disables automatic placement.
- **Reload** reads the path used at startup. Validate a file with `waike --check-config -c PATH`, then select **General → Configuration & saving → Reload** or run `waike --reload`. If pending changes cannot be saved or the TOML is invalid, the current settings and panels stay open. **Configuration & saving** shows the error until the next successful reload, which closes panels and retains notification IDs.

### Preview notifications and adjust app rules

In **Settings → Notifications**, the sample updates as you change the position, message preview or countdown bar. Choose **Preview on screen** to try a silent banner on the target display. It stays out of the notification center, yields space to real notifications and closes when you leave the page.

Under **Application rules**, search by name or desktop ID and press **Enter** to open the first matching rule. You can also right-click a message in the center or a banner to open its rule. Choose **Add rule** to pick a recent app or enter an ID. The first edit adds the rule at the top. Going back discards an untouched draft.

Clear the search and drag a row or focus it and press **Alt+↑/↓** to reorder rules. If earlier rules cover every match, Waike lists their row numbers. Muting an app silences its banners and sounds even for priority notifications.

### How long notifications stay available

Opening the notification center clears visible and queued app banners across displays. New notifications appear there as read. Closing the center does not replay them. Other panels leave banners and their timeouts alone. Hovering still pauses the individual banner.

Actions on ordinary notifications stay available in the notification center after the popup disappears, with no fixed time limit. Ordinary notices without actions move to history when the popup ends, or immediately if there is no popup. Archiving preserves unread status. `history_limit` applies only to history. Notices with `archive = false` disappear on expiry.

Waike keeps up to 64 active ordinary notifications per app and 256 overall. When a new arrival exceeds a limit, Waike expires the oldest read notification first, then the oldest unread one. Updates refresh a notification’s age. Waike skips hovered popups, expanded cards and cards with open menus. Explicit timeouts (including zero), critical, resident and transient notifications follow their own expiry rules.

### Where edits go

Waike treats TOML as read-only. The TOML configuration and saved JSON preferences must use UTF-8, with size limits of 4 MiB and 512 KiB respectively. Most edits apply immediately. **Ctrl+Z** and **Ctrl+Y** undo and redo changes.

In Settings, press **Ctrl+F** to browse by section. Type an English or Chinese label, a module name or a TOML key to rank results by relevance. Combine terms with spaces, as in `tray size`. Rows show current values. Per-display settings also show the display name and whether they follow defaults. Hover to see the TOML key, or search by key to see it inline.

Use **↑** and **↓** to select a result. Press **Enter** or click the row to open the setting. Press **Alt+←** or click the back arrow to retrace your steps. Returning to search restores your query and selection. Choosing a section clears this history. **Esc** closes Settings, dismissing an open menu, search or unfinished form first. The **×** button closes Settings directly.

Choose **Defaults** or a display on the **Sidebar**, **Modules** and **Wallpaper** pages. When space is tight, the display list moves into a dropdown. After you edit a default, the page title shows how many connected displays follow the changed settings. Hover over the count to see their names. Offline displays pick up the defaults they follow when they reconnect.

Hover over a setting name to see its TOML key and source. When a switch row lights up, click anywhere in the highlight to toggle it. You can also focus the row with **Tab** and press **Space** or **Enter**. Buttons such as **Restore** and **Preview** highlight separately and perform only their own action.

With a display selected, hover over a setting row to reveal a chain in place of its icon. Independent settings always show a broken chain. Click the chain, right-click the setting or press **Shift+F10** to choose **Follow defaults** or **Independent**. Open **… → Display profiles** to see independent settings grouped by display, jump to a setting or restore inheritance. The **…** menu also lets you set up an offline display. On the sidebar and module pages you can copy the layout or module settings to other connected displays.

Editing a display value makes it independent. Even if you set it back to the same value as the default, later edits to the default in Settings leave it alone. **Follow defaults** applies the current default immediately. **Restore** reinstates the display value or inheritance specified by the TOML file.

Local edits are saved under `$XDG_STATE_HOME/waike/` (normally `~/.local/state/waike/`). Each absolute config path has a separate `preferences-<id>.json`. Switching the target of a Home Manager symlink preserves this identity. On reload, a changed TOML value supersedes the local edit for that field. Other edits survive.

- **Local changes** groups global settings and defaults together, then lists each display with overrides, including offline displays. The current value appears on the right. The line below the setting name shows what resetting that row alone will do. Click the name to open the setting or a summary with a chevron to see the details. Single resets take effect immediately. When multiple groups appear, click a heading to open that group. **Ctrl+C** copies the TOML changes in the current view. A bulk reset shows its scope and item count before you confirm. Press **Esc** to cancel or **Ctrl+Z** to undo a confirmed reset.
- Merge copied changes by section. Copy the base and local file paths under **General → Configuration & saving**. **Full configuration** copies standalone TOML including active local and temporary changes. Both exports and the state file can contain command arguments. Keep secrets out of commands.
- Turning off `gui.remember` in Settings saves a snapshot. A small clock marks subsequent session-only edits. Open **General → Temporary changes** to compare previous and current values by display. Select a name to go to its setting. They survive reload unless the corresponding TOML value or inheritance changes. They expire when Waike exits. Turning auto-save back on saves the current settings, including session edits.
- An accent dot marks a slow save. A red dot means the change is active but could not be saved. Hover for details. **Retry** at the bottom writes the pending snapshot and leaves later session-only edits in memory.

## Desktop services

On each output the bar (`waike-bar`) normally sits on the Top layer and draws the workspace marker and expanded number strip. With layer-shell v2 or later, opening a panel raises that output’s bar to Overlay so you can switch panels over a fullscreen app. The bar returns to Top after the exit animation. Banners and OSDs alone leave it on Top.

The workspace map (`waike-workspace-map`) and bar tooltip (`waike-hint`) take turns on the Top layer. On the Overlay layer, `waike-overlay` stacks panels, notification banners and the OSD in that order, from bottom to top. Switching panels preserves existing banners and OSDs. The wallpaper uses `waike-wallpaper`.

The live shell needs Wayland layer-shell, EGL 1.5, OpenGL ES 3 and installed fonts. Check `NIRI_SOCKET` if workspaces are missing. Commands, notifications, the tray and MPRIS use the session bus. Waike leaves an existing notification server in charge and joins an existing tray watcher.

If the session bus starts late or restarts, the rail stays available and Waike retries the connection automatically. After a disconnect, Waike archives eligible notifications with their unread status intact. Actions from the old connection expire and transient notifications disappear.

Audio uses PipeWire and WirePlumber. Waike runs `pw-dump`, `wpctl` and `pw-play` without D-Bus access so a stalled broker cannot block them during startup or shutdown.

Brightness uses `brightnessctl` for internal backlights. The Network panel uses NetworkManager on the system bus. It supports disconnecting and reconnecting Ethernet, switching saved profiles, changing Ethernet autoconnect, and starting and stopping configured VPN and WireGuard connections. New Wi-Fi connections start as temporary profiles and are saved for the current user after successful activation. Use a dedicated NetworkManager tool for enterprise authentication, VPN credentials, static addresses and routes.

## Development

From the repository root, `nix build .#checks.x86_64-linux.waike -L` builds the release package, runs native tests, validates the examples and runs both integration scripts. Substitute `aarch64-linux` on ARM64.

```sh
nix develop .#waike
cd modules/slops/waike
mill nativeLink
mill test
mill test/integration/preview.scala
mill test/integration/smoke.scala
```

The [Mill scripts](https://mill-build.org/mill/scalalib/script.html) run on the JVM and exercise the Scala Native executable at `out/nativeLink.dest/waike`. Set `WAIKE_BIN` to test another build and `WAIKE_EXAMPLES` to the directory containing `config.example.toml` and `examples/`.

The smoke test starts headless Sway, nested niri, private D-Bus and PipeWire services and virtual input devices in a temporary home. Prefix its command with `WAIKE_ONLY_SETTINGS=1` or `WAIKE_ONLY_HARDWARE=1` to narrow a run. Use `WAIKE_ONLY_OSD=1` to check OSD settings, custom previews and command copying. Use `WAIKE_ONLY_OVERLAY=1` to check bar layer changes, banner placement, overlay lifetimes, input routing and IME focus. Use `WAIKE_ONLY_MAP=1` to test mixed-scale workspace maps, fullscreen panels and screencast privacy on nested niri. Use `WAIKE_ONLY_LOCK=1` for multi-output locking, recovery, PAM and logind. The test builds a temporary PAM module and uses a private bus with a fake login1 service. Set `WAIKE_CAPTURES=/tmp/waike-frames` to keep screenshots. `WAIKE_STRESS_CYCLES=100` runs a separate panel lifecycle check across two scales and reports descriptor counts, memory and idle CPU time.

For a UI change, start with [the component test](test/src/ExampleSuite.scala). A `Scene` retains focus and animation state by sibling key. [Session](src/shell/Session.scala) sends input to the model and drains worker events on the display loop. Keep Wayland and EGL work on that loop. For a new setting, follow its codec in `src/config/Fields.scala` through the editor in `src/shell/preferences` and the round-trip tests in `test/src/SettingsSuite.scala`.

After changing Maven dependencies, regenerate `mtf.lock.json` from the module directory with both commands.

```sh
mtf archive --fresh -- mill --no-daemon prepareOffline + bridgeFullClassPath + test.prepareOffline
mtf archive -- mill --no-daemon test/integration/preview.scala:runClasspath + test/integration/smoke.scala:runClasspath
```

Waike uses Scala Native, Cats Effect, [wayland4s](https://github.com/idkidknow/wayland4s) and Skia. The layout draws inspiration from [Suzuha](https://github.com/MystiaFin/suzuha) and [Caelestia](https://github.com/caelestia-dots/shell).
