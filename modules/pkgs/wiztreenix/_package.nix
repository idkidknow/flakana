{
  lib,
  stdenvNoCC,
  stdenv,
  fetchurl,
  appimageTools,
  autoPatchelfHook,
  makeWrapper,
  adwaita-icon-theme,
  dbus,
  fontconfig,
  freetype,
  libx11,
  libxcb,
  libxkbcommon,
  openssl,
  wayland,
  zlib,
}:

stdenvNoCC.mkDerivation (finalAttrs: {
  pname = "wiztreenix";
  version = "1.01";

  src = appimageTools.extract {
    inherit (finalAttrs) pname version;
    src = fetchurl {
      url = "https://diskanalyzer.com/files/WizTreeNix_${
        lib.replaceStrings [ "." ] [ "_" ] finalAttrs.version
      }_x86_64.AppImage";
      hash = "sha256-iaKV5YEX0MuG+iZCgfZRVcuSUacmmtg/Yx7NKhqm7AU=";
    };
  };

  nativeBuildInputs = [
    autoPatchelfHook
    makeWrapper
  ];

  buildInputs = [
    stdenv.cc.cc.lib
    dbus
    fontconfig
    freetype
    libx11
    libxcb
    libxkbcommon
    wayland
    zlib
  ];

  # Qt loads OpenSSL through dlopen, including on restarts without the wrapper.
  appendRunpaths = [ "${lib.getLib openssl}/lib" ];

  # Use nixpkgs' XKB data paths instead of the AppImage's /usr/share/X11/xkb.
  postPatch = ''
    rm usr/lib/libxkbcommon*.so.*
  '';

  dontConfigure = true;
  dontBuild = true;

  installPhase = ''
    runHook preInstall

    # WizTreeNix uses private Qt APIs, so keep its matching libraries and plugins.
    app="$out/libexec/wiztreenix"
    mkdir -p "$app/lib" "$out/share"
    cp -r usr/{bin,plugins} "$app/"
    cp usr/lib/*.so.* "$app/lib/"
    cp -r usr/share/{applications,icons,licenses} "$out/share/"

    # Expose Adwaita only with its icons. Direct restarts use Qt's built-in decorations.
    mkdir -p "$app/adwaita/wayland-decoration-client"
    mv "$app/plugins/wayland-decoration-client/libqadwaitadecorations.so" \
      "$app/adwaita/wayland-decoration-client/"

    makeWrapper "$app/bin/wiztreenix" "$out/bin/wiztreenix" \
      --set QT_PLUGIN_PATH "$app/adwaita" \
      --suffix XDG_DATA_DIRS : "${adwaita-icon-theme}/share"

    runHook postInstall
  '';

  meta = {
    description = "Disk space analyzer with a treemap view";
    homepage = "https://diskanalyzer.com/";
    license = lib.licenses.unfree;
    sourceProvenance = [ lib.sourceTypes.binaryNativeCode ];
    mainProgram = "wiztreenix";
    platforms = [ "x86_64-linux" ];
  };
})
