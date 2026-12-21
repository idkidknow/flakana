{ inputs, ... }:
{
  flake.modules.homeManager.common-desktop =
    { lib, config, ... }:
    {
      imports = [ inputs.termi.homeManagerModules.default ];
      programs.termi = {
        enable = true;
        settings = {
          window.opacity = 0.98;
          font = {
            family = "JetBrainsMono Nerd Font,monospace";
            ligatures = true;
          };
          cursor = {
            shape = "beam";
            unfocused_shape = "hollow";
            blink = true;
            animation = {
              enabled = true;
              duration_ms = 60;
            };
          };
          shell.program = lib.mkIf (config.programs.fish.enable) "${lib.getExe config.programs.fish.package}";
        };
      };

      wayland.windowManager.niri.settings.binds."Mod+T" = {
        spawn = [ "termi" ];
        _props.hotkey-overlay-title = "Open a Terminal: termi";
      };

      wayland.windowManager.niri.settings._children = [
        {
          window-rule = {
            match._props.app-id = "^termi$";
            draw-border-with-background = false;
          };
        }
      ];
    };
}
