{ inputs, ... }:
{
  flake.modules.homeManager."idkana@sakiko" =
    { pkgs, ... }:
    let
      old-pkgs = import inputs.nixpkgs-23bf3288 {
        inherit (pkgs.stdenv.hostPlatform) system;
        config.allowUnfree = true;
      };
    in
    {
      home.packages = with pkgs; [
        old-pkgs.qq
        telegram-desktop
        wechat
      ];

      wayland.windowManager.niri.settings._children = [
        {
          window-rule = {
            match._props = {
              app-id = "^org\.telegram\.desktop$";
              title = "媒体查看器";
            };
            open-floating = true;
          };
        }
        {
          window-rule._children = [
            {
              match._props = {
                app-id = "^QQ$";
                title = "^图片查看器$";
              };
            }
            {
              match._props = {
                app-id = "^QQ$";
                title = "的聊天记录$";
              };
            }
            { open-floating = true; }
            { default-column-width.fixed = 600; }
            { default-window-height.fixed = 900; }
          ];
        }
        {
          window-rule = {
            match._props = {
              app-id = "^QQ$";
              title = "视频播放器";
            };
            open-floating = true;
          };
        }
      ];
    };
}
