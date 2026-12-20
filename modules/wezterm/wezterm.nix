{
  flake.modules.homeManager.common-desktop =
    { pkgs, ... }:
    {
      programs.wezterm = {
        enable = true;
        package = pkgs.wezterm.overrideAttrs (old: {
          # track: https://github.com/wezterm/wezterm/pull/8206
          patches = (old.patches or [ ]) ++ [
            (pkgs.fetchpatch {
              url = "https://github.com/wezterm/wezterm/commit/3e7b6c8884e884ce8a5adb7adc1f32a7461151f0.patch";
              hash = "sha256-eWAofHlD0i53F/KUdpQ1X48dWRrhU0k6tvGitvWGCIg=";
            })
            (pkgs.fetchpatch {
              url = "https://github.com/wezterm/wezterm/commit/c04ea2ccc121dfe737a7fffe7d339fdc06b16f7a.patch";
              hash = "sha256-nbNgN+QfnhMUcyiJ2EQvyNXPg5dcm2YJpLeZUnDHqLk=";
            })
          ];
        });
      };

      xdg.configFile."wezterm/wezterm.lua".source = ./wezterm.lua;

      wayland.windowManager.niri.settings.binds."Mod+T" = {
        spawn = [ "wezterm" ];
        _props.hotkey-overlay-title = "Open a Terminal: wezterm";
      };

      wayland.windowManager.niri.settings._children = [
        {
          window-rule = {
            match._props.app-id = "^org.wezfurlong.wezterm$";
            draw-border-with-background = false;
          };
        }
      ];
    };
}
