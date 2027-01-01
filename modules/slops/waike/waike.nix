{ self, ... }:
{
  perSystem =
    { pkgs, system, ... }:
    let
      mill = self.packages.${system}.mill-unwrapped;
      buildDeps = {
        nativeBuildInputs = with pkgs; [
          jdk25_headless
          llvmPackages.llvm
          which
        ];
        buildInputs = with pkgs; [
          wayland
          libxkbcommon
          libglvnd
          (callPackage ./_skia.nix { })
          harfbuzz
          plutosvg
          plutovg
          glib
          pam
          systemdLibs
        ];
      };
      tools = with pkgs; [
        wireplumber
        brightnessctl
        pipewire
        xdg-utils
        swaylock
      ];
      integrationTools = [
        pkgs.dbus
        pkgs.libnotify
        pkgs.grim
        pkgs.sway-unwrapped
        pkgs.wtype
        pkgs.wl-clipboard
        pkgs.niri
        pkgs.which
        pkgs.libxkbcommon
      ];
      waike = pkgs.callPackage ./_package.nix { inherit mill buildDeps tools; };
    in
    {
      packages.waike = waike;
      checks.waike = pkgs.callPackage ./_check.nix {
        inherit
          waike
          integrationTools
          tools
          mill
          ;
      };
      devShells.waike = (pkgs.mkShell.override { stdenv = pkgs.clangStdenv; }) {
        inherit (buildDeps) nativeBuildInputs buildInputs;
        WAIKE_SYSTEMD_LIB = "${pkgs.systemdLibs}/lib/libsystemd.so.0";
        TZDIR = "${pkgs.tzdata}/share/zoneinfo";
        WAIKE_SOUND_DIR = "${pkgs.sound-theme-freedesktop}/share/sounds/freedesktop/stereo";
        packages =
          tools
          ++ [
            mill
            self.packages.${system}.mtf
            pkgs.bubblewrap
          ]
          ++ integrationTools;
      };
    };
}
