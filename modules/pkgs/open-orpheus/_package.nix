{
  lib,
  stdenv,
  fetchurl,
  binutils,
  zstd,
  patchelf,
  gtk3,
  libnotify,
  nss,
  xdg-utils,
  at-spi2-core,
  libdrm,
  mesa,
  libxcb,
  glib,
  nspr,
  cups,
  dbus,
  cairo,
  pango,
  libX11,
  libXcomposite,
  libXdamage,
  libXext,
  libXfixes,
  libXrandr,
  libgbm,
  expat,
  libxkbcommon,
  udev,
  alsa-lib,
}:

stdenv.mkDerivation (finalAttrs: {
  pname = "open-orpheus";
  version = "0.22.0";

  src = fetchurl {
    url = "https://github.com/YUCLing/open-orpheus/releases/download/v${finalAttrs.version}/open-orpheus_${finalAttrs.version}-1_amd64.deb";
    hash = "sha256-b7JYJW/GQpsbJ4D+S7Pmze+594xiNAa5A1D81ae6LTk=";
  };

  nativeBuildInputs = [
    binutils
    zstd
    patchelf
  ];

  buildInputs = [
    gtk3
    libnotify
    nss
    xdg-utils
    at-spi2-core
    libdrm
    mesa
    libxcb
    glib
    nspr
    cups
    dbus
    cairo
    pango
    libX11
    libXcomposite
    libXdamage
    libXext
    libXfixes
    libXrandr
    libgbm
    expat
    libxkbcommon
    udev
    alsa-lib
  ];

  unpackPhase = ''
    runHook preUnpack

    ar vx $src
    tar -xvf data.tar.zst

    runHook postUnpack
  '';

  installPhase = ''
    runHook preInstall

    mkdir -p $out/bin
    cp -r usr/share $out/
    patchelf \
      --set-interpreter "$(cat $NIX_CC/nix-support/dynamic-linker)" \
      --set-rpath "${lib.makeLibraryPath finalAttrs.buildInputs}:$out/lib/open-orpheus" \
      usr/lib/open-orpheus/open-orpheus
    cp -r usr/lib $out/
    ln -s $out/lib/open-orpheus/open-orpheus $out/bin/open-orpheus

    runHook postInstall
  '';

  meta.platforms = [ "x86_64-linux" ];
})
