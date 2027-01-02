{
  flake.modules.nixos."hosts/sakiko" =
    { ... }:
    {
      powerManagement.enable = true;
      services.tlp = {
        enable = true;
        settings = {
          # Keep the kernel's hard lockup detector enabled across power changes.
          NMI_WATCHDOG = 1;

          # amd-pstate-epp needs the powersave governor to allow EPP changes.
          CPU_SCALING_GOVERNOR_ON_AC = "powersave";
          CPU_SCALING_GOVERNOR_ON_BAT = "powersave";
          CPU_ENERGY_PERF_POLICY_ON_AC = "performance";

          # Leave PCIe runtime power management to the kernel and device drivers.
          RUNTIME_PM_ON_AC = "";
          RUNTIME_PM_ON_BAT = "";

          WIFI_PWR_ON_AC = "off";
          WIFI_PWR_ON_BAT = "off";
        };
      };
      services.upower.enable = true;

      # Razer mouse
      services.udev.extraRules = ''
        ACTION=="add|change", SUBSYSTEM=="usb", DRIVERS=="usb", ATTR{idVendor}=="1532", ATTR{idProduct}=="0084", ATTR{power/wakeup}="disabled"
      '';
    };
}
