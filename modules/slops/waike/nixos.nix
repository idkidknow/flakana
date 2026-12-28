{ config, ... }:
{
  flake.nixosModules.waike = config.flake.modules.nixos.waike;

  flake.modules.nixos.waike =
    { config, lib, ... }:
    {
      options.programs.waike.enable = lib.mkEnableOption "Waike's PAM service" // {
        default = true;
        example = false;
      };

      config.security.pam.services.waike.enable = lib.mkDefault config.programs.waike.enable;
    };
}
