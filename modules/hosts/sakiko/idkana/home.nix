{
  inputs,
  config,
  self,
  withSystem,
  ...
}:
{
  flake.modules.homeManager."idkana@sakiko" =
    { pkgs, ... }:
    let
      old-pkgs = inputs.nixpkgs-23bf3288.legacyPackages.${pkgs.stdenv.hostPlatform.system};
      pkgs-master = withSystem pkgs.stdenv.hostPlatform.system (
        { config, ... }: config.nixpkgsInstances.master
      );
    in
    {
      imports = [
        config.flake.modules.homeManager.common
        config.flake.modules.homeManager.common-desktop
      ];

      home.stateVersion = "25.05";
      home.username = "idkana";
      home.homeDirectory = "/home/idkana";

      flakana.niri.enable = true;

      home.packages = with pkgs; [
        fastfetch
        gitui
        git-lfs
        fzf
        dua
        duf
        google-chrome
        wev
        pwvucontrol
        old-pkgs.mission-center
        cage
        libnotify
        zed-editor
        obsidian
        vesktop
        vscode
        pkgs-master.intellij-idea
        old-pkgs.isd
        kdePackages.okular
        krita
        xournalpp
        (element-desktop |> self.lib.electronUseGnomeLibsecret)
        obs-studio
        kdePackages.kdenlive
        wl-clipboard
        wakatime-cli
        old-pkgs.anki
        thunderbird
        elan
        android-tools
        ffmpeg
        python3
        nodejs
        pnpm
        inputs.llm-agents.packages.x86_64-linux.pi
        self.packages.x86_64-linux.pi-web
        inputs.llm-agents.packages.x86_64-linux.codex
        (inputs.llm-agents.packages.x86_64-linux.chatgpt.overrideAttrs (prev: {
          postFixup = (prev.postFixup or "") + ''
            wrapProgram "$out/bin/chatgpt" \
              --prefix PATH : ${lib.makeBinPath [ bubblewrap ]}
          '';
        }))
        glow
        self.packages.x86_64-linux.dbx
        self.packages.x86_64-linux.open-orpheus
        self.packages.x86_64-linux.jayjay
      ];

      programs.alacritty.enable = true;

      systemd.user.sessionVariables = {
        NIXOS_OZONE_WL = "1";
      };
    };
}
