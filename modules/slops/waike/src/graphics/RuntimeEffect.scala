package waike.graphics

import java.nio.charset.StandardCharsets.UTF_8
import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*
import waike.bindings.Skia.*

/** All pointers are scoped to a single call apart from the returned effect (owned by Graphics) or
 *  shader (owned by the paint pass).
 */
private object RuntimeEffect {
  def compile(source: String): Handle = Zone {
    val bytes = source.getBytes(UTF_8)
    require(bytes.nonEmpty, "empty SkSL source")
    val code = checked("SkString", sk_string_new_with_copy(bytes.at(0), bytes.length.toUSize))
    try {
      val errors = checked("SkString", sk_string_new_empty())
      try {
        val effect = sk_runtimeeffect_make_for_shader(code, errors)
        if (effect == null)
          throw new IllegalArgumentException(fromCString(sk_string_get_c_str(errors)))
        effect
      } finally sk_string_destructor(errors)
    } finally sk_string_destructor(code)
  }

  def shader(
      effect: Handle,
      values: Array[Float],
      children: Ptr[Handle] = null,
      count: Int = 0,
  ): Handle = {
    val bytes = values.length.toUSize * sizeof[Float]
    require(bytes == sk_runtimeeffect_get_uniform_byte_size(effect), "SkSL uniform size mismatch")
    val ptr = if (values.isEmpty) null else values.at(0).asInstanceOf[Handle]
    val data = checked("SkData", sk_data_new_with_copy(ptr, bytes))
    try
      checked("SkShader", sk_runtimeeffect_make_shader(effect, data, children, count.toUSize, null))
    finally sk_data_unref(data)
  }
}
