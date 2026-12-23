{
  lib,
  clangStdenv,
  mill,
  buildDeps,
  mkMavenRepository,
  makeDesktopItem,
  copyDesktopItems,
  makeBinaryWrapper,
  wl-clipboard,
}:
clangStdenv.mkDerivation {
  pname = "imgv";
  version = "0.1.0";
  src = lib.fileset.toSource {
    root = ./.;
    fileset = lib.fileset.unions [
      ./build.mill
      ./src
      ./resources
    ];
  };

  strictDeps = true;
  inherit (buildDeps) buildInputs;
  nativeBuildInputs = buildDeps.nativeBuildInputs ++ [
    mill
    (mkMavenRepository { lockFile = ./mtf.lock.json; })
    copyDesktopItems
    makeBinaryWrapper
  ];

  buildPhase = ''
    runHook preBuild
    mill --no-daemon nativeLink
    runHook postBuild
  '';

  installPhase = ''
    runHook preInstall
    install -Dm755 out/nativeLink.dest/imgv "$out/bin/imgv"
    wrapProgram "$out/bin/imgv" --prefix PATH : "${lib.makeBinPath [ wl-clipboard ]}"
    runHook postInstall
  '';

  desktopItems =
    let
      desktop =
        name: desktopName: exec:
        makeDesktopItem {
          inherit name desktopName exec;
          icon = "image-x-generic";
          categories = [
            "Graphics"
            "Viewer"
          ];
          mimeTypes = map (type: "image/${type}") [
            "png"
            "apng"
            "jpeg"
            "gif"
            "webp"
            "bmp"
            "tiff"
            "avif"
            "heif"
            "heic"
            "jxl"
            "svg+xml"
            "x-icon"
          ];
        };
    in
    [
      (desktop "imgv" "imgv" "imgv %f")
      (desktop "imgv-layer" "imgv (Layer Shell)" "imgv --layer %f")
    ];

  doInstallCheck = true;
  installCheckPhase = ''
    runHook preInstallCheck
    "$out/bin/imgv" --help > /dev/null
    test -f "$out/share/applications/imgv.desktop"
    test -f "$out/share/applications/imgv-layer.desktop"
    runHook postInstallCheck
  '';

  meta = {
    description = "Undecorated Wayland image viewer with layer shell support";
    mainProgram = "imgv";
    platforms = lib.platforms.linux;
  };
}
