package waike.shell.preferences

import java.nio.file.Path
import waike.config.*
import waike.graphics.*
import waike.shell.{Icons, WallpaperTransition}
import waike.shell.preferences.Edit.*
import waike.ui.{Insets, View}
import waike.ui.View.*

private[preferences] final class PlaylistPage(form: Form) {
  import form.*

  private val bar = prefs.bar(output)
  private val list = bar.wallpaperPlaylist
  private val items = list.items
  private val current = state.wallpaper(output)
  private val locked = display.wallpaperPlaylist.locked(prefs)
  private val fixedImage = display.wallpaper.locked(prefs)
  private val pool = bar.wallpaperTransitions
  private val sectionGap = if (short) 8f else 12f
  private def name(b: Background) = Catalog.background(b, words)
  private def count(n: Int) = words(if (n == 1) "1 item" else s"$n items", s"$n 项")
  private def photo(source: Background, h: Float, radius: Float = 10): View[Nothing] =
    paint(0, h) { (c, r, _) =>
      c.saved {
        c.roundClip(r, radius)
        preview.photo(c, r, source, bar.side)
      }
    }.height(h)

  private def primary(id: String, caption: String, event: Edit): View[Edit] =
    widgets
      .button(id, event, p.accent, 12)(label(caption, body, p.ink, Align.Center).pad(12, 0))
      .height(38)

  def wallpapers: View[Edit] = {
    val choices = prefs.settings.backgrounds(output)
    val columns = if (tiny) 1 else if (width > 530 && choices.size > 6) 3 else 2
    val cell = (width - (columns - 1) * 12) / columns
    val h = (cell * .55f).min(165).max(88)
    val rows = preview.wallpaperRows(output, choices, current, columns, h)(PickWallpaper.apply)
    scopedPage(
      column(12)(
        (rows :+ link(
          "custom-source",
          Icons.edit,
          words("Enter a path or color", "输入路径或颜色"),
          Input(InputTarget.Source),
        ).enabled(!display.wallpaper.locked(prefs)))*
      )
    )
  }

  private def player: View[Edit] = {
    val h = if (short) 116f else (width * .31f).max(128).min(178)
    val index = items.indexOf(current)
    val playing = bar.wallpaperPlaying
    val plate = Color.Black.opacity(.38f)
    val backdrop = paint(0, h) { (c, r, s) =>
      c.saved {
        c.roundClip(r, widgets.radius)
        preview.photo(c, r, current, bar.side, -10)
        c.gradient(
          Point(r.x, if (tiny) r.y else r.y + r.h * .22f),
          Point(r.x, r.bottom),
          if (tiny) Color.Black.opacity(.37f) else Color.Transparent,
          Color.Black.opacity(.78f),
        ) {
          c.rect(r, Color.White)
        }
        val badge = Rect(r.right - 42, r.y + 12, 30, 30)
        c.rect(badge, Color.Black.opacity(.46f), 15)
        c.icon(if (fixedImage) Icons.lock else Icons.apps, badge.center(16, 16), Color.White)
        c.rect(r.inset(1), Color.White.opacity(s.hover * .5f), widgets.radius, 1.7f)
        if (s.focusVisible) c.rect(r.inset(2), p.accent, widgets.radius, 2)
      }
    }.keyed("browse-wallpapers")
      .onClick(BrowseWallpapers)
      .tip(words("Browse wallpapers", "浏览壁纸"), impactTip(display.wallpaper))
      .readOnly(fixedImage)
    def step(previous: Boolean) = symbol(
      if (previous) "wallpaper-prev" else "wallpaper-next",
      if (previous) Icons.previous else Icons.next,
      Step(if (previous) -1 else 1),
      if (previous) words("Previous", "上一张") else words("Next", "下一张"),
      34,
      Color.White,
      plate,
    ).enabled(state.canStepWallpaper(output))
    val play = symbol(
      "edit-wallpaper.playing",
      if (playing) Icons.pause else Icons.play,
      PlayPause,
      if (playing) words("Pause", "暂停") else words("Play", "播放"),
      40,
      Color.Black,
      Color.White,
    ).enabled(!display.wallpaperPlaying.locked(prefs))
    val status =
      if (items.isEmpty && playing) words("Autoplay on", "已开启自动播放")
      else if (index >= 0) s"${index + 1} / ${items.size}"
      else count(items.size)
    val detail =
      if (narrow && !prefs.settings.gui.remember) status + words(" · Session only", " · 仅本次")
      else status
    val caption = column(1)(
      label(detail, small, Color.White.opacity(.8f)),
      label(name(current), Font(16, 650), Color.White, keepEnd = true),
    ).wrapHeight.grow()
    val pin = pinMark(display.wallpaperPlaying).map(_.surface(plate, 10))
    val buttons = Vector(step(true), play, step(false))
    val balance = Option.when(tiny && pin.nonEmpty)(box(28, 28))
    val controls = context(
      display.wallpaperPlaying,
      row(6)((pin.toVector ++ buttons ++ balance)*).wrapWidth
        .height(40)
        .keyed(display.wallpaperPlaying.key)
        .tip(words("Playback controls", "播放控制"), impactTip(display.wallpaperPlaying)),
    )
    val image = context(display.wallpaper, backdrop)
    val source = row(3)(
      (pinMark(display.wallpaper).toVector :+ mark(display.wallpaper, false))*
    ).wrapWidth.height(28).surface(p.base.opacity(.85f), 10)
    val overlay =
      if (tiny)
        column()(space, row(6)(source, caption, box(32, 0)).height(43), space, controls)
      else
        column()(row()(source, space).height(28), space, row(12)(caption, controls).height(43))
    stack(image, overlay.pad(14, 12)).height(h).keyed(display.wallpaper.key)
  }

  private def options: View[Edit] = {
    val order = choices(display.wallpaperOrder, PlayOrder.values.toVector)
    val interval = number(display.wallpaperMinutes, Limits.wallpaperMinutes)
    val choose = widgets
      .button("edit-wallpaper.transitions", Effects, p.base.opacity(.68f), 10)(
        row(5)(
          label(Catalog.transitions(pool, words), body, p.accent, Align.Center).grow(),
          icon(Icons.right, 14, p.muted),
        ).pad(9, 0)
      )
      .height(35)
    val duration = Catalog.format(display.wallpaperDuration, prefs, words)
    val settingRow = row(7)(
      fieldLabel(display.wallpaperTransitions),
      mark(display.wallpaperTransitions, false),
      if (narrow || pool.selected.isEmpty) box(0, 0) else label(duration, small, p.muted),
      choose.width(if (tiny) 119 else 155),
    ).height(53).pad(inset, 0).keyed(display.wallpaperTransitions.key)
    group(order, interval, context(display.wallpaperTransitions, settingRow))
  }

  private def addRow: View[Edit] = {
    def add(id: String, path: String, text: String, edit: Edit) = {
      val compact = width < 520
      val child =
        if (compact && (width < 305 || text.length > 3)) icon(path, 17, p.accent)
        else if (compact) label(text, body, p.accent, Align.Center)
        else row(6)(icon(path, 16, p.accent), label(text, body, p.accent)).pad(10, 0)
      widgets
        .button(id, edit, p.accent.opacity(.1f), 10)(child)
        .width(if (width < 305) 33 else if (compact) 49 else if (text.length >= 6) 103 else 87)
        .height(33)
        .tip(text)
        .enabled(!locked)
    }
    val field = display.wallpaperPlaylist
    val titleRow = row(5)(
      (pinMark(field).toVector ++ Vector(
        label(words("Playlist", "播放列表"), strong, p.text),
        if (width > 498) label(items.size.toString, small, p.muted) else box(0, 0),
        mark(field, false),
        space,
      ))*
    ).tip(title(field), impactTip(field))
    val buttons = row(6)(
      symbol(
        "add-path",
        Icons.edit,
        Input(InputTarget.Track),
        words("Add by path", "输入图片路径"),
        29,
        p.accent,
        p.surface,
      ).enabled(!locked),
      add("add-scene", Icons.picture, words("Scenes", "内置"), AddScene),
      add("add-color", Icons.sun, words("Color", "纯色"), AddColor),
      add(
        "edit-wallpaper.playlist",
        Icons.plus,
        words("Images", "图片"),
        BrowseFolder(editor.folderText match { case "" => "~"; case path => path }),
      ),
    ).wrapWidth.height(36)
    val controls =
      if (tiny) column(4)(titleRow.height(30), buttons)
      else row(6)(titleRow.grow(), buttons).height(36)
    context(field, controls.keyed(field.key))
  }

  private def track(image: Background, i: Int): View[Edit] = {
    val selected = current == image
    val color = if (selected) p.accent else p.text
    val key = "track-" + i
    val title = name(image)
    val grip = paint(12, 20) { (c, r, _) =>
      for (x <- Vector(-2f, 2f); y <- -1 to 1) c.circle(r.cx + x, r.cy + y * 5, 1.3f, p.muted)
    }.size(12, 20)
      .keyed("drag-" + key)
      .tip(words("Reorder", "拖动排序"))
      .dragHandle(title, p.accent) { (to, side) =>
        to.toIntOption.filter(items.indices.contains).filter(_ != i).map { j =>
          MoveTrack(image, side.at(if (j > i) j - 1 else j))
        }
      }
      .readOnly(locked)
    val lead = widgets
      .button("select-" + key, Change(display.wallpaper, image))(
        row(10)(
          photo(image, 34, 7).width(if (tiny) 38 else 57),
          label(title, body, color, keepEnd = true).grow(),
          if (selected) icon(Icons.check, 16, p.accent) else box(0, 0),
        ).pad(5, 0)
      )
      .grow()
      .tip(image.source)
      .readOnly(fixedImage)
    def move(up: Boolean) = symbol(
      (if (up) "up-" else "down-") + key,
      if (up) Icons.up else Icons.down,
      MoveTrack(image, i + (if (up) -1 else 1)),
      if (up) words("Move up", "上移") else words("Move down", "下移"),
      28,
    ).enabled(!locked && (if (up) i > 0 else i + 1 < items.size))
    val controls = if (tiny) box(0, 0) else row()(move(true), move(false)).size(56, 28)
    val remove = symbol("remove-" + key, Icons.close, RemoveTrack(image), words("Remove", "移除"), 29)
      .enabled(!locked)
    row(5)(grip, lead, controls, remove)
      .pad(10, 0)
      .height(51)
      .surface(if (selected) p.accent.opacity(.13f) else p.surface, 12)
      .keyed(key)
      .dropTarget(i.toString)
  }

  def view: View[Edit] = {
    val tabs = displays
    val heading = column(sectionGap)(player, options, addRow)
    val entries = items.zipWithIndex
    val emptyRow = label(words("Empty playlist", "播放列表为空"), body, p.muted, Align.Center).height(58)
    if (height < 544 || width < 490)
      column(8)(
        tabs,
        scroll(
          column(sectionGap)(
            heading,
            if (items.isEmpty) emptyRow else column(4)(entries.map(track)*),
          )
        ),
      ).grow()
    else {
      val rows =
        if (items.isEmpty) emptyRow.grow()
        else
          lazyColumn(entries, 51, 4)(entry => "track-" + entry._2)(track)
            .keyed("playlist-" + output)
            .fadeEdges
            .grow()
      column(9)(tabs, heading.pad(Insets(0, 0, 9, 0)), rows.pad(Insets(0, 0, 9, 0))).grow()
    }
  }

  def scenes: View[Edit] = {
    val tiles = Background.scenes.map { scene =>
      val exists = items.contains(scene)
      val button = if (exists) icon(Icons.check, 18, p.accent) else icon(Icons.plus, 18, p.accent)
      widgets
        .button("scene-" + scene.source, Append(Vector(scene)), p.surface)(
          column(5)(
            photo(scene, if (short) 85 else 119),
            row(10)(label(name(scene), body, p.text).grow(), button).pad(10, 0).height(29),
          ).pad(6)
        )
        .enabled(!exists && !locked)
    }
    scroll(column(gap)(tiles*))
  }

  def colors: View[Edit] = {
    val value = Background.solid(editor.colorText)
    val color = value.fold(p.surface)(s => Color.rgb(s.rgb))
    val sample = paint(0, 124) { (c, r, _) =>
      c.rect(r, color, widgets.radius)
      c.text(
        value.fold(words("Invalid color", "颜色无效"))(_.source),
        r,
        Font(22, 600, true),
        color.foreground,
        Align.Center,
      )
    }.height(if (short) 84 else 124)
    val field = widgets
      .textField("solid-hex", editor.colorText, "#RRGGBB", Font(15, 550, true))(ColorText.apply)
      .pad(12, 0)
      .surface(p.surface, 12)
      .height(42)
    val add = primary(
      "add-solid",
      if (value.exists(items.contains)) words("Added", "已添加") else words("Add", "添加"),
      Append(value.toVector),
    ).width(91).enabled(!locked && value.exists(v => !items.contains(v)))
    val palette =
      Vector(p.base, p.surface, p.text, p.accent, p.secondary, p.warm, p.danger, Color.Black).map(
        _.argb & 0xffffff
      ) ++
        Vector(0x17283b, 0x254868, 0x326669, 0x547366, 0x98694b, 0x934457, 0x765078, 0x514f83,
          0x94afce, 0x91c4c9, 0xb1cda3, 0xe6d8ba, 0xf3c9ac, 0xe5b8c9, 0xc2bce2, 0xf7f5ee)
    val columns = if (narrow) 4 else 8
    val rows = palette.zipWithIndex
      .grouped(columns)
      .map { line =>
        row(8)(line.map { (rgb, i) =>
          val solid = Background.Solid(rgb)
          val swatch = Color.rgb(rgb)
          widgets
            .button("swatch-" + i, ColorText(solid.source), swatch, 12)(
              if (value.contains(solid)) icon(Icons.check, 18, swatch.foreground) else box(0, 0)
            )
            .grow()
            .tip(solid.source)
        }*).height(45)
      }
      .toVector
    scroll(column(gap)(sample, row(8)(field.grow(), add).height(44), column(8)(rows*)))
  }

  def files: View[Edit] = {
    val result = editor.listing
    val path = result.map(r => Path.of(r.path))
    val parent = path.flatMap(s => Option(s.getParent))
    val typed = editor.folderText
    val header = row(6)(
      symbol("folder-home", Icons.files, BrowseFolder("~"), words("Home", "主目录"), 32),
      symbol(
        "folder-parent",
        Icons.up,
        BrowseFolder(parent.fold("~")(_.toString)),
        words("Parent folder", "上级目录"),
        32,
      ).enabled(parent.nonEmpty),
      widgets.textField("folder-path", typed, "~/Pictures", body)(FolderText.apply).grow(),
      symbol("folder-go", Icons.right, BrowseFolder(typed), words("Open", "打开"), 32, p.accent),
    ).pad(8, 0).surface(p.surface, widgets.radius).height(46)
    val images = result.fold(Vector.empty[Background.Image])(_.images)
    val folders = result.fold(Vector.empty[String])(_.children)
    val selected = editor.selectedImages
    val chosen = selected.toSet
    val existing = items.toSet
    val available = images.filterNot(existing)
    val all = available.forall(chosen)
    val toggle = action(
      "all-images",
      if (all && available.nonEmpty) words("Deselect", "取消全选") else words("Select all", "全选"),
      SelectImages(if (all) selected.filterNot(available.toSet) else selected ++ available),
    ).enabled(available.nonEmpty)
    val footer = row(8)(
      toggle.width(if (tiny) 82 else 103),
      space,
      primary("add-images", words("Add", "添加") + s"  (${selected.size})", CommitImages)
        .width(if (tiny) 100 else 135)
        .enabled(!locked && selected.nonEmpty),
    ).height(40)
    val columns = if (tiny) 2 else if (width < 510) 3 else 4
    val rows = (folders.map(Left(_)) ++ images.map(Right(_))).grouped(columns).toVector
    val h = if (narrow) 92f else 108f
    def tile(image: Background.Image): View[Edit] = {
      val on = chosen(image)
      val exists = existing(image)
      val change = if (on) selected.filterNot(_ == image) else selected :+ image
      val caption = if (exists) words("Added", "已添加") else name(image)
      widgets
        .button(
          "image-" + image.source,
          SelectImages(change),
          if (on) p.accent.opacity(.22f) else p.surface,
          11,
        )(
          column(2)(
            photo(image, h - 36, 9),
            row(2)(
              label(caption, small, if (on) p.accent else p.text, keepEnd = true).grow(),
              if (on || exists) icon(Icons.check, 15, p.accent) else icon(Icons.plus, 14, p.muted),
            ).pad(5, 0).height(25),
          ).pad(4)
        )
        .tip(image.source)
        .grow()
        .enabled(!exists)
    }
    def dir(title: String): View[Edit] =
      widgets
        .button("open-" + title, BrowseFolder(path.get.resolve(title).toString), p.surface, 11)(
          column(5)(
            stack(icon(Icons.files, 26, p.accent)).grow(),
            label(title, small, p.text, Align.Center).height(25),
          ).pad(7)
        )
        .tip(title)
        .grow()
    val listing =
      if (editor.folderPending.nonEmpty) empty(Icons.files, words("Loading…", "正在读取…"))
      else if (result.isEmpty) empty(Icons.files, words("Cannot open folder", "无法打开文件夹"))
      else if (folders.isEmpty && images.isEmpty) empty(Icons.picture, words("No images", "没有图片"))
      else {
        lazyColumn(rows.indices, h, 8)(i => "files-row-" + i) { i =>
          val line = rows(i)
          row(8)((line.map(_.fold(dir, tile)) ++ Vector.fill(columns - line.size)(space))*)
        }.keyed("files-" + path.get).fadeEdges.pad(Insets(0, 0, 9, 0)).grow()
      }
    column(10)(header, listing, footer).grow()
  }

  def effects: View[Edit] = {
    val field = display.wallpaperTransitions
    val fixed = field.locked(prefs)
    val pair = editor.previewPair(current)
    def ready(c: Canvas): Boolean = pair.forall {
      case Background.Image(file) => c.photoReady(file.toString)
      case _ => true
    }
    def draw(
        c: Canvas,
        r: Rect,
        style: Transition,
        progress: Float,
        radius: Float,
        seed: Float,
    ): Unit =
      c.saved {
        c.roundClip(r, radius)
        c.translate(r.x, r.y)
        if (!ready(c)) c.rect(r.size.bounds, p.surface)
        else
          WallpaperTransition.blend(
            c,
            r.size,
            pair.head,
            p,
            pair.last,
            p,
            bar.side,
            style,
            progress,
            seed,
            preview = true,
          )
      }
    val animation = paint(0, 150) { (c, r, _) =>
      editor.previewStyle match {
        case None =>
          c.saved {
            c.roundClip(r, widgets.radius)
            preview.photo(c, r, pair.head, bar.side)
          }
        case Some(style) =>
          val elapsed = System.nanoTime() - editor.previewAt
          val progress =
            if (!state.theme.motion) .5f
            else (elapsed / (bar.wallpaperDuration * 1000000f)).min(1).max(0)
          draw(c, r, style, progress, widgets.radius, editor.previewSeed)
          val caption = Catalog.valueName(style, words)
          val w = c.width(caption, body) + 47
          val badge = Rect(r.right - w - 12, r.bottom - 44, w, 32)
          c.rect(badge, Color.Black.opacity(.51f), 16)
          c.icon(Icons.reset, Rect(badge.x + 10, badge.y + 8, 16, 16), Color.White)
          c.text(caption, badge.copy(x = badge.x + 32, w = w - 38), body, Color.White)
      }
    }.height(if (short) 106 else 158)
      .keyed("replay-transition")
      .onClick(ReplayTransition)
      .tip(words("Replay", "重播"))
      .enabled(pool.selected.nonEmpty && state.theme.motion)
    val bulk = row(7)(
      fieldLabel(field, caption = Catalog.transitions(pool, words)),
      mark(field, false),
      action("transitions-all", words("All", "全选"), Change(field, Transitions.all))
        .width(if (tiny) 48 else 68)
        .enabled(!fixed && pool != Transitions.all),
      action("transitions-none", words("Clear", "清空"), Change(field, Transitions.none))
        .width(if (tiny) 56 else 68)
        .enabled(!fixed && pool.selected.nonEmpty),
    ).height(34)
    val columns = if (width < 300) 1 else 2
    def choice(style: Transition): View[Edit] = {
      val active = pool.selected(style)
      val indicator = paint(19, 19) { (c, r, _) =>
        if (active) {
          c.circle(r.cx, r.cy, 9, p.accent)
          c.icon(Icons.check, r.center(13, 13), p.ink, 2.4f)
        } else c.circle(r.cx, r.cy, 8, p.muted.opacity(.55f), 1.4f)
      }.size(19, 19)
      val sample =
        if (width < 420 && columns == 2) box(0, 0)
        else {
          val key = s"sample/$style/$pair/$p/${bar.side}"
          paint(64, 36) { (c, r, _) =>
            c.saved {
              c.roundClip(r, 7)
              if (ready(c)) c.cached(key, 128, 72, r) { snapshot =>
                draw(snapshot, Rect(0, 0, 128, 72), style, .48f, 0, .37f)
              }
            }
          }.size(64, 36)
        }
      widgets
        .button(
          "transition-" + style,
          Change(field, pool.toggle(style)),
          if (active) p.accent.opacity(.16f) else p.surface,
          12,
        )(
          row(if (tiny) 5 else 10)(
            sample,
            label(Catalog.valueName(style, words), body, if (active) p.accent else p.text).grow(),
            indicator,
          ).pad(Insets(7, 0, 12, 0))
        )
        .grow()
        .readOnly(fixed)
    }
    val buttons = Transition.values.toVector
      .grouped(columns)
      .map { line =>
        row(7)(line.map(choice)*).height(if (narrow && columns == 2) 41 else 50)
      }
      .toVector
    scopedPage(
      column(gap)(
        animation,
        context(field, bulk),
        context(field, column(6)(buttons*)),
        group(number(display.wallpaperDuration, Limits.wallpaperDuration, step = 100)),
      )
    )
  }
}
