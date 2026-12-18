{ ... }:
{
  perSystem =
    { pkgs, ... }:
    {
      packages.jayjay = pkgs.callPackage ./_package.nix { };
    };
}
