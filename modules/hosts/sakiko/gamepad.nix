{
  flake.modules.nixos."hosts/sakiko" =
    { pkgs, ... }:
    {
      services.udev.extraRules = ''
        SUBSYSTEM=="input", KERNEL=="js0", TAG+="systemd", ENV{SYSTEMD_WANTS}+="just-cat-gamepad@%k.service"
      '';

      systemd.services."just-cat-gamepad@" = {
        description = "My gamepad keeps vibrating if no one is fetching its data and I don't know why.";
        bindsTo = [ "dev-input-%i.device" ];
        after = [ "dev-input-%i.device" ];
        serviceConfig = {
          ExecStart = "${pkgs.uutils-coreutils-noprefix}/bin/cat /dev/input/%i";
          StandardOutput = "null";
          Restart = "on-failure";
          RestartSec = "3s";
        };
      };
    };
}
