{
  lib,
  runCommandLocal,
  stdenv,
  pam,
  makeFontsConf,
  dejavu_fonts,
  dbus,
  mesa,
  systemdLibs,
  mill,
  jdk25_headless,
  mkMavenRepository,
  waike,
  integrationTools,
  tools,
}:
let
  tests = lib.fileset.toSource {
    root = ./.;
    fileset = lib.fileset.unions [
      ./build.mill
      ./test/integration/pam-fixture.c
      (lib.fileset.fileFilter (file: file.hasExt "scala") ./test/integration)
    ];
  };
in
runCommandLocal "waike-integration"
  {
    buildInputs = [ pam ];
    nativeBuildInputs =
      integrationTools
      ++ tools
      ++ [
        stdenv.cc
        mill
        jdk25_headless
        (mkMavenRepository { lockFile = ./mtf.lock.json; })
      ];
    FONTCONFIG_FILE = makeFontsConf { fontDirectories = [ dejavu_fonts ]; };
    LC_ALL = "C.UTF-8";
    WAIKE_BIN = lib.getExe waike;
    WAIKE_EXAMPLES = "${waike}/share/waike";
    WAIKE_DBUS_CONFIG = "${dbus}/share/dbus-1/session.conf";
    WAIKE_SYSTEMD_LIB = "${systemdLibs}/lib/libsystemd.so.0";
  }
  ''
    export HOME="$TMPDIR" XDG_CACHE_HOME="$TMPDIR/cache"
    export __EGL_VENDOR_LIBRARY_DIRS="${mesa}/share/glvnd/egl_vendor.d"
    export LIBGL_DRIVERS_PATH="${mesa}/lib/dri" LP_NUM_THREADS=3
    niri validate -c "$WAIKE_EXAMPLES/examples/niri.kdl"
    mkdir project
    cd project
    cp -r ${tests}/. .
    mill --no-daemon test/integration/preview.scala + test/integration/smoke.scala
    touch "$out"
  ''
