{
  description = "Goblins Android development";
  inputs.nixpkgs.url = "https://channels.nixos.org/nixpkgs-unstable/nixexprs.tar.zst";

  outputs = { nixpkgs, ... }:
    let
      system = "x86_64-linux";
      pkgs = import nixpkgs {
        inherit system;
        config = {
          allowUnfree = true;
          android_sdk.accept_license = true;
        };
      };
      shell = withEmulator:
        let
          android = pkgs.androidenv.composeAndroidPackages {
            platformVersions = [ "36" ];
            buildToolsVersions = [ "36.0.0" ];
            includeEmulator = withEmulator;
            includeSystemImages = withEmulator;
            systemImageTypes = [ "google_apis" ];
            abiVersions = [ "x86_64" ];
          };
          sdk = "${android.androidsdk}/libexec/android-sdk";
        in pkgs.mkShell {
          packages = [ pkgs.python3 pkgs.jdk21 pkgs.curl pkgs.xz pkgs.binutils android.androidsdk ];
          JAVA_HOME = pkgs.jdk21.home;
          ANDROID_HOME = sdk;
          ANDROID_SDK_ROOT = sdk;
          shellHook = ''
            export PATH="${sdk}/emulator:${sdk}/platform-tools:${sdk}/cmdline-tools/latest/bin:$PATH"
            export GRADLE_OPTS="$GRADLE_OPTS -Dorg.gradle.project.android.aapt2FromMavenOverride=${sdk}/build-tools/36.0.0/aapt2"
          '';
        };
    in {
      devShells.${system} = {
        default = shell true;
        build = shell false;
      };
    };
}
