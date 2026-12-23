// libpng errors must longjmp to a live C stack frame, never through Scala.
#include <png.h>

int imgv_png_info(png_structp png, png_infop info, FILE *file) {
    if (setjmp(png_jmpbuf(png))) return 0;
    png_init_io(png, file);
    png_read_info(png, info);
    return 1;
}

int imgv_png_rgba(png_structp png, png_infop info) {
    if (setjmp(png_jmpbuf(png))) return 0;
    png_set_expand(png);
    png_set_strip_16(png);
    png_set_gray_to_rgb(png);
    png_set_add_alpha(png, 255, PNG_FILLER_AFTER);
    png_set_interlace_handling(png);
    png_read_update_info(png, info);
    return 1;
}

int imgv_png_frame_head(png_structp png, png_infop info) {
    if (setjmp(png_jmpbuf(png))) return 0;
    png_read_frame_head(png, info);
    return 1;
}

int imgv_png_image(png_structp png, png_bytepp rows) {
    if (setjmp(png_jmpbuf(png))) return 0;
    png_read_image(png, rows);
    return 1;
}
