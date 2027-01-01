{
  flake.modules.nixos."hosts/sakiko" =
    { ... }:
    {
      users.users.idkana = {
        isNormalUser = true;
        extraGroups = [ "wheel" ];
      };
    };
}
