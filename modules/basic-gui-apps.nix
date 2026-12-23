{ self, ... }:
{
  flake.modules.homeManager.common-desktop =
    { pkgs, ... }:
    {
      home.packages = with pkgs; [
        firefox
        telegram-desktop
        libreoffice-qt
        peazip
        kdePackages.kate
        kdePackages.dolphin
        kdePackages.dolphin-plugins
        self.packages.${pkgs.stdenv.hostPlatform.system}.imgv
      ];
    };
}
