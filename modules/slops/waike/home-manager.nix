{ config, self, ... }:
{
  flake.homeModules.waike = config.flake.modules.homeManager.waike;

  flake.modules.homeManager.waike =
    {
      config,
      lib,
      pkgs,
      ...
    }:
    let
      cfg = config.programs.waike;
      system = pkgs.stdenv.hostPlatform.system;
      tomlFormat = pkgs.formats.toml { };
    in
    {
      options.programs.waike = {
        enable = lib.mkEnableOption "Waike" // {
          description = ''
            Whether to enable Waike. The locker uses the system's waike PAM
            service or, when absent, swaylock. Import `flakana.nixosModules.waike`
            in the NixOS configuration to provide the dedicated service.
          '';
        };

        package = lib.mkPackageOption self.packages.${system} "waike" {
          pkgsText = "self.packages.${system}";
        };

        settings = lib.mkOption {
          inherit (tomlFormat) type;
          default = { };
          example = {
            theme.preset = "ember";
            bar.width = 48;
          };
          description = "Settings written to {file}`$XDG_CONFIG_HOME/waike/config.toml`.";
        };
      };

      config = lib.mkIf cfg.enable {
        home.packages = [ cfg.package ];

        xdg.configFile."waike/config.toml" = lib.mkIf (cfg.settings != { }) {
          source = tomlFormat.generate "waike-config.toml" cfg.settings;
        };
      };
    };
}
