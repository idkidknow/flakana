{ lib, ... }:
{
  perSystem =
    { pkgs, system, ... }:
    {
      packages = lib.optionalAttrs (system == "x86_64-linux") {
        open-orpheus = pkgs.callPackage ./_package.nix { };
      };
    };
}
