{ lib, ... }:
{
  perSystem =
    { pkgs, system, ... }:
    {
      packages = lib.optionalAttrs (system == "x86_64-linux") {
        wiztreenix = pkgs.callPackage ./_package.nix { };
      };
    };
}
