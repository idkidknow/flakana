# Waike

[简体中文](README.zh-CN.md)

Waike is a vertical desktop shell for [niri](https://github.com/YaLTeR/niri). Each monitor has its own sidebar and workspaces, with an optional dock and wallpaper. Panels open next to the bar. The launcher, notification center, media controls and focus timer are shared across monitors.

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

For autostart, install Waike on niri's `PATH` and merge the entries you want from [niri.kdl](examples/niri.kdl). It includes a wallpaper layer rule and key bindings. Another bar can reserve space on the same edge.

### Home Manager

Import `flakana.homeModules.waike` if your flake input is named `flakana`. The module installs Waike and writes TOML when `settings` is nonempty. Configure autostart in niri separately.

```nix
programs.waike = {
  enable = true;
  settings = {
    theme.preset = "fjord";
    outputs.eDP-1.bar.side = "right";
    commands.terminal = [ "foot" ];
  };
};
```

## Control the running shell

Run these from another terminal in the same session, or bind them in niri.

```sh
waike --toggle launcher
waike --toggle controls --output eDP-1
waike --toggle settings
waike --close
waike --reload
```

Without `--output`, Waike follows niri's focused monitor, then the last bar you used, then the first available bar. Use `niri msg outputs` for connector names and `waike --help` for panel and preview page names.

| Task | Shortcut or gesture |
| --- | --- |
| Open settings | Middle-click the star, right-click empty bar space or press **Ctrl+,** in a panel. The command above also works with every bar hidden. |
| Launch or switch | Type in Home to search. **Ctrl+Tab** cycles tabs. Prefix a query with `>` for custom shortcuts. Window search spans all monitors. |
| Use the dock | Click to launch or cycle through local windows, middle-click for a new instance, right-click for matching windows. |
| Start or pause the focus timer | Right-click the clock. |
| Manage notifications | Right-click the bell for Do Not Disturb. Right-click a notification to mute its app or edit a rule. Hover to pause dismissal. |
| Change devices | Click the device or network name in Controls. **Backspace** returns to Controls. Scanning for Wi-Fi requires an explicit refresh. |
| Change the wallpaper | Open `waike --toggle appearance` and use the arrow keys. Wallpaper changes apply to one monitor, palette changes to all. |

## Configure Waike

The default file is `$XDG_CONFIG_HOME/waike/config.toml`, usually `~/.config/waike/config.toml`. Every key is optional. [config.example.toml](config.example.toml) lists defaults, ranges, notification rules and custom palettes.

```toml
[bar.modules]
start = ["launcher", "workspaces"]
center = ["dock"]
end = ["clock", "notifications", "status", "session"]

[outputs.eDP-1.bar]
side = "right"

[outputs.eDP-1.wallpaper]
source = "aurora"

[commands]
terminal = ["foot"]
```

- **Monitors** inherit `bar`, `modules` and `wallpaper` values until you override them. Quote names containing dots, as in `[outputs."HDMI.1".bar]`. Set all three module lists together, with at least one module overall and no duplicates.
- **Commands** take one array entry per argument. Waike expands `~` and `~/` and passes other arguments literally. The default terminal is `termi`. Use `[]` to hide an action.
- **Notifications** use the first matching rule. `quiet` keeps a message in the center, `block` drops it and `priority` bypasses Do Not Disturb. The history limit applies to expired entries.
- **Reload** reads the path used at startup. Validate a file with `waike --check-config -c PATH` before running `waike --reload`. A failed reload keeps the last working configuration. A successful one closes panels and retains notification IDs.

### Where edits go

Waike treats TOML as read-only. In Settings, **Ctrl+F** finds labels or TOML keys. Most edits apply immediately. **Esc** discards an unfinished form. **Ctrl+Z** and **Ctrl+Y** undo and redo changes.

Local edits are saved under `$XDG_STATE_HOME/waike/` (normally `~/.local/state/waike/`). Each absolute config path has a separate `preferences-<id>.json`. Switching the target of a Home Manager symlink preserves this identity. On reload, a changed TOML value supersedes the local edit for that field. Other edits survive.

- **Local changes** shows overrides and lets you reset them. **Ctrl+C** copies a TOML fragment to merge by section. **General → Full configuration** copies a standalone file. Both exports and the state file can contain command arguments. Keep secrets out of commands.
- Turn off `gui.remember` for session-only edits. Turning it off in the UI saves the current snapshot first. Turn it back on to persist the current settings.
- Lock fields or groups with `gui.fixed = ["theme", "services.network"]`. Use `gui.outputs.eDP-1 = ["bar.side"]` to restrict local overrides on one connector. Inherited values still follow their defaults.

## Desktop services

The live shell needs Wayland layer-shell, EGL 1.5, OpenGL ES 3 and installed fonts. Check `NIRI_SOCKET` if workspaces are missing. Commands, notifications, the tray and MPRIS use the session bus. Waike leaves an existing notification server in charge and joins an existing tray watcher.

Audio uses PipeWire and WirePlumber. Brightness uses `brightnessctl` for internal backlights. NetworkManager controls Wi-Fi over the system bus. New connections start as temporary profiles and are saved for the current user after successful activation. Configure enterprise networks in NetworkManager first.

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

The smoke test starts headless Sway, nested niri, private D-Bus and PipeWire services and virtual input devices in a temporary home. Prefix its command with `WAIKE_ONLY_SETTINGS=1` or `WAIKE_ONLY_HARDWARE=1` to narrow a run. Set `WAIKE_CAPTURES=/tmp/waike-frames` to keep screenshots. `WAIKE_STRESS_CYCLES=100` runs a separate panel lifecycle check across two scales and reports descriptor counts, memory and idle CPU time.

For a UI change, start with [the component test](test/src/ExampleSuite.scala). A `Scene` retains focus and animation state by sibling key. [Session](src/shell/Session.scala) sends input to the model and drains worker events on the display loop. Keep Wayland and EGL work on that loop. For a new setting, follow its codec in `src/config/Fields.scala` through the editor in `src/shell/preferences` and the round-trip tests in `test/src/SettingsSuite.scala`.

After changing Maven dependencies, regenerate `mtf.lock.json` from the module directory with both commands.

```sh
mtf archive --fresh -- mill --no-daemon prepareOffline + bridgeFullClassPath + test.prepareOffline
mtf archive -- mill --no-daemon test/integration/preview.scala:runClasspath + test/integration/smoke.scala:runClasspath
```

Waike uses Scala Native, Cats Effect, [wayland4s](https://github.com/idkidknow/wayland4s) and Skia. The layout draws inspiration from [Suzuha](https://github.com/MystiaFin/suzuha) and [Caelestia](https://github.com/caelestia-dots/shell).
