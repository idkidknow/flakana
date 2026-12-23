# imgv

Linux Wayland 图片查看器。Scala Native 通过 wayland4s 创建无装饰窗口，用 EGL 和 OpenGL ES 2.0 绘制。Cairo 只负责菜单和时间轴的文字与图形。

在仓库根目录运行以下命令。参数可以是单个文件或目录，省略参数时浏览当前目录。

```sh
nix run .#imgv -- ~/Pictures
nix run .#imgv -- --layer ~/Pictures
nix build .#imgv
./result/bin/imgv /path/to/image.png
```

将包加入 Home Manager 的 `home.packages` 后，文件管理器的「打开方式」中可选择两个入口。默认图片应用保持不变。

| 入口 | 桌面文件 | 启动方式 |
| --- | --- | --- |
| imgv | `imgv.desktop` | 普通窗口 |
| imgv (Layer Shell) | `imgv-layer.desktop` | 使用 `--layer` 直接打开浮窗。合成器不支持 layer shell 时回退到普通窗口 |

## 操作

| 操作 | 效果 |
| --- | --- |
| ← / → | 按文件名顺序在同目录内循环切图，跳过无法解码的文件 |
| 滚轮 | 以指针为中心缩放 |
| 左键拖动 | 平移图片。松手后按释放时的速度滑行，逐渐减速，到达边界时停止。按下鼠标可立即停住 |
| 拖动滚动条 | 精确平移，松手即停 |
| 右键单击 | 打开菜单。可缩放、旋转、镜像、平移、调整亮度和对比度，切换背景、插值方式和动画速度 |
| 双击左键 | 切换普通窗口和 layer shell 浮窗 |
| F / 1 / R | 等比适应窗口、一个图像像素对应一个输出像素、顺时针旋转 90° |
| 空格 | 暂停或继续播放 |
| 逗号 / 句号 | 暂停并切到上一帧或下一帧 |
| Home / End | 暂停并跳到首帧或末帧 |
| Esc | 退出 |

动图播放时把指针移到窗口底部可显示时间轴，暂停时保持显示。单击或拖动进度条可选帧。菜单里的调整只影响当前查看会话，不会写入原图。

### Layer shell

合成器需支持 `zwlr_layer_shell_v1`。浮窗以外的透明区域允许点击下方应用。再次切回浮窗时保留上次的大小和位置。

- 图片完全放得下时，左键直接拖动浮窗。只要宽或高超出窗口，左键就只平移图片，到达边界后浮窗仍保持原位。此时需按住 Super 才能拖动浮窗。
- Super 加左键直接移动浮窗。如果合成器截获了这个组合键，应用收不到对应的鼠标事件。
- 从窗口内任意位置按住右键拖动，离按下位置最近的角跟随指针，对角保持固定。右键单击仍然打开菜单。

## 格式与构建

ImageMagick 7 的 MagickWand 负责 JPEG、PNG、GIF、WebP、BMP、TIFF、AVIF、HEIC、JPEG XL、JPEG 2000、SVG、ICO 等格式，实际可用格式取决于解码库的构建选项。APNG 通过 Nixpkgs 启用动画扩展的 libpng 解码。动图会在内存中保留合成后的 RGBA 帧，长动画或大分辨率动图可能占用较多内存。

原生库声明集中在 `src/bindings/`。libpng 通过 `longjmp` 报错，`resources/scala-native/apng.c` 仅包装需要本地 `setjmp` 保护的调用。帧信息读取、内存管理和合成在 `src/Apng.scala` 中完成。

从仓库根目录进入开发环境后使用 Mill。测试无需 Wayland 会话。

```sh
nix develop .#imgv
cd modules/slops/imgv
mill nativeLink
mill test
./out/nativeLink.dest/imgv ~/Pictures
```

修改 Maven 依赖后，在本目录执行 `mtf archive --fresh -- mill --no-daemon prepareOffline + bridgeFullClassPath` 更新 `mtf.lock.json`，再回到仓库根目录执行 `nix build .#imgv`。
