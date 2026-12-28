package waike.bindings

import scala.scalanative.unsafe.*

/** Linux-PAM, security/_pam_types.h and security/pam_appl.h. */
private[waike] object Pam {
  type Handle = Ptr[Byte]
  type Message = CStruct2[CInt, CString]
  type Response = CStruct2[CString, CInt]
  type Converse = CFuncPtr4[CInt, Ptr[Ptr[Message]], Ptr[Ptr[Response]], Ptr[Byte], CInt]
  type Conversation = CStruct2[Converse, Ptr[Byte]]

  final val Success = 0
  final val BufferError = 5
  final val ConversationError = 19
  final val DisallowNullToken = 1
  final val RefreshCredentials = 0x10
  final val User = 2
  final val PromptEchoOff = 1
  final val PromptEchoOn = 2
  final val ErrorMessage = 3
  final val TextInfo = 4
  final val MaxMessages = 32
  final val MessageSize = 512
  final val ResponseSize = 512

  @extern
  @link("pam")
  object Api {
    def pam_start(
        service: CString,
        user: CString,
        conv: Ptr[Conversation],
        handle: Ptr[Handle],
    ): CInt = extern
    @blocking def pam_authenticate(handle: Handle, flags: CInt): CInt = extern
    def pam_get_item(handle: Handle, item: CInt, value: Ptr[Ptr[Byte]]): CInt = extern
    @blocking def pam_setcred(handle: Handle, flags: CInt): CInt = extern
    def pam_end(handle: Handle, result: CInt): CInt = extern
  }
}
