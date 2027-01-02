{
  flake.modules.nixos."hosts/sakiko" =
    { pkgs, ... }:
    {
      boot.loader.systemd-boot.enable = true;
      boot.loader.efi.canTouchEfiVariables = true;

      boot.kernelPackages = pkgs.cachyosKernels.linuxPackages-cachyos-bore-lto-x86_64-v3;
      boot.kernelParams = [
        "efi_pstore.pstore_disable=0"
        # Leave room for other EFI variables in this laptop's small NVRAM.
        "pstore.kmsg_bytes=4096"
        "nmi_watchdog=1"
      ];
    };
}
