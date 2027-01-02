# Waike · 外壳

[English](README.md)

Waike 是为 [niri](https://github.com/YaLTeR/niri) 开发的竖栏式桌面外壳。每块屏幕可以单独设置侧栏、工作区和壁纸。面板从侧栏旁展开，启动器、通知中心、媒体控制和时钟工具在各屏幕间共享。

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

如需自启动，请确保 niri 能在 `PATH` 中找到 `waike`，再将 [niri.kdl](examples/niri.kdl) 中需要的自启动项、壁纸和工作区地图的图层规则、快捷键合并到现有配置。若同一侧已有其他栏，两者可能同时预留空间。

### Home Manager

假设 flake 输入名为 `flakana`，导入 `flakana.homeModules.waike` 即可使用下面的配置。模块会安装 Waike，并在 `settings` 非空时生成 TOML。自启动仍由 niri 配置。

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

内置锁屏通过 Linux-PAM 验证当前用户。只要系统已有 `/etc/pam.d/waike` 或 `/etc/pam.d/swaylock`，Home Manager 用户就无需添加设置或安装外部锁屏程序。[NixOS 的 niri 模块](https://github.com/NixOS/nixpkgs/blob/master/nixos/modules/programs/wayland/niri.nix) 引入的 [Wayland 会话默认配置](https://github.com/NixOS/nixpkgs/blob/master/nixos/modules/programs/wayland/wayland-session.nix) 会启用 swaylock 的 PAM 服务。只有 waike 服务不存在时才会选择 swaylock，认证失败不会切换策略。两份文件都缺失时，Waike 在申请锁屏前报错。

### NixOS

如需专用 PAM 服务，在 **NixOS 系统配置** 中导入 [Waike 的 NixOS 模块](nixos.nix) 并重建系统。

```nix
imports = [ flakana.nixosModules.waike ];
```

单独导入后，NixOS 选项 `programs.waike.enable` 默认为 `true`，只启用使用系统默认认证规则的 `waike` PAM 服务。本仓库的 `common-desktop` 已导入该模块，默认跟随 `flakana.niri.enable`。Home Manager 中的同名选项负责安装 Waike 和管理用户设置。

## 控制运行中的 Waike

在同一会话的另一个终端执行以下命令，或将它们绑定到 niri 快捷键。

```sh
waike --toggle launcher
waike --toggle controls --output eDP-1
waike --toggle settings
waike --close
waike --reload
```

`--toggle` 省略 `--output` 时，Waike 优先选择 niri 当前聚焦的屏幕，其次是最近操作过的侧栏，最后是第一条可用侧栏。用 `niri msg outputs` 查看连接器名称，用 `waike --help` 查看面板和预览页面名称。

在**设置 → 桌面服务 → 系统集成**中，音频、背光和网络开关下方会显示已发现的设备或服务问题。点击**系统诊断**检查当前会话。点击带箭头的条目可跳转到对应设置，按 **Alt+←** 返回。**Ctrl+C** 复制完整报告，包含折叠项，省略个人路径和命令参数。检查按需运行，不执行配置的命令，也不改变服务状态。

启动 Waike 前也可以运行 `waike --doctor` 或 `waike --doctor -c FILE` 检查磁盘上的配置和可用依赖。配置无效时命令返回错误。服务不可用和跳过的检查会列入报告，不影响退出码。

| 操作 | 快捷键或手势 |
| --- | --- |
| 打开设置 | 中键点击星形按钮、右键点击侧栏空白处，或在面板中按 **Ctrl+,**。即使所有侧栏都已隐藏，仍可用上面的命令打开设置。 |
| 排列侧栏 | 在**设置 → 模块**中，悬停可在所选屏幕上高亮对应模块。拖动名称可排序、跨区或移入「隐藏」，空区也能接收模块。也可用「移至」菜单和上下箭头。点击名称或齿轮打开模块设置。至少保留一个模块。 |
| 搜索与操作 | 在概览输入即可搜索应用、所有屏幕上的窗口和操作。**Ctrl+Tab** 切换标签页并保留搜索词。以 `>` 开头只搜索自定义快捷方式。 |
| 预览工作区 | 悬停在侧栏的工作区上。点击窗口或工作区即可切换，地图保持打开，移出后自动收起。 |
| 展开地图 | 中键点击工作区、点击「全部工作区」或点击预览中的相邻行。展开后点击空工作区即可切换过去。 |
| 日历与时钟 | 左键点击侧栏时钟打开日历，右键打开计时器。Ctrl+Tab 循环切换五个页面，页签下的小点表示仍在计时。概览卡片优先显示运行中的倒计时和秒表，其次是下个闹钟和已暂停的计时。点击卡片打开对应页面，右键打开闹钟。 |
| 闹钟 | 设置时间和可选名称。勾选星期可按周重复，留空只响一次。点击闹钟可编辑或删除。闹钟跟随本地时间，不能唤醒电脑。恢复或启动 Waike 时，迟到不超过 10 分钟的闹钟会补响，更早的只提示错过。 |
| 世界时钟 | 按城市或时区名添加。每行显示当地时间、相对日期和与本地的时差，悬停可查看时区与 UTC 偏移。闹钟和城市列表按配置文件路径单独保存在 `$XDG_STATE_HOME/waike/`，与 GUI 偏好设置分开。 |
| 设置时间 | 闹钟和计时器都可上下拖动数字，松手后按惯性滚动，再次按住可停下。用滚轮或点击相邻数字微调。点击中间的数字后可连续输入，每两位自动跳到下一栏。方向键上下微调，Tab 和 Shift+Tab 切换栏，Enter 确认，Esc 撤销当前栏的修改。 |
| 秒表与计时器 | 秒表运行中可以计次。倒计时可选预设或自行设置时长，最长 `99:59:59`。两者关闭面板后仍继续运行，退出 Waike 后重置。 |
| 系统托盘 | 点击 **+N** 查看这块屏幕上收起的 N 个应用。运行 `waike --toggle tray` 可查看全部应用，已在侧栏显示的排在后面。将「常驻图标上限」设为 0 后，点击托盘按钮即可查看全部应用。 |
| 常驻图标 | 右键点击 **+N** 或托盘按钮，或打开「设置 → 模块 → 系统托盘」。拖动「优先」应用调整顺序，也可用上下箭头。「自动」应用按注册顺序补齐空位。「收起」应用只在列表中显示。 |
| 托盘菜单 | 右键点击托盘图标，或在托盘列表选中应用后按 **→** 打开菜单。用 **↑/↓** 选择，**→** 进入子菜单，**Enter** 执行。勾选或切换单选项后菜单保持打开。**←** 或 **Esc** 逐级返回，直到关闭。 |
| 管理通知 | 右键点击铃铛切换勿扰。点击通知中心底部的「通知设置」可调整全局选项。右键点击通知可静音应用或编辑规则。鼠标悬停时暂停弹窗倒计时。 |
| 浏览通知中心 | 点击应用名旁的数字展开分组。**×** 只移除一条通知，展开后可在组底部「清除整组」。翻看旧消息时，点击标题栏的新通知数量回到顶部。 |
| 控制播放 | 快捷设置里，播放控件和输入设备共用一行。点击封面打开媒体面板。也可以右键点击侧栏媒体图标播放或暂停，滚轮切歌。 |
| 调节音量 | 在侧栏扬声器上滚动调节音量，中键点击切换静音。 |
| 切换设备 | 右键点击侧栏扬声器或网络图标，或在快捷设置中点击对应名称。媒体面板的「声音设置」可直接打开音频设备。中键点击侧栏网络图标可复制主连接的 IPv4 地址。 |
| 更换壁纸 | 在快捷设置里用箭头、滚轮或左右键切换本屏壁纸。点击缩略图或运行 `waike --toggle wallpaper` 打开网格，点击任意一张立即应用。 |

壁纸面板按本屏播放列表排列，右上角的还原按钮只还原本屏壁纸。旧命令 `waike --toggle appearance` 仍可打开壁纸面板。

在**设置 → 壁纸**中选择屏幕，点击大图就能浏览壁纸或输入图片路径、纯色值。预览图下方可管理播放列表、轮换方式和转场效果。**设置 → 外观**中的配色、圆角、不透明度、动效、字体和图标主题对所有屏幕生效。

在音频设备、网络概览或壁纸面板，点击左下角的返回箭头或按 **Backspace** 回到快捷设置。

**网络** 首先显示主连接及其本机地址。点击地址行可复制不带前缀长度的地址。点击连接名称可查看所有地址、网关、DNS、默认路由和网卡信息。IPv4 与 IPv6 的默认路由分开显示，VPN 图标只表示隧道已启用。侧栏悬停提示默认隐藏 IP，在状态模块中开启「悬停时显示 IPv4 地址」或设置 `modules.network_address = true` 即可显示。

有线连接下，Wi-Fi 列表默认折叠。展开可查看附近网络、已保存的配置和隐藏网络入口。只有点击刷新时 Waike 才会请求扫描。开关仅控制 Wi-Fi。

悬停在侧栏图标上可以查看当前状态。再停留片刻，有快捷手势的图标会在提示下方显示一行说明。滚轮操作时只保留状态。

### 屏显提示

Waike 同一时间只显示一条提示。连续调节音量时，音量条原位更新并重新计时。此时调节亮度，亮度条会取代音量条。亮度条消失后，音量条也不会再出现。

`[osd]` 中的 `width` 决定数值型提示的固定宽度。文字、开关和选项提示根据内容调整宽度，上限为 `width`。切换提示时，浮层以中心为轴平滑伸缩。关闭动效后，宽度会立即更新。

在 **设置 → 屏显提示 → 外观与位置** 切换数值、开关和选项示例。修改数值提示样式或「显示数值」时，预览会自动切回数值。停留时长以秒输入，最多三位小数。配置文件仍以毫秒记录，例如 `1.45 秒` 对应 `duration_ms = 1450`。

预览下方显示实际试播的屏幕。指定屏幕离线或关闭侧栏时，试播会回到打开设置的屏幕。点击「试播」不会改变设备状态。要查看某个设备的提示，可在「提示来源」里单独试播。

也可以在 `[osd]` 中用 `gauge_style` 设置数值提示样式。

- `"value"`（默认）为**数值优先**，右侧用大号数字显示当前值，左侧显示名称和进度条。
- `"card"` 为**卡片**，名称和数值并排，下一行是无刻度的进度条。
- `"capsule"` 为**单行胶囊**，只显示图标、进度条和数值。

关闭**显示数值**（`percentage = false`）会隐藏所有数值型提示的读数和单位，包括自定义提示。静音时进度条变灰并保留原来的音量或增益。

#### 内建来源

在**提示来源**页，点击整行即可开关对应的提示。鼠标悬停在开关左侧的播放图标上，可查看试播内容和目标屏幕。点击图标可试播已开启的来源，不会改变设备状态。下表中的 `[osd]` 选项默认开启。首次获取状态或重新连接时不会弹出提示。关闭提示不会禁用对应的设备或操作。

已开启的来源如果缺少所需服务，可从提示直接跳到对应设置。页面也会说明未连接 niri、仅配置了一种键盘布局或未发现键盘背光设备等情况。可以提前开启来源，随时用样例数据预览。

| 来源 | 配置项 | 触发条件 |
| --- | --- | --- |
| 扬声器与麦克风 | `speaker`、`microphone` | 音量、增益或静音状态变化 |
| 默认音频设备 | `audio_output`、`audio_input` | PipeWire 切换输出或输入设备，显示新设备名 |
| 屏幕与键盘背光 | `brightness`、`keyboard_backlight` | 各自的亮度变化，按设备最大亮度换算为百分比 |
| 触控板 | `touchpad` | niri 的 `toggle-touchpad` 操作 |
| 勿扰模式 | `do_not_disturb` | 右键点击侧栏通知图标切换勿扰 |
| 键盘布局 | `keyboard_layout` | niri 切换 XKB 布局 |
| 输入法 | `input_method` | Fcitx5 托盘提示中的输入法名称变化 |

音频来源依赖 `services.audio`。切换设备时优先显示设备名。屏幕亮度提示依赖 `services.brightness`，隐藏快捷设置中的亮度滑块（`modules.show_light = false`）不影响提示。输入法提示需要开启 `services.tray` 和 Fcitx5 托盘图标，只有图标变化时不会触发。

如果目标屏幕的面板已经显示某项变化，Waike 会收起或跳过对应的内建提示。例如，快捷设置里能看到麦克风是否静音，调节增益时仍会弹出读数。直接操作面板里的控件也不会在另一块屏幕重复提示。打开面板不影响脚本发送的提示，勿扰模式也不影响屏显。

键盘背光独立于屏幕亮度。Waike 监听 Linux 的 `/sys/class/leds/*:kbd_backlight/brightness` 和可选的 `brightness_hw_changed`。硬件快捷键需要驱动上报变化。关闭键盘背光提示或屏显总开关会停止这项监听。

#### 从脚本显示提示

在 **设置 → 屏显提示 → 自定义** 选择文字、开关、选项或数值，编辑时可实时查看效果。点图标栏的箭头选择内建图标，也可以输入主题图标名称。颜色可选主题色或输入 `#RRGGBB`。展开「更多选项」可指定更新 ID、时长和单次显示的目标屏幕。

点击「试播」或在输入框按 **Enter** 上屏预览。点击命令旁的复制按钮，或在输入框外按 **Ctrl+C**，即可复制完整的 shell 命令。关闭屏显总开关后仍能编辑、复制。各类型分别保留草稿，关闭设置页后丢弃，不写入配置。以 `--` 开头的参数值用等号连接，例如 `--label=--help`。

`waike --osd` 只显示提示，不会操作设备或写入通知历史。默认遵循 `[osd]` 的 `output` 设置，可跟随焦点或固定到指定屏幕。固定屏幕不可用时，Waike 会回退到当前可用屏幕。

```sh
waike --osd text --label "已复制" --icon copy --output DP-1
waike --osd toggle --label "触控板" --state on --icon touchpad --color secondary
waike --osd choice --label "输入法" --value "中文" --icon keyboard --color '#73B3FF'
waike --osd gauge --label "键盘背光" --value 75 --icon keyboard-light --color warm --id kbd
waike --osd gauge --label "风扇转速" --value 1800 --max 2400 --unit " RPM" --duration-ms 900
waike --osd gauge --label "麦克风" --value 35 --muted --icon mic-off --color secondary
```

`gauge` 的 `--value` 接受非负整数，`--max` 接受正整数，均不超过 2147483647。默认上限为 100，单位为 `%`。超过上限时进度条填满，读数保留实际值。单位直接接在数字后面，需要间隔时在引号内保留前导空格，用 `--unit ''` 隐藏单位。`--muted` 显示静音状态并保留读数。

`--icon NAME` 优先使用 Waike 内建图标，其次在当前图标主题中按名称查找。内建图标随提示配色，主题图标保留原色。省略图标、找不到图标或加载失败时显示 `info`。用 `waike --help` 查看内建名称。参数只接受名称，不接受文件路径或 SVG 内容。

`--color` 默认使用 `accent`。主题色会随配色方案变化，常用的还有 `secondary`、`warm` 和 `danger`。也可以用 `'#RRGGBB'` 指定固定色，在 shell 中请保留引号。颜色作用于内建图标、开关状态、当前选项、进度条和数值。标题和背景沿用主题配色。

`--duration-ms`（300–5000 毫秒）和 `--output DP-1` 只对这次调用生效。显式指定的屏幕未连接或未启用时，命令报错并保留当前提示。省略 `--id` 时，类型和标签共同标识来源。指定相同的 `--id` 可以在更改标签时原位更新。

脚本也可以通过会话 D-Bus 调用 `ShowOsd`，依次传入类型、标签和选项字典。下面的示例假设 `WAYLAND_DISPLAY=wayland-0`。

```sh
busctl --user call org.waike.Shell.dwayland_0 /org/waike/Shell org.waike.Shell ShowOsd \
  'ssa{sv}' gauge '风扇转速' 3 value u 1800 max u 2400 unit s ' RPM'
```

通用选项有字符串 `id`、`icon`、`color`、`output` 和无符号整数 `duration_ms`。`toggle` 需要布尔值 `state`，`choice` 需要字符串 `value`。`gauge` 需要无符号整数 `value`，还可传入无符号整数 `max`、字符串 `unit` 和布尔值 `muted`。数值范围与命令行相同。

### 工作区地图

预览时，上下两行用图标标出相邻工作区的窗口位置。鼠标移到图标、分格间隙或空工作区上，整行都会高亮。点击该行即可展开地图。从主行移到相邻行并稍作停留，也会自动展开。

地图在侧栏的工作区组旁展开，从任意工作区打开时行列位置都相同。切换焦点或载入快照时，窗口的点击位置保持不变。

展开地图后，将鼠标悬停在工作区编号上，该工作区的活动窗口会亮起边框。点击「收起」会预览最后点选的工作区。如果最后点击的是窗口，就预览它所在的工作区。只悬停浏览时，收起后仍预览原来的工作区。

整张地图的宽度取决于列数最多的工作区。从 5 列增加到 8 列时，地图从 560px 逐步增宽到 760px。窄屏上会按可用空间缩小。如果一行仍放不下所有列，可用两侧箭头翻页。用滚轮可以查看更多工作区。

平铺窗口超出屏幕时，行下方的细线标出当前可见的范围。屏幕边缘切过窗口时，对应的线端会微微上扬。当前工作区的线更亮。

在支持窗口捕获的 niri 上，Waike 为地图中可见且足够大的窗口各取一帧快照。窗口标题或尺寸变化后，Waike 会等变化停止再补抓一帧。播放视频、切换焦点或移动视口本身不会触发刷新。快照只保存在内存中，窗口移出地图或地图关闭后即释放。空间不足或无法捕获时显示应用图标。

窗口快照默认开启。可以在「工作区」模块里按屏幕关闭「窗口快照」，也可以在 `[modules]` 下设置 `workspace_previews = false`。关闭后地图改用应用图标，仍可查看窗口标题。

**共享屏幕时**，只对录屏遮蔽的窗口仍可能出现在快照里。在 niri 26.12 及以上版本中，加入 [niri.kdl](examples/niri.kdl) 中的以下规则，即可在通过 Portal 录屏时隐藏地图主体及窗口标题。本地预览和截图不受影响，录屏中仍能看到侧栏、工作区编号和 OSD。

```kdl
layer-rule {
    match namespace="^waike-workspace-map$"
    block-out-from "screencast" kind="hide"
}
```

请保留 `kind="hide"`，否则整块屏幕可能变黑。隐藏后，观众能看到地图下方的桌面。如需同时对直接使用 Wayland 捕获协议的工具和自动截图隐藏地图，可将 `"screencast"` 改成 `"screen-capture"`。

### 在概览中搜索

打开概览后，焦点就在搜索框。搜索框为空时，点击壁纸卡的时间可打开日历，点击 CPU 或 RAM 可查看性能历史。开始输入后，搜索结果会替换卡片，清空搜索框即可回到概览。

**应用** 页列出已安装的应用。右键点击任一应用即可固定或取消固定，在 **设置 → 常用应用** 中可以拖动调整顺序。常用应用只在列表顶部出现一次。输入搜索词后按匹配程度排序，星标表示已固定。自定义快捷方式可在概览和操作页搜索，也可以在应用页输入 `>` 单独查询。

**操作** 页按顺序列出自定义快捷方式、桌面操作和面板入口。输入后，三组结果一起按匹配程度排序。这里和概览都能搜「音量」打开音频设备，搜「壁纸」打开壁纸面板，或搜「勿扰」切换勿扰模式。用 **↑**、**↓** 选择，按 **Enter** 执行。右侧的箭头表示打开面板，开关显示当前状态，回车符表示直接执行。搜索框只匹配已有条目，不执行输入的命令。

使用 `waike --toggle tools` 可直接打开操作页。将 `[modules]` 下的 `menu_tab` 设为 `"tools"` 可让侧栏菜单默认打开此页。

输入 `firefox` 时，概览把同一应用的窗口合成一行。副标题显示 **Enter** 将切换到的窗口。输入 `github` 或 `firefox github` 可以直接选择标题匹配的窗口。也可以加上工作区名、编号或屏幕名，例如 `firefox DP-1`。

- 文本匹配程度相同时，先选当前窗口以外的窗口，优先本屏，再按最近使用顺序排列。只有当前窗口时，**Enter** 关闭面板。应用没有打开的窗口时，**Enter** 启动应用。
- 点击窗口数量或按 **Alt+↓** 展开，按 **↑**、**↓** 选择。**Alt+↑** 或 **Esc** 收起并返回应用行，查询保持不变。
- 按 **Shift+Enter** 或中键点击可请求新开已识别的应用。**应用** 页始终用于启动，**窗口** 页逐个列出窗口。**Ctrl+F** 返回当前页的搜索框。

### 系统性能

CPU 使用率需要两次采样才能算出，首次采样时显示「—」。连续取得 6 组 CPU 和内存读数后，概览会在空间足够时显示最近最多 20 组读数的趋势，最新的一组在右侧。

点击侧栏的性能图标或概览里的 CPU、RAM，可查看最多 60 组采样的历史记录、各逻辑核心的负载，以及内存和交换空间的使用情况。默认每 5 秒采样一次，图表最多覆盖约 5 分钟。暖色短柱表示该逻辑核心的使用率达到 90%。

进程表默认列出 CPU 占用最高的三个进程。点击「内存」可按常驻内存（RSS）排序，点击「CPU」切回。进程 CPU 占比和上方曲线都以整机为 100%。Waike 只在面板打开时读取进程统计，约一秒后显示首组结果，之后按 `general.refresh_seconds` 刷新。表中只显示进程短名称，不读取命令行参数。

## 锁屏、空闲与电源

`waike --lock` 在前台独立运行，无需先启动桌面外壳。它通过 [ext-session-lock-v1](https://wayland.app/protocols/ext-session-lock-v1) 锁住整个会话，覆盖隐藏侧栏的屏幕以及新接入的显示器。`waike --lock --wait-ready` 会启动独立进程，收到合成器确认锁定后才成功返回。每一步 PAM 验证都按回车提交。按 Esc 或 Ctrl+U 清空输入，停止输入 30 秒后也会自动清空。

首次使用新的 PAM 策略时，建议先手动测试解锁，再启用睡眠。重载或退出外壳不影响已运行的锁屏进程。锁屏进程异常退出时，niri 仍保持锁定。[示例快捷键](examples/niri.kdl) 允许在锁定状态下按 **Super+Alt+L** 重新启动锁屏。也可以切换到 TTY，以同一用户并使用原会话的 `XDG_RUNTIME_DIR` 和 `WAYLAND_DISPLAY` 运行 `waike --lock`。恢复后仍需认证。

在**设置 → 桌面服务 → 空闲与睡眠**选择常用时长，或用**自定义**滚轮精确到秒。可用鼠标拖动、滚动滚轮或输入两位数字。预设立即生效，自定义时间在保存后生效。时间线按触发顺序排列，同时触发的动作合并显示。锁屏或睡眠命令为空时，对应计时器不会启动，点击提示可跳到命令设置。

三个计时器都从最后一次活动开始计时，单位为秒，范围为 0 至 359999（`99:59:59`），设为 0 可单独关闭。[ext-idle-notify-v1](https://wayland.app/protocols/ext-idle-notify-v1) 会遵守合成器的空闲抑制请求。关屏与唤醒通过 niri IPC 完成。自动睡眠默认关闭。

```toml
[idle]
lock_seconds = 300
off_seconds = 600
suspend_seconds = 0
lock_before_sleep = true
```

会话菜单上方的锁屏、睡眠和休眠按钮可直接执行。选择注销、重启或关机后，下方列表会原地显示确认提示，默认选中**取消**。按 **Esc** 可返回列表。点击**设置 → 模块 → 会话**旁的齿轮可跳转到会话操作的命令设置。

Waike 向 logind 查询系统是否支持睡眠、休眠、重启和关机。默认的 `["logind"]` 表示调用对应的系统 D-Bus 方法。自定义命令按参数数组直接运行，设为 `[]` 可隐藏操作。自动睡眠和启用了睡眠前锁屏的操作会跳过需要交互授权的请求，避免锁屏遮住 polkit 对话框。

外壳运行且已配置锁屏命令时，当前会话的 `loginctl lock-session` 会触发锁屏。解锁始终需要本地认证。启用 `lock_before_sleep` 后，若未收到锁定确认，Waike 会取消自己发起的睡眠或休眠。对于合盖等外部触发的睡眠，Waike 持有 [logind 延迟抑制锁](https://systemd.io/INHIBITOR_LOCKS/)，确认锁定后释放，唤醒后重新申请。**延迟申请被拒绝或超过 logind 的时限时，系统仍可能进入睡眠**。若锁屏失败，Waike 会在唤醒后重试。

使用内置锁屏请保留 `commands.lock = ["waike", "--lock"]`。也可使用前台运行的 `["swaylock"]`，由 Waike 提供 `--ready-fd`。其他外部命令可手动锁屏，但无法向 Waike 确认睡眠前已经锁定。若继续使用其他空闲管理器，请避免重复处理同一事件。要完全交给其他程序，可将三个计时器设为 0，同时设置 `lock_before_sleep = false` 和 `commands.lock = []`，并确认接管程序已配置睡眠前锁屏。

## 配置

默认文件是 `$XDG_CONFIG_HOME/waike/config.toml`，通常为 `~/.config/waike/config.toml`。所有字段均可省略。[config.example.toml](config.example.toml) 列出了默认值、取值范围、通知规则和自定义配色示例。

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
name = "终端"
icon = "terminal"
command = ["foot"]
```

- **分屏布局**默认继承 `bar`、`modules` 和 `wallpaper`。只需为单屏填写独立选项。连接器名含点时加双引号，如 `[outputs."HDMI.1".bar]`。三个模块列表须一起填写，合计至少一个模块，不能重复。
- **托盘应用**的规则在所有屏幕间共享。可在 `[modules]` 下写入 `tray_apps = { priority = ["Fcitx5", "Chat"], hidden = ["Sync"] }`。悬停在设置里的应用名上查看标识，同一应用标识的多个图标共用规则。遇到 `chrome_status_icon_1` 这类通用标识时，Waike 会尝试用可执行文件名区分应用。没有稳定标识的应用保持自动。未运行的应用保留规则，重新启动后按原顺序排列。每块屏幕可单独设置 `tray_limit` 和 `tray_size`。
- **命令**每个参数占一个数组元素。Waike 会展开 `~` 和 `~/`，其他参数原样传递。`[commands]` 只配置会话操作，设为 `[]` 可隐藏对应入口。旧版的 `commands.terminal` 和 `commands.files` 已忽略。如需保留这些入口，可参照上例添加到 `[[launcher.shortcuts]]`。
- **通知**使用第一条匹配的规则。`quiet` 只送到通知中心，`block` 屏蔽消息，`priority` 可越过勿扰。
- **通知位置**默认为 `[notifications]` 下的 `toast_position = "auto"`。弹窗优先出现在侧栏对面的上角。遇到面板、工作区地图、侧栏提示或 OSD 时，整组弹窗会先沿同一边向下寻找空位，再尝试另一边。两边都放不下时保留原来的上角。鼠标悬停或按住弹窗时暂停避让。手动指定角落后关闭自动避让。
- **重新加载配置**只读取启动时选用的路径。修改后可先用 `waike --check-config -c PATH` 检查，再点击**通用 → 配置与保存 → 重新加载配置**或执行 `waike --reload`。若待保存的修改写入失败或 TOML 有误，当前配置和面板保持不变，**配置与保存**会显示原因。下次重载成功后提示消失，面板关闭，通知 ID 保留。

### 预览通知和调整应用规则

在**设置 → 通知**中调整位置、正文或消失进度条时，示例会同步更新。点**在屏幕上预览**可在目标屏幕上试发。试发不响铃，不进入通知中心，也不挤掉真实通知。切换页面会收起试发弹窗。

在**应用规则**里按名称或桌面 ID 搜索，按 **Enter** 打开第一条匹配的规则。也可以右键点击通知中心的消息或弹窗，直接进入对应的规则。点**添加规则**可从最近的应用中选择，或输入应用标识。新规则在首次修改时加到最前，直接返回会放弃尚未修改的草稿。

清空搜索后，拖动整行或选中规则后按 **Alt+↑/↓** 调整顺序。若前面的规则已覆盖全部匹配条件，页面会标出对应序号。应用静音会同时关闭该应用的弹窗和提示音，优先提醒也受影响。

### 通知能保留多久

打开通知中心时，Waike 会收起所有屏幕上已显示和排队的应用通知弹窗，新通知直接在通知中心显示为已读。关闭后不会补弹。其他面板不会暂停弹窗或推迟后续通知，鼠标悬停仍会暂停对应弹窗的倒计时。

普通通知有可用操作时，弹窗消失后仍可在通知中心打开或回复，没有固定的操作时限。没有操作的普通通知在弹窗结束后转入历史，无需弹窗时直接转入历史。归档保留未读状态。`history_limit` 只限制历史条数，`archive = false` 的通知过期后直接移除。

普通活跃通知每个应用最多 64 条，总共最多 256 条。超出上限时，优先让最早的已读通知过期，再考虑最早的未读通知。应用更新通知会刷新时间。淘汰时会跳过鼠标悬停的弹窗、已展开的通知和打开了菜单的通知。应用明确指定时限（包括 0）的通知，以及紧急、驻留和临时通知，沿用各自的过期规则。

### 图形界面的修改保存在哪里

Waike 只读 TOML。TOML 配置和本地偏好 JSON 都须使用 UTF-8 编码，大小上限分别为 4 MiB 和 512 KiB。大部分设置即时生效，**Ctrl+Z** 撤销，**Ctrl+Y** 重做。

按 **Ctrl+F** 打开设置目录。留空时按分类浏览，输入中英文名称、模块名或 TOML 键后按相关度排列。可以用空格组合关键词，例如「托盘 大小」。每行显示当前值，单屏设置还会标明屏幕和继承状态。悬停可查看 TOML 键，按键名搜索时也会直接显示在结果中。

用 **↑**、**↓** 选择，按 **Enter** 或点击整行跳到对应设置。按 **Alt+←** 或点返回箭头可逐级返回，回到搜索时可以接着选下一项。直接选择分类会清空返回记录。按 **Esc** 关闭设置，有菜单、搜索或未提交的表单时先取消当前操作。右上角的 **×** 直接关闭设置。

在**侧栏**、**模块**或**壁纸**页，选择**默认值**或某块屏幕。空间不足时，屏幕列表会收进下拉菜单。修改默认值后，标题下方会显示本次更改影响的已连接屏幕数量。悬停可查看屏幕名称。只有跟随该项默认值的屏幕才计入数量，离线屏幕重新连接后也会采用它们跟随的默认值。

在设置项名称上悬停可查看 TOML 键和配置来源。独立设置会显示断链图标。选择具体屏幕后，点击链条图标、右键点击设置项或按 **Shift+F10**，可以切换**跟随默认值**和**独立设置**。打开 **… → 屏幕配置**，可按屏幕查看独立项，点击条目跳到对应设置，或直接恢复跟随。**…** 菜单还可配置离线屏幕，在侧栏和模块页可将布局或模块设置复制到其他已连接屏幕。

直接修改单屏的值会使它独立。即使调回与默认值相同，以后在界面中修改默认值也不会影响它。**跟随默认值**立即采用当前默认值。**还原**按 TOML 恢复该屏幕的值或继承关系。

本地更改保存在 `$XDG_STATE_HOME/waike/`，通常为 `~/.local/state/waike/`。每个配置文件的绝对路径对应一份 `preferences-<id>.json`。Home Manager 更换符号链接的目标后，仍使用同一份状态文件。重载时，TOML 中已改变的字段以新值为准，其余本地修改保留。

- **本地更改**按全局与默认值、各屏幕分组，离线屏幕也会列出。每行右侧显示当前值，名称下方预览单独还原这一项的结果。点击名称跳到设置，点击带箭头的摘要展开明细。单项还原立即生效。若有多个分组，点击组名可进入详情。**Ctrl+C** 复制当前范围的 TOML 差异。批量还原会先显示范围和项数，按 **Esc** 可取消，确认后按一次 **Ctrl+Z** 即可撤销。
- 按分组合并复制的差异。在**通用 → 配置与保存**中可复制基础配置和本地更改文件的路径。**完整配置**可复制独立使用的 TOML，包含当前生效的本地和临时更改。导出内容和状态文件都可能包含命令参数，请勿在参数中存放密钥。
- 在界面中关闭 `gui.remember` 会保存此时的设置。之后的临时修改标有小钟，退出 Waike 后失效。点击**通用 → 临时更改**，可按屏幕对比原值和当前值，点击名称可跳转到对应设置。重载也会保留这些修改，除非对应的 TOML 值或继承关系发生变化。重新开启自动保存会保存当前设置，包括临时修改。
- 写入较慢时，相关设置旁会出现强调色圆点。红点表示更改已生效但保存失败。悬停可查看详情。点击底部的**重试**只会重新写入待保存的快照，后续临时修改仍留在本次会话。

## 桌面服务

每块屏幕的侧栏（`waike-bar`）平时在 Top 层，绘制工作区标记和展开后的编号条。在支持 layer-shell v2 及以上版本的合成器上，打开面板时该屏幕的侧栏会升到 Overlay 层，方便在全屏应用上切换面板。退出动画结束后侧栏回到 Top 层。单独显示通知或 OSD 不会提升侧栏。

工作区地图（`waike-workspace-map`）和侧栏悬停提示（`waike-hint`）互斥，都在 Top 层。Overlay 层的 `waike-overlay` 从下往上依次绘制面板、通知弹窗和 OSD。打开或切换面板会保留已显示的通知和 OSD。壁纸使用 `waike-wallpaper`。

实时桌面需要 Wayland layer-shell、EGL 1.5、OpenGL ES 3 和可用字体。工作区没有显示时，先检查 `NIRI_SOCKET`。进程控制、通知、托盘和 MPRIS 使用会话总线。已有通知服务时，Waike 不抢占服务名。已有托盘监听器时，Waike 会作为宿主加入。

会话总线启动较晚或中途重启时，侧栏仍可用，Waike 会自动重连。断开连接后，允许归档的通知转入历史并保留未读状态，旧通知的操作失效，临时通知消失。

音频依赖 PipeWire 和 WirePlumber。Waike 启动的 `pw-dump`、`wpctl` 和 `pw-play` 直接连接 PipeWire，跳过 D-Bus，避免总线无响应时卡住启动或退出。

亮度通过 `brightnessctl` 控制内置背光。网络面板通过系统总线使用 NetworkManager。可以切换已保存的有线配置、修改有线自动连接、断开和重连网卡，以及启停已配置的 VPN 和 WireGuard。新 Wi-Fi 连接先用临时配置，激活成功后才为当前用户保存。企业认证、VPN 凭据、静态地址和路由请用专门的 NetworkManager 工具配置。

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

冒烟测试在临时主目录下启动无头 Sway、嵌套 niri、私有 D-Bus、PipeWire 和虚拟输入设备。命令前加 `WAIKE_ONLY_SETTINGS=1` 或 `WAIKE_ONLY_HARDWARE=1` 可单独验证设置或硬件。用 `WAIKE_ONLY_OSD=1` 可验证屏显设置、自定义试播和命令复制。用 `WAIKE_ONLY_OVERLAY=1` 可验证侧栏升降层、通知避让、浮层生命周期、输入路由和输入法焦点。用 `WAIKE_ONLY_MAP=1` 可验证不同缩放下的工作区地图，以及嵌套 niri 中的全屏面板和录屏隐私。用 `WAIKE_ONLY_LOCK=1` 可单独验证多屏锁定、崩溃恢复、PAM 和 logind。测试会编译临时 PAM 模块，并在私有总线上模拟 login1。用 `WAIKE_CAPTURES=/tmp/waike-frames` 保留截图。`WAIKE_STRESS_CYCLES=100` 会单独测试两种缩放下反复开关面板的行为，记录文件描述符数量、内存和空闲 CPU 时间。

修改界面时可参考[组件测试](test/src/ExampleSuite.scala)。`Scene` 通过同级节点的稳定键保留焦点和动画状态。[Session](src/shell/Session.scala) 在显示循环中处理输入和后台事件，Wayland 和 EGL 操作也应留在该循环。添加设置时，可从 `src/config/Fields.scala` 的编解码器查到 `src/shell/preferences` 中的编辑界面，再用 `test/src/SettingsSuite.scala` 验证导出和重新读取。

修改 Maven 依赖后，在模块目录依次运行以下两条命令，更新 `mtf.lock.json`。

```sh
mtf archive --fresh -- mill --no-daemon prepareOffline + bridgeFullClassPath + test.prepareOffline
mtf archive -- mill --no-daemon test/integration/preview.scala:runClasspath + test/integration/smoke.scala:runClasspath
```

Waike 使用 Scala Native、Cats Effect、[wayland4s](https://github.com/idkidknow/wayland4s) 和 Skia。布局参考了 [Suzuha](https://github.com/MystiaFin/suzuha) 和 [Caelestia](https://github.com/caelestia-dots/shell)。
