# Waike · 外壳

[English](README.md)

Waike 是为 [niri](https://github.com/YaLTeR/niri) 开发的竖栏式桌面外壳。每块屏幕可以单独设置侧栏、工作区、应用坞和壁纸。面板从侧栏旁展开，启动器、通知中心、媒体控制和专注计时器在各屏幕间共享。

## 先看效果

在 **flakana 仓库根目录**构建并生成预览图。预览使用样例数据，无需启动 Wayland、D-Bus 或使用显卡。

```sh
nix build .#waike -o result-waike
export PATH="$PWD/result-waike/bin:$PATH"
examples="$PWD/result-waike/share/waike/examples"
waike --preview /tmp/waike.png -c "$examples/fjord.toml" --panel controls
waike --preview /tmp/sidebar.png -c "$examples/dawn.toml" --output eDP-1 \
  --panel settings --page bar --size 1280x800 --scale 1.25
```

`--size` 指定逻辑尺寸，第二张图实际为 1600 × 1000 像素。关闭壁纸时，预览会绘制山湖背景，实际运行时则保留原有壁纸。

在 niri 终端中运行 `waike` 即可用默认设置启动。也可以用 `waike -c "$examples/fjord.toml"` 试用[双屏布局](examples/fjord.toml)，或换成[浅色贴边布局](examples/dawn.toml)。两份示例都指定中文界面。若要跟随系统语言，将 `general.language` 设为 `"auto"`，设为 `"en"` 可切换到英文。

如需自启动，请确保 niri 能在 `PATH` 中找到 `waike`，再将 [niri.kdl](examples/niri.kdl) 中需要的自启动项、壁纸层规则和快捷键合并到现有配置。若同一侧已有其他栏，两者可能同时预留空间。

### Home Manager

假设 flake 输入名为 `flakana`，导入 `flakana.homeModules.waike` 即可使用下面的配置。模块会安装 Waike，并在 `settings` 非空时生成 TOML。自启动仍由 niri 配置。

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

## 控制运行中的 Waike

在同一会话的另一个终端执行以下命令，或将它们绑定到 niri 快捷键。

```sh
waike --toggle launcher
waike --toggle controls --output eDP-1
waike --toggle settings
waike --close
waike --reload
```

省略 `--output` 时，Waike 优先选择 niri 当前聚焦的屏幕，其次是最近操作过的侧栏，最后是第一条可用侧栏。用 `niri msg outputs` 查看连接器名称，用 `waike --help` 查看面板和预览页面名称。

| 操作 | 快捷键或手势 |
| --- | --- |
| 打开设置 | 中键点击星形按钮、右键点击侧栏空白处，或在面板中按 **Ctrl+,**。即使所有侧栏都已隐藏，仍可用上面的命令打开设置。 |
| 启动应用或切换窗口 | 在概览直接输入即可搜索。**Ctrl+Tab** 切换标签页。以 `>` 开头只搜索自定义快捷方式。窗口搜索覆盖所有屏幕。 |
| 使用应用坞 | 左键启动或轮换本屏窗口，中键打开新实例，右键筛选同一应用的窗口。 |
| 开始或暂停专注计时 | 右键点击时钟。 |
| 管理通知 | 右键点击铃铛切换勿扰。右键点击通知可静音应用或编辑规则。鼠标悬停时暂停弹窗倒计时。 |
| 切换设备 | 在快捷设置中点击设备或网络名称。按 **Backspace** 返回。点击刷新才会扫描附近的 Wi-Fi。 |
| 更换壁纸 | 用 `waike --toggle appearance` 打开外观面板，按方向键切换本屏壁纸。配色在所有屏幕间同步。 |

## 配置

默认文件是 `$XDG_CONFIG_HOME/waike/config.toml`，通常为 `~/.config/waike/config.toml`。所有字段均可省略。[config.example.toml](config.example.toml) 列出了默认值、取值范围、通知规则和自定义配色示例。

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

- **分屏布局**默认继承 `bar`、`modules` 和 `wallpaper`。只需为单屏填写独立选项。连接器名含点时加双引号，如 `[outputs."HDMI.1".bar]`。三个模块列表须一起填写，合计至少一个模块，不能重复。
- **命令**每个参数占一个数组元素。Waike 会展开 `~` 和 `~/`，其他参数原样传递。默认终端是 `termi`。空数组 `[]` 会隐藏对应入口。
- **通知**使用第一条匹配的规则。`quiet` 只送到通知中心，`block` 屏蔽消息，`priority` 可越过勿扰。历史条数只限制已过期的记录。
- **重载**只读取启动时选用的路径。修改后可先用 `waike --check-config -c PATH` 检查，再执行 `waike --reload`。重载失败会沿用上次有效的配置。成功时关闭面板并保留通知 ID。

### 图形界面的修改保存在哪里

Waike 只读 TOML。在设置中按 **Ctrl+F** 可以搜索中英文名称或 TOML 键。大部分修改即时生效，尚未提交的表单可按 **Esc** 放弃。**Ctrl+Z** 撤销，**Ctrl+Y** 重做。

本地更改保存在 `$XDG_STATE_HOME/waike/`，通常为 `~/.local/state/waike/`。每个配置文件的绝对路径对应一份 `preferences-<id>.json`。Home Manager 更换符号链接的目标后，仍使用同一份状态文件。重载时，TOML 中已改变的字段以新值为准，其余本地修改保留。

- 在**本地更改**页查看或还原覆盖项。按 **Ctrl+C** 复制差异，按分组合并到原文件。需要独立可用的 TOML 时，在**通用 → 完整配置**中复制。导出内容和状态文件都可能包含命令参数，请勿在参数中存放密钥。
- 关闭 `gui.remember` 后，后续修改仅在本次会话生效。在界面中关闭时会先保存当前快照，重新开启会保存当时的设置。
- 用 `gui.fixed = ["theme", "services.network"]` 锁定分组或字段。用 `gui.outputs.eDP-1 = ["bar.side"]` 只限制某个连接器的独立设置。继承的值仍随默认值变化。

## 桌面服务

实时桌面需要 Wayland layer-shell、EGL 1.5、OpenGL ES 3 和可用字体。工作区没有显示时，先检查 `NIRI_SOCKET`。进程控制、通知、托盘和 MPRIS 使用会话总线。已有通知服务时，Waike 不抢占服务名。已有托盘监听器时，Waike 会作为宿主加入。

音频依赖 PipeWire 和 WirePlumber。亮度通过 `brightnessctl` 控制内置背光。Wi-Fi 由 NetworkManager 通过系统总线管理。新连接先用临时配置，激活成功后才为当前用户保存。企业网络请先在 NetworkManager 中配置。

## 开发与验证

在仓库根目录运行 `nix build .#checks.x86_64-linux.waike -L`，即可构建发布包、运行原生测试、校验示例并执行两套集成测试。ARM64 平台将系统名换成 `aarch64-linux`。

```sh
nix develop .#waike
cd modules/slops/waike
mill nativeLink
mill test
mill test/integration/preview.scala
mill test/integration/smoke.scala
```

[Mill 单文件脚本](https://mill-build.org/mill/scalalib/script.html) 在 JVM 上运行，默认测试 Scala Native 生成的 `out/nativeLink.dest/waike`。用 `WAIKE_BIN` 指定其他构建产物，用 `WAIKE_EXAMPLES` 指定包含 `config.example.toml` 和 `examples/` 的目录。

冒烟测试在临时主目录下启动无头 Sway、嵌套 niri、私有 D-Bus、PipeWire 和虚拟输入设备。命令前加 `WAIKE_ONLY_SETTINGS=1` 或 `WAIKE_ONLY_HARDWARE=1` 可单独验证设置或硬件。用 `WAIKE_CAPTURES=/tmp/waike-frames` 保留截图。`WAIKE_STRESS_CYCLES=100` 会单独测试两种缩放下反复开关面板的行为，记录文件描述符数量、内存和空闲 CPU 时间。

修改界面时可参考[组件测试](test/src/ExampleSuite.scala)。`Scene` 通过同级节点的稳定键保留焦点和动画状态。[Session](src/shell/Session.scala) 在显示循环中处理输入和后台事件，Wayland 和 EGL 操作也应留在该循环。添加设置时，可从 `src/config/Fields.scala` 的编解码器查到 `src/shell/preferences` 中的编辑界面，再用 `test/src/SettingsSuite.scala` 验证导出和重新读取。

修改 Maven 依赖后，在模块目录依次运行以下两条命令，更新 `mtf.lock.json`。

```sh
mtf archive --fresh -- mill --no-daemon prepareOffline + bridgeFullClassPath + test.prepareOffline
mtf archive -- mill --no-daemon test/integration/preview.scala:runClasspath + test/integration/smoke.scala:runClasspath
```

Waike 使用 Scala Native、Cats Effect、[wayland4s](https://github.com/idkidknow/wayland4s) 和 Skia。布局参考了 [Suzuha](https://github.com/MystiaFin/suzuha) 和 [Caelestia](https://github.com/caelestia-dots/shell)。
