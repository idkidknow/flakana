{
  lib,
  clangStdenv,
  mill,
  buildDeps,
  tools,
  mkMavenRepository,
  makeBinaryWrapper,
  sound-theme-freedesktop,
  tzdata,
}:
clangStdenv.mkDerivation {
  pname = "waike";
  version = "0.1.0";
  src = lib.fileset.toSource {
    root = ./.;
    fileset = lib.fileset.unions [
      ./build.mill
      ./README.md
      ./README.zh-CN.md
      (lib.fileset.fileFilter (file: file.hasExt "scala") ./src)
      (lib.fileset.fileFilter (file: file.hasExt "scala") ./test/src)
      ./config.example.toml
      ./examples
    ];
  };
  strictDeps = true;
  inherit (buildDeps) buildInputs;
  nativeBuildInputs = buildDeps.nativeBuildInputs ++ [
    mill
    (mkMavenRepository { lockFile = ./mtf.lock.json; })
    makeBinaryWrapper
  ];

  env.WAIKE_RELEASE = "1";
  env.TZDIR = "${tzdata}/share/zoneinfo";
  buildPhase = ''
    runHook preBuild
    mill --no-daemon nativeLink
    runHook postBuild
  '';
  doCheck = true;
  checkPhase = ''
    runHook preCheck
    WAIKE_RELEASE=0 mill --no-daemon test
    runHook postCheck
  '';

  installPhase = ''
    runHook preInstall
    install -Dm755 out/nativeLink.dest/waike "$out/bin/waike"
    install -Dm644 -t "$out/share/waike" README.md README.zh-CN.md config.example.toml
    install -Dm644 -t "$out/share/waike/examples" examples/*
    wrapProgram "$out/bin/waike" --suffix PATH : "${lib.makeBinPath tools}" \
      --set-default TZDIR "${tzdata}/share/zoneinfo" \
      --set-default WAIKE_SOUND_DIR "${sound-theme-freedesktop}/share/sounds/freedesktop/stereo"
    runHook postInstall
  '';

  doInstallCheck = true;
  installCheckPhase = ''
    runHook preInstallCheck
    "$out/bin/waike" --help >/dev/null
    for file in "$out/share/waike/config.example.toml" "$out/share/waike/examples"/*.toml; do
      "$out/bin/waike" -c "$file" --check-config
    done
    runHook postInstallCheck
  '';

  meta = {
    description = "Vertical Wayland desktop shell for niri, drawn with Skia and OpenGL ES";
    mainProgram = "waike";
    platforms = [
      "x86_64-linux"
      "aarch64-linux"
    ];
  };
}
