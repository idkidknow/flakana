package imgv.bindings

import scala.scalanative.unsafe.*
import scala.scalanative.libc.stdio.FILE

@extern
@link("MagickWand-7.Q16HDRI")
private[imgv] object Magick {
  type Wand = Ptr[Byte]

  def MagickWandGenesis(): Unit = extern
  def MagickWandTerminus(): Unit = extern
  def NewMagickWand(): Wand = extern
  def MagickSetFilename(wand: Wand, filename: CString): Int = extern
  def DestroyMagickWand(wand: Wand): Wand = extern
  @blocking def MagickPingImageFile(wand: Wand, input: Ptr[FILE]): Int = extern
  def MagickGetImageOrientation(wand: Wand): Int = extern
  @blocking def MagickReadImageFile(wand: Wand, input: Ptr[FILE]): Int = extern
  def MagickGetNumberImages(wand: Wand): CSize = extern
  @blocking def MagickCoalesceImages(wand: Wand): Wand = extern
  def MagickResetIterator(wand: Wand): Unit = extern
  def MagickNextImage(wand: Wand): Int = extern
  @blocking def MagickAutoOrientImage(wand: Wand): Int = extern
  @blocking def MagickTransformImageColorspace(
      wand: Wand,
      colorspace: Int,
  ): Int = extern
  def MagickGetImageFormat(wand: Wand): CString = extern
  def MagickGetImageDepth(wand: Wand): CSize = extern
  def MagickGetImageAlphaChannel(wand: Wand): Int = extern
  def MagickGetImageProperty(wand: Wand, key: CString): CString = extern
  def MagickGetImageWidth(wand: Wand): CSize = extern
  def MagickGetImageHeight(wand: Wand): CSize = extern
  def MagickGetImageDelay(wand: Wand): CSize = extern
  def MagickGetImageTicksPerSecond(wand: Wand): CSize = extern
  @blocking def MagickExportImagePixels(
      wand: Wand,
      x: CSSize,
      y: CSSize,
      width: CSize,
      height: CSize,
      map: CString,
      storage: Int,
      pixels: Ptr[Byte],
  ): Int = extern
  def MagickGetException(wand: Wand, severity: Ptr[Int]): CString = extern
  def MagickRelinquishMemory(data: Ptr[Byte]): Ptr[Byte] = extern
}
