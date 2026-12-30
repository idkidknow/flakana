package misete

import cats.effect.IO
import scala.util.Try
import ujson.{Arr, Null, Obj, Str, Value}

object Protocol {
  val version = "0.1.0"
  private val modern = "2026-07-28"
  private val legacy = List("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05")
  private val versions = Arr.from((modern :: legacy).map(Str(_)))
  private val prefix = "io.modelcontextprotocol/"
  private val server = Obj("name" -> "misete", "version" -> version)
  private val capabilities = Obj("tools" -> Obj())

  def text(value: Value): Obj = Obj("type" -> "text", "text" -> ujson.write(value))

  private def error(
      id: Value,
      code: Int,
      message: String,
      data: Option[Obj] = None,
  ): IO[Option[Value]] = {
    val body = Obj("code" -> code, "message" -> message)
    data.foreach(d => body("data") = d)
    IO.pure(Some(Obj("jsonrpc" -> "2.0", "id" -> id, "error" -> body)))
  }

  def handle(line: String)(run: (Video, Action) => IO[Arr]): IO[Option[Value]] =
    Try(ujson.read(line)).toOption match {
      case None => error(Null, -32700, "Parse error")
      case Some(json) =>
        def field(key: String) = json.objOpt.flatMap(_.get(key))
        val method = field("method").flatMap(_.strOpt)
        val id = field("id")
        val params = field("params").getOrElse(Obj())
        if (
          !field("jsonrpc").contains(Str("2.0")) || method.isEmpty ||
          id.exists(i => i.strOpt.isEmpty && !i.numOpt.exists(_.isWhole))
        )
          error(Null, -32600, "Invalid request")
        else if (id.isEmpty) IO.pure(None)
        else if (params.objOpt.isEmpty) error(id.get, -32602, "Invalid params")
        else dispatch(id.get, method.get, params, run)
    }

  private def dispatch(
      id: Value,
      method: String,
      params: Value,
      run: (Video, Action) => IO[Arr],
  ): IO[Option[Value]] = {
    def meta(key: String) = params.obj.get("_meta").flatMap(_.objOpt).flatMap(_.get(prefix + key))
    val requested = meta("protocolVersion")
    val isModern = requested.isDefined || method == "server/discover"

    def result(body: Obj): IO[Option[Value]] = {
      if (isModern) {
        body("resultType") = "complete"
        body("_meta") = Obj(prefix + "serverInfo" -> server)
      }
      IO.pure(Some(Obj("jsonrpc" -> "2.0", "id" -> id, "result" -> body)))
    }

    if (
      isModern && (requested.flatMap(_.strOpt).isEmpty || meta("clientCapabilities")
        .flatMap(_.objOpt)
        .isEmpty)
    )
      error(id, -32602, "Missing protocolVersion or clientCapabilities in _meta")
    else if (requested.exists(_ != Str(modern)))
      error(
        id,
        -32022,
        "Unsupported protocol version",
        Some(Obj("supported" -> versions, "requested" -> requested.get)),
      )
    else
      method match {
        case "server/discover" =>
          result(Obj("supportedVersions" -> versions, "capabilities" -> capabilities))
        case "initialize" if !isModern =>
          val protocol = params.obj.get("protocolVersion").flatMap(_.strOpt).filter(legacy.contains)
          result(
            Obj(
              "protocolVersion" -> protocol.getOrElse(legacy.head),
              "capabilities" -> capabilities,
              "serverInfo" -> server,
            )
          )
        case "ping" => result(Obj())
        case "tools/list" => result(Obj("tools" -> Tools.list))
        case "tools/call" =>
          val name = params.obj.get("name").flatMap(_.strOpt).getOrElse("")
          Try(Tools.parse(name, params.obj.getOrElse("arguments", Obj()))).toEither match {
            case Left(e: Failure) => error(id, -32602, e.message)
            case Left(_) => error(id, -32602, "Invalid arguments")
            case Right((video, action)) =>
              IO.defer(run(video, action)).attempt.flatMap {
                case Right(content) => result(Obj("content" -> content))
                case Left(e) =>
                  // Never echo subprocess output, upstream JSON, credentials or paths.
                  val message = e match {
                    case f: Failure => f.message
                    case _ => "Video processing failed. Check local tools and configuration."
                  }
                  result(
                    Obj(
                      "isError" -> true,
                      "content" -> Arr(Obj("type" -> "text", "text" -> message)),
                    )
                  )
              }
          }
        case _ => error(id, -32601, "Method not found")
      }
  }
}
