{
  lib,
  stdenv,
  fetchurl,
  autoPatchelfHook,
  unzip,
  fontconfig,
}:
let
  rid =
    {
      x86_64-linux = "x64";
      aarch64-linux = "arm64";
    }
    .${stdenv.hostPlatform.system};
in
# The native C ABI of the SkiaSharp fork of Skia. No managed runtime.
stdenv.mkDerivation (finalAttrs: {
  pname = "libSkiaSharp";
  version = "4.159.0";
  src = fetchurl {
    url = "https://api.nuget.org/v3-flatcontainer/skiasharp.nativeassets.linux/${finalAttrs.version}/skiasharp.nativeassets.linux.${finalAttrs.version}.nupkg";
    hash = "sha256-oudhN3DC5mFYG5U/KJ4jj5dWrB2pU88INv4dLA2SNBA=";
  };

  nativeBuildInputs = [
    autoPatchelfHook
    unzip
  ];
  buildInputs = [
    stdenv.cc.cc.lib
    fontconfig
  ];
  dontUnpack = true;
  installPhase = ''
    runHook preInstall
    unzip "$src" 'runtimes/linux-${rid}/native/libSkiaSharp.so' LICENSE.txt THIRD-PARTY-NOTICES.txt
    install -Dm755 runtimes/linux-${rid}/native/libSkiaSharp.so "$out/lib/libSkiaSharp.so.159.0.0"
    ln -s libSkiaSharp.so.159.0.0 "$out/lib/libSkiaSharp.so"
    install -Dm644 -t "$out/share/licenses/SkiaSharp" LICENSE.txt THIRD-PARTY-NOTICES.txt
    runHook postInstall
  '';
  meta = {
    description = "Skia with the SkiaSharp C ABI and Ganesh OpenGL backend";
    homepage = "https://github.com/mono/SkiaSharp";
    license = [
      lib.licenses.mit
      lib.licenses.bsd3
    ];
    platforms = [
      "x86_64-linux"
      "aarch64-linux"
    ];
  };
})
