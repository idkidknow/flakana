{ self, ... }:
{
  flake.modules.nixos.common-desktop =
    { config, lib, ... }:
    {
      imports = [ self.nixosModules.waike ];

      programs.waike.enable = lib.mkDefault config.flakana.niri.enable;
    };

  flake.modules.homeManager.common-desktop =
    { config, lib, ... }:
    {
      imports = [ self.homeModules.waike ];

      config = lib.mkIf config.flakana.niri.enable {
        programs.waike = {
          enable = true;

          settings = {
            theme.preset = "ember";

            bar = {
              width = 48;
              margin = 0;
            };

            modules = {
              window_icon = true;
              stats_numbers = true;
              tray_limit = 6;
            };

            wallpaper = {
              playlist = [
                "landscape"
                "aurora"
                "dunes"
              ];
              transitions = [
                "ink"
                "eclipse"
                "fireflies"
                "silver"
                "mist"
              ];
            };
          };
        };

        wayland.windowManager.niri.settings._children = [
          { spawn-at-startup = [ "waike" ]; }
          {
            layer-rule = {
              match._props.namespace = "^waike-wallpaper$";
              place-within-backdrop = true;
            };
          }
        ];
      };
    };
}
