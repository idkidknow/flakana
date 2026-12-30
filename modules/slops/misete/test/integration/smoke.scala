//| extends: mill.script.ScalaModule.Raw
//| scalaVersion: 3.10.1
//| mvnDeps: [com.lihaoyi::os-lib:0.11.10, com.lihaoyi::ujson:4.4.3]
//| forkArgs: ["--enable-native-access=ALL-UNNAMED"]

import java.nio.charset.StandardCharsets.UTF_8
import java.util.Base64
import java.util.concurrent.{CompletableFuture, TimeUnit}
import ujson.{Arr, Obj, Value}

object Smoke {
  private val youtube = "abc12345678"
  private val bili = "BV1xx411c7mD"
  private val secret = "TEST_SECRET"

  def main(args: Array[String]): Unit = {
    val bin = os.Path(sys.env.getOrElse("MISETE_BIN", "out/nativeLink.dest/misete"), os.pwd)
    val home = os.temp.dir(prefix = "misete-test-")
    val root = home / "config, with spaces" / "misete"
    try {
      os.makeDir.all(root)
      launcher(bin, root)
      fixtures(root, home / "sample.mp4")
      val builder = new ProcessBuilder(bin.toString)
      builder.environment().put("XDG_CONFIG_HOME", (root / os.up).toString)
      builder.environment().put("PATH", s"$root:${sys.env("PATH")}")
      builder.environment().put("TMPDIR", root.toString)
      builder.environment().put("CONTROL_PLANE_API_KEY", "ignored")
      builder.environment().put("CONTROL_PLANE_BASE_URL", "https://example.invalid")
      val server = builder.redirectError(ProcessBuilder.Redirect.INHERIT).start()
      try {
        exercise(server, root)
        server.getOutputStream.close()
        assert(server.waitFor(10, TimeUnit.SECONDS) && server.exitValue() == 0)
        println("PASS  misete launcher, stdio, subtitles, frames, MP4 and R2 signing")
      } finally if (server.isAlive) server.destroyForcibly()
    } finally os.remove.all(home)
  }

  private def launcher(bin: os.Path, root: os.Path): Unit = {
    // Stand in for the hosted poller. Check the exact arguments and launch its
    // stdio child for the rest of this test. The Nix install check uses real doctor.
    val client = root / "tunnel-client"
    os.write(
      client,
      """#!/bin/sh
set -eu
test "$1" = run
test "$2" = --control-plane.tunnel-id
test "$3" = tunnel_0123456789abcdef0123456789abcdef
test "$4" = --control-plane.api-key
test "$5" = env:CONTROL_PLANE_API_KEY
test "$6" = --health.listen-addr
test "$7" = 127.0.0.1:0
test "$8" = --mcp.command
test "$9" = "${9% stdio} stdio"
test "$#" = 9
test "$CONTROL_PLANE_API_KEY" = TEST_SECRET
test -z "${CONTROL_PLANE_BASE_URL:-}"
test "$MISETE_CONFIG_DIR" = "$(dirname "$0")"
exec "${9% stdio}" stdio
""",
    )
    os.perms.set(client, "rwx------")
    val config = root / "config.json"
    def launch() = os
      .proc(bin, "tunnel", "--config-dir", root)
      .call(
        env = Map("PATH" -> s"$root:${sys.env("PATH")}"),
        stdin = """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""" + "\n",
        stderr = os.Pipe,
        check = false,
        timeout = 10000,
      )
    val missing = launch()
    assert(missing.exitCode != 0 && missing.err.text().contains("config.json"))
    os.write(config, s"""{"tunnel":{"api_key":"$secret"}}""")
    val invalid = launch()
    assert(invalid.exitCode != 0 && !invalid.err.text().contains(secret))
    os.write.over(
      config,
      ujson.write(
        Obj(
          "tunnel" -> Obj(
            "id" -> "tunnel_0123456789abcdef0123456789abcdef",
            "api_key" -> secret,
          )
        )
      ),
    )
    val explicit = launch()
    assert(explicit.exitCode == 0, explicit.err.text())
    assert(ujson.read(explicit.out.text())("result")("tools").arr.size == 4)
  }

  private def fixtures(root: os.Path, movie: os.Path): Unit = {
    os.proc(
      "ffmpeg",
      "-v",
      "error",
      "-f",
      "lavfi",
      "-i",
      "testsrc2=d=6:s=320x180:r=25",
      "-f",
      "lavfi",
      "-i",
      "anullsrc=d=6",
      "-c:v",
      "libx264",
      "-c:a",
      "aac",
      movie,
    ).call()
    for (site <- List("youtube", "bilibili"))
      os.write(root / s"$site.cookies.txt", s"# Netscape HTTP Cookie File\n# $site\n")

    val info = Obj(
      "id" -> youtube,
      "_type" -> "video",
      "title" -> "测试",
      "duration" -> 6,
      "extractor" -> "youtube",
      "extractor_key" -> "Youtube",
      "http_headers" -> Obj("Authorization" -> secret),
      "formats" -> Arr(
        Obj(
          "format_id" -> "18",
          "protocol" -> "https",
          "url" -> movie.toNIO.toUri.toString,
          "ext" -> "mp4",
          "vcodec" -> "avc1",
          "acodec" -> "mp4a",
          "height" -> 180,
        )
      ),
      "subtitles" -> Obj(
        "en" -> Arr(
          Obj("ext" -> "vtt", "data" -> "WEBVTT\n\n00:00:01.000 --> 00:00:02.500\nHello\n")
        )
      ),
    )
    os.write(root / "fixture.json", ujson.write(info))

    // Intercept only the platform lookup and PUT. Real yt-dlp, FFmpeg and
    // AWS CLI handle the file-only media fixture and offline signing.
    def intercept(name: String, body: String): Unit = {
      val real = os.proc("which", name).call().out.text().trim
      val shim = root / name
      os.write(
        shim,
        s"""#!/bin/sh
set -eu
real="$real"
root=$$(dirname "$$0")
test -z "$${CONTROL_PLANE_API_KEY:-}"
test "$$(stat -c %a .)" = 700
pwd >> "$$root/workspaces"
$body
""",
      )
      os.perms.set(shim, "rwx------")
    }
    intercept(
      "yt-dlp",
      """
test -z "${AWS_SECRET_ACCESS_KEY:-}"
printf '%s\n' "$@" > "$root/args"
grep -qx -- --ignore-config "$root/args"
grep -qx -- --no-playlist "$root/args"
if grep -qx -- --load-info-json "$root/args"; then
  exec "$real" --enable-file-urls "$@"
fi
tail -n 1 "$root/args" > "$root/url"
if grep -q xxxxxxxxxxx "$root/url"; then
  echo 'Sign in to confirm TEST_SECRET' >&2
  exit 1
fi
cp cookies.txt "$root/used"
echo '# Netscape HTTP Cookie File' > cookies.txt
cat "$root/fixture.json"
""",
    )
    intercept(
      "aws",
      """
test "$AWS_SECRET_ACCESS_KEY" = TEST_SECRET
case "$*" in
  *put-object*)
    printf '%s\n' "$@" > "$root/put"
    cp clip.mp4 "$root/upload.mp4"
    ;;
  *presign*) exec "$real" "$@" ;;
  *) exit 1 ;;
esac
""",
    )
  }

  private def exercise(server: Process, root: os.Path): Unit = {
    val input = server.outputWriter(UTF_8)
    val output = server.inputReader(UTF_8)
    def send(request: String): Unit = {
      input.write(request)
      input.newLine()
      input.flush()
    }
    def receive(): Value = {
      val line = CompletableFuture.supplyAsync(() => output.readLine()).get(30, TimeUnit.SECONDS)
      assert(line != null && !line.contains(secret) && !line.contains(root.toString))
      ujson.read(line)
    }
    def rpc(method: String, params: Obj = Obj()): Value = {
      send(
        ujson.write(Obj("jsonrpc" -> "2.0", "id" -> "test", "method" -> method, "params" -> params))
      )
      val response = receive()
      assert(response("id").str == "test")
      response
    }
    def call(name: String, args: Obj = Obj(), id: String = youtube): Value = {
      args("video_id") = id
      rpc("tools/call", Obj("name" -> name, "arguments" -> args))("result")
    }
    def data(result: Value): Value = {
      assert(!result.obj.get("isError").exists(_.bool), result)
      ujson.read(result("content")(0)("text").str)
    }

    send("{")
    assert(receive()("error")("code").num == -32700)
    val meta = Obj(
      "io.modelcontextprotocol/protocolVersion" -> "2026-07-28",
      "io.modelcontextprotocol/clientCapabilities" -> Obj(),
    )
    assert(rpc("server/discover", Obj("_meta" -> meta))("result")("resultType").str == "complete")
    assert(rpc("tools/list", Obj("_meta" -> meta))("result")("tools").arr.size == 4)
    meta("io.modelcontextprotocol/protocolVersion") = "2099-01-01"
    assert(rpc("server/discover", Obj("_meta" -> meta))("error")("code").num == -32022)
    val init = rpc("initialize", Obj("protocolVersion" -> "2025-06-18"))
    assert(init("result")("protocolVersion").str == "2025-06-18")
    send("""{"jsonrpc":"2.0","method":"notifications/initialized"}""")
    assert(rpc("ping")("result") == Obj())
    val tools = rpc("tools/list")("result")("tools").arr.map(_("name").str)
    assert(tools == Seq("metadata", "subtitles", "frames", "clip"))
    val invalid = Obj("name" -> "metadata", "arguments" -> Obj("video_id" -> "https://localhost"))
    assert(rpc("tools/call", invalid)("error")("code").num == -32602)
    assert(call("clip", Obj("start" -> 1, "end" -> 2))("isError").bool)
    assert(!os.exists(root / "url"))
    val denied = call("metadata", id = "xxxxxxxxxxx")
    assert(
      denied("isError").bool && denied("content")(0)("text").str.contains("youtube.cookies.txt")
    )

    val av = data(call("metadata", Obj("page" -> 2), "av2"))
    assert(av("title").str == "测试" && av("video_id").str == bili)
    assert(av("url").str == s"https://www.bilibili.com/video/$bili?p=2")
    assert(os.read(root / "url").trim == av("url").str)
    assert(os.read(root / "used").trim.endsWith("bilibili"))
    val subs = data(call("subtitles"))
    assert(os.read(root / "url").trim == s"https://www.youtube.com/watch?v=$youtube")
    assert(os.read(root / "used").trim.endsWith("youtube"))
    assert(subs("captions") == Arr(Obj("start" -> 1, "end" -> 2.5, "text" -> "Hello")))
    val frames = call("frames", Obj("timestamps" -> Arr(0, 3.5)))
    assert(data(frames)("timestamps") == Arr(0, 3.5))
    val images = frames("content").arr.tail
    assert(images.size == 2 && images.head("data") != images.last("data"))
    images.foreach { frame =>
      assert(frame("type").str == "image" && frame("mimeType").str == "image/jpeg")
      assert(Base64.getDecoder.decode(frame("data").str).startsWith(Array[Byte](-1, -40)))
    }

    val file = root / "config.json"
    val config = ujson.read(os.read(file))
    config("r2") = Obj(
      "account_id" -> ("0" * 32),
      "bucket" -> "private-bucket",
      "access_key_id" -> "test-key",
      "secret_access_key" -> secret,
    )
    os.write.over(file, ujson.write(config))
    assert(call("clip", Obj("start" -> 1, "end" -> 7))("isError").bool)
    assert(!os.exists(root / "put"))
    val clip = data(call("clip", Obj("start" -> 1.5, "end" -> 3.75)))
    val put = os.read.lines(root / "put")
    def option(key: String) = put(put.indexOf(key) + 1)
    val key = option("--key")
    assert(key.startsWith("misete/") && key.endsWith(".mp4"))
    assert(!put.contains(secret) && option("--bucket") == "private-bucket")
    assert(option("--body") == "clip.mp4" && option("--content-type") == "video/mp4")
    val movie = root / "upload.mp4"
    assert(clip("bytes").num == os.size(movie) && clip("expires_in").num == 600)
    val url = clip("url").str
    assert(
      url.contains(s"/private-bucket/$key?") && url.contains("X-Amz-Signature=") &&
        url.contains("X-Amz-Expires=600")
    )
    val probe = ujson.read(
      os.proc("ffprobe", "-v", "error", "-show_streams", "-show_format", "-of", "json", movie)
        .call()
        .out
        .text()
    )
    val duration = probe("format")("duration").str.toDouble
    assert(duration > 2.1 && duration < 2.5)
    assert(probe("streams").arr.map(_("codec_name").str).sorted == Seq("aac", "h264"))
    assert(os.read(root / "youtube.cookies.txt").trim.endsWith("youtube"))
    assert(os.read.lines(root / "workspaces").forall(path => !os.exists(os.Path(path))))
  }
}
