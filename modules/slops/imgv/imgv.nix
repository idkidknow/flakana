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
          cairo
          pango
          glib
          imagemagick
          libpng
        ];
      };
    in
    {
      packages.imgv = pkgs.callPackage ./_package.nix { inherit mill buildDeps; };
      devShells.imgv = (pkgs.mkShell.override { stdenv = pkgs.clangStdenv; }) {
        inherit (buildDeps) nativeBuildInputs buildInputs;
        packages = [
          mill
          self.packages.${system}.mtf
          pkgs.bubblewrap
          pkgs.wl-clipboard
        ];
      };
    };
}
