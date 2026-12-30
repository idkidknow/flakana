{
  lib,
  clangStdenv,
  mill,
  buildDeps,
  tools,
  tunnel-client,
  mkMavenRepository,
  makeBinaryWrapper,
}:
clangStdenv.mkDerivation {
  pname = "misete";
  version = "0.1.0";
  src = lib.fileset.toSource {
    root = ./.;
    fileset = lib.fileset.unions [
      ./build.mill
      (lib.fileset.fileFilter (file: file.hasExt "scala") ./src)
      (lib.fileset.fileFilter (file: file.hasExt "scala") ./test)
      ./README.md
    ];
  };

  strictDeps = true;
  nativeBuildInputs = buildDeps ++ [
    mill
    (mkMavenRepository { lockFile = ./mtf.lock.json; })
    makeBinaryWrapper
  ];

  buildPhase = ''
    runHook preBuild
    MISETE_RELEASE=1 mill --no-daemon nativeLink
    runHook postBuild
  '';

  doCheck = true;
  nativeCheckInputs = tools ++ [ tunnel-client ];
  checkPhase = ''
    runHook preCheck
    mill --no-daemon test
    mill --no-daemon test/integration/smoke.scala
    runHook postCheck
  '';

  installPhase = ''
    runHook preInstall
    install -Dm755 out/nativeLink.dest/misete "$out/bin/misete"
    install -Dm644 README.md "$out/share/doc/misete/README.md"
    wrapProgram "$out/bin/misete" --prefix PATH : "${lib.makeBinPath (tools ++ [ tunnel-client ])}"
    runHook postInstall
  '';

  doInstallCheck = true;
  installCheckPhase = ''
    runHook preInstallCheck
    echo '{"jsonrpc":"2.0","method":"tools/list","id":1}' | "$out/bin/misete" stdio | grep -q '"name":"clip"'
    export XDG_CONFIG_HOME="$TMPDIR/config"
    mkdir -p "$XDG_CONFIG_HOME/misete"
    echo '{"tunnel":{"id":"tunnel_0123456789abcdef0123456789abcdef","api_key":"test-only"}}' \
      > "$XDG_CONFIG_HOME/misete/config.json"
    "$out/bin/misete" doctor
    runHook postInstallCheck
  '';

  meta = {
    description = "Private stdio MCP server for YouTube and Bilibili captions, frames and clips";
    mainProgram = "misete";
    platforms = [
      "x86_64-linux"
      "aarch64-linux"
    ];
  };
}
