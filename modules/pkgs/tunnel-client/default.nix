{ ... }:
{
  perSystem =
    { pkgs, ... }:
    {
      packages.tunnel-client = pkgs.callPackage ./_package.nix { };
    };
}
