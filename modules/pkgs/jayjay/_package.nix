{
  lib,
  stdenvNoCC,
  fetchurl,
  autoPatchelfHook,
  dpkg,
  makeWrapper,
  versionCheckHook,
  fontconfig,
  git,
  jujutsu,
  libgcc,
  libglvnd,
  libx11,
  libxcb,
  libxkbcommon,
  vulkan-loader,
  wayland,
  xdg-utils,
}:

let
  sources = {
    x86_64-linux = {
      arch = "amd64";
      hash = "sha256-/cWVXCmV3KTlFllmGK1Y17cJwSsm0nnJshFTQVr5yB0=";
    };
    aarch64-linux = {
      arch = "arm64";
      hash = "sha256-MkmzibpvfdEjoB8onYSUpCt/pT90cWqTWxYkUe/kd7M=";
    };
  };
  source = sources.${stdenvNoCC.hostPlatform.system};
in
stdenvNoCC.mkDerivation (finalAttrs: {
  pname = "jayjay";
  version = "0.3.25";

  src = fetchurl {
    url = "https://github.com/hewigovens/jayjay/releases/download/v${finalAttrs.version}/jayjay_${finalAttrs.version}-1_${source.arch}.deb";
    inherit (source) hash;
  };

  nativeBuildInputs = [
    autoPatchelfHook
    dpkg
    makeWrapper
  ];

  buildInputs = [
    fontconfig
    libgcc
    libxcb
    libxkbcommon
  ];

  # GPUI dynamically loads the display and graphics backends.
  runtimeDependencies = map lib.getLib [
    libglvnd
    libx11
    vulkan-loader
    wayland
  ];

  dontConfigure = true;
  dontBuild = true;

  installPhase = ''
    runHook preInstall

    mkdir -p "$out"
    cp -r opt/jayjay/usr/{bin,share} usr/share "$out/"
    wrapProgram "$out/bin/jayjay-gpui" \
      --suffix PATH : "${
        lib.makeBinPath [
          git
          jujutsu
          xdg-utils
        ]
      }" \
      --run 'if [ "''${container:-}" = firejail ]; then set -- --foreground "$@"; fi'
    ln -s jayjay-gpui "$out/bin/jayjay"

    runHook postInstall
  '';

  nativeInstallCheckInputs = [ versionCheckHook ];
  doInstallCheck = true;

  meta = {
    description = "Native desktop client for Jujutsu version control";
    homepage = "https://jayjay.hewig.dev/";
    changelog = "https://github.com/hewigovens/jayjay/releases/tag/v${finalAttrs.version}";
    license = lib.licenses.bsl11;
    sourceProvenance = [ lib.sourceTypes.binaryNativeCode ];
    mainProgram = "jayjay";
    platforms = builtins.attrNames sources;
  };
})
