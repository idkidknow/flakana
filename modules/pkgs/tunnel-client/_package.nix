{
  lib,
  stdenvNoCC,
  fetchurl,
  unzip,
}:
let
  sources = {
    x86_64-linux = {
      arch = "amd64";
      hash = "sha256-7+yUFcSlZfVp2Ty1NXgkKL9T0OyVZq+7gKNS6FJcGS8=";
    };
    aarch64-linux = {
      arch = "arm64";
      hash = "sha256-6yYT2Nbbz9tu0bq/nnztsDGkKU6evd7q10tZYhoGeHo=";
    };
  };
  source = sources.${stdenvNoCC.hostPlatform.system};
in
stdenvNoCC.mkDerivation (finalAttrs: {
  pname = "tunnel-client";
  version = "0.0.23";

  src = fetchurl {
    url = "https://github.com/openai/tunnel-client/releases/download/v${finalAttrs.version}/tunnel-client-v${finalAttrs.version}-linux-${source.arch}.zip";
    inherit (source) hash;
  };

  nativeBuildInputs = [ unzip ];
  sourceRoot = ".";
  dontBuild = true;
  dontPatchELF = true;
  dontStrip = true;

  installPhase = ''
    runHook preInstall
    # Upstream finds cloudflared beside its executable. Keep the helper off PATH.
    dir="$out/libexec/tunnel-client"
    install -Dm755 -t "$dir" tunnel-client cloudflared
    install -Dm644 -t "$dir" cloudflared-manifest.json
    mkdir -p "$out/bin"
    ln -s "$dir/tunnel-client" "$out/bin/tunnel-client"
    install -Dm644 -t "$out/share/doc/tunnel-client" LICENSE NOTICE *-licenses.txt *.spdx.json
    runHook postInstall
  '';

  doInstallCheck = true;
  installCheckPhase = ''
    runHook preInstallCheck
    export HOME="$TMPDIR"
    "$out/bin/tunnel-client" --version | grep -F "${finalAttrs.version}"
    "$out/bin/tunnel-client" profiles samples show sample_mcp_stdio_local >/dev/null
    "$out/bin/tunnel-client" cloudflared version
    runHook postInstallCheck
  '';

  meta = {
    description = "OpenAI Secure MCP Tunnel client for private MCP servers";
    homepage = "https://github.com/openai/tunnel-client";
    changelog = "https://github.com/openai/tunnel-client/releases/tag/v${finalAttrs.version}";
    license = lib.licenses.asl20;
    sourceProvenance = [ lib.sourceTypes.binaryNativeCode ];
    mainProgram = "tunnel-client";
    platforms = builtins.attrNames sources;
  };
})
