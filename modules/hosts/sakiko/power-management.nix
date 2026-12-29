{
  flake.modules.nixos."hosts/sakiko" =
    { ... }:
    {
      powerManagement.enable = true;
      services.tlp = {
        enable = true;
        settings = {
          # amd-pstate-epp needs the powersave governor to allow EPP changes.
          CPU_SCALING_GOVERNOR_ON_AC = "powersave";
          CPU_SCALING_GOVERNOR_ON_BAT = "powersave";
          CPU_ENERGY_PERF_POLICY_ON_AC = "performance";
        };
      };
      services.upower.enable = true;

      # Razer mouse
      services.udev.extraRules = ''
        ACTION=="add|change", SUBSYSTEM=="usb", DRIVERS=="usb", ATTR{idVendor}=="1532", ATTR{idProduct}=="0084", ATTR{power/wakeup}="disabled"
      '';
    };
}
