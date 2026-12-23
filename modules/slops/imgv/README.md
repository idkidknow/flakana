# imgv

Wayland 图片查看器，支持普通窗口和 Layer Shell 浮窗。

在仓库根目录运行 `nix run .#imgv` 打开空窗口，右键选择「Open…」。也可以传入图片或目录，`.` 表示当前目录。

```sh
nix run .#imgv -- ~/Pictures
nix run .#imgv -- --layer ~/Pictures
```

带图片或目录启动时，窗口按首张图片的比例打开，优先让一个图像像素对应一个屏幕像素。过小或过大的图片等比缩放，切图时窗口大小保持不变。平铺布局下，窗口尺寸由合成器决定。

## 操作

| 操作 | 效果 |
| --- | --- |
| 右键单击 | 打开菜单，调整画面、背景和播放速度 |
| O / I / S | 打开文件 / 查看详情 / 打开设置 |
| Ctrl+C 或「Copy image」 | 复制当前帧 |
| ← / → | 按文件名在同目录内循环切图 |
| 滚轮 | 以指针为中心缩放 |
| 左键拖动 / 拖动滚动条 | 惯性平移 / 精确平移 |
| 双击左键 | 切换普通窗口和浮窗 |
| F / 1 / R | 适应窗口 / 原始像素大小 / 顺时针旋转 90° |
| 空格 | 暂停或继续播放 |
| 逗号 / 句号 | 暂停并切到上一帧 / 下一帧 |
| Home / End | 暂停并跳到首帧 / 末帧 |
| Esc | 关闭对话框或退出查看器 |

- 在文件选择器中直接输入可筛选文件。Ctrl+L 输入路径，Ctrl+H 切换隐藏文件。筛选词为空时，退格返回上级目录。
- 切图时顶部短暂显示文件名。指针移到顶部可再次查看，移到底部可拖动动图时间轴。
- 「Details」显示路径、大小、尺寸、格式、动画信息和可用的 EXIF 字段。单击字段可复制完整值。
- 画面调整只在当前会话生效。复制得到全分辨率 PNG，保留透明度、旋转、镜像、亮度和对比度。缩放、平移和背景不影响结果。

## 浮窗

`--layer` 需要合成器支持 `zwlr_layer_shell_v1`，否则回退到普通窗口。

- 图片完整可见时，左键拖动浮窗。图片超出窗口时，左键平移图片，Super + 左键移动浮窗。右键拖动可调整最近的角。
- 右键选择「Move to display」可移到目标屏幕中央。合成器提供 `xdg-output` 布局和跨屏指针坐标时，也可拖到目标屏幕后松手。
- 打开面板后仍可拖动和缩放图片，动图继续播放。拖动标题栏可单独移动面板，键盘输入由面板接收。

## 设置与默认应用

「Settings」分别设置两种窗口的外观。「Save」立即应用并写入 `$XDG_CONFIG_HOME/imgv/config.ini`。配置目录默认为 `~/.config`，手动编辑后重启生效。

`[viewer]` 下的 `filename=true` 控制文件名提示。外观参数按窗口类型分组，尺寸单位为逻辑像素。

| 参数 | 取值 | `[window]` 默认值 | `[layer]` 默认值 |
| --- | --- | --- | --- |
| `border` 描边宽度 | 0–12 | 0 | 1 |
| `color` 描边颜色 | `#RRGGBB` | `#59606c` | `#59606c` |
| `shadow` 阴影范围 | 0–48 | 0 | 20 |
| `opacity` 阴影不透明度（%） | 0–100 | 40 | 40 |

安装桌面入口后，在「Default image viewer」选择「Window」或「Layer shell」。「Set as default」立即更新 `$XDG_CONFIG_HOME/mimeapps.list` 中桌面入口声明的图片类型，保留其他应用的后备顺序。「Cancel」不会撤销此操作。imgv 拒绝覆盖符号链接和只读文件。

## 构建与开发

在仓库根目录运行 `nix build .#imgv`。支持的格式取决于 ImageMagick 7 和 libpng 的构建选项。复制功能依赖 Nix 包自带的 wl-clipboard。动图的所有帧常驻内存。

```sh
nix develop .#imgv
cd modules/slops/imgv
mill nativeLink
mill test
```

测试无需 Wayland 会话。原生绑定放在 `src/bindings/`，C 仅用于包装 libpng 的 `setjmp` / `longjmp` 调用。

修改 Maven 依赖后，在本目录运行 `mtf archive --fresh -- mill --no-daemon prepareOffline + bridgeFullClassPath` 更新 `mtf.lock.json`。
