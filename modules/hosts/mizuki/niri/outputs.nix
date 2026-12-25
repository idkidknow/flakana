{
  flake.modules.homeManager."idkana@mizuki" =
    { ... }:
    {
      wayland.windowManager.niri.settings._children = [
        {
          output = {
            _args = [ "Virtual-1" ];
            transform = "normal";
            mode = "1920x1080@60.000";
            focus-at-startup = { };
            position._props = {
              x = 0;
              y = 0;
            };
            hot-corners.top-left = { };
          };
        }
        {
          output = {
            _args = [ "Virtual-2" ];
            transform = "normal";
            mode = "1920x1080@60.000";
            position._props = {
              x = 1920;
              y = 0;
            };
            hot-corners.top-right = { };
          };
        }
      ];
    };
}
