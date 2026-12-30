{ self, ... }:
{
  perSystem =
    { pkgs, system, ... }:
    let
      mill = self.packages.${system}.mill-unwrapped;
      tunnel-client = self.packages.${system}.tunnel-client;
      buildDeps = with pkgs; [
        jdk25_headless
        llvmPackages.llvm
        which
      ];
      tools = with pkgs; [
        yt-dlp
        ffmpeg-headless
        awscli2
        coreutils
        util-linux
      ];
    in
    {
      packages.misete = pkgs.callPackage ./_package.nix {
        inherit
          mill
          buildDeps
          tools
          tunnel-client
          ;
      };
      devShells.misete = (pkgs.mkShell.override { stdenv = pkgs.clangStdenv; }) {
        nativeBuildInputs = buildDeps;
        packages = tools ++ [
          mill
          tunnel-client
          self.packages.${system}.mtf
          pkgs.bubblewrap
        ];
      };
    };
}
