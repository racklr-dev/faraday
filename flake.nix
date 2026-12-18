{
  description = "faraday — one control plane, one gate, one console (jolt devShell)";

  inputs = {
    nixpkgs.follows = "jolt/nixpkgs";
    jolt.url = "git+https://github.com/jolt-lang/jolt.git?submodules=1";
    # The Cedar native shim the plane authorizes with, pinned to the same sha
    # core/deps.edn pins jolt-cedar at, so the flake builds the exact crate
    # jolt.cedar dlopens at runtime. flake = false: jolt-cedar ships no
    # flake.nix, it is a plain source tree.
    jolt-cedar = {
      url = "git+https://github.com/racklr-dev/jolt-cedar?rev=c8a7bb719823c5a27abcf40c0cb286e5357679b2";
      flake = false;
    };
  };

  outputs =
    {
      self,
      nixpkgs,
      jolt,
      ...
    }:
    let
      # Match jolt-lang's own systems: its flake builds jolt only for these.
      systems = [
        "x86_64-linux"
        "aarch64-darwin"
      ];
      forAllSystems = f: nixpkgs.lib.genAttrs systems (system: f system nixpkgs.legacyPackages.${system});

      # jolt-lang's flake bakes self.shortRev as the version, so a nix-built
      # jolt reports e.g. "7cf200f". jolt.deps reads a version's leading
      # numeric prefix, so a bare sha reads as a MAJOR number (7cf200f -> 7)
      # and a sha starting with 0 would fail every :jolt/min-version floor
      # (0a1b2c3 -> 0). A dev-build version with no leading number
      # ("dev-g<sha>") carries the sha but applies no floor, matching
      # tools/version.sh's no-tag checkout spelling.
      jolt-bin =
        system:
        jolt.packages.${system}.jolt.overrideAttrs (old: {
          __intentionallyOverridingVersion = true;
          version = "dev-g${jolt.shortRev}";
          JOLT_VERSION = "dev-g${jolt.shortRev}";
        });

      # libcedar_policy.so — the cedar-policy crate behind a C ABI, built from
      # the Rust crate in jolt-cedar's native/. faraday.core authorizes every
      # run with it, and jolt.cedar resolves it in a defonce that THROWS at
      # namespace load when the file is missing, so one absent .so takes down
      # faraday.core and with it the BDD spec runner (spec/plane.feature is
      # @covered-by faraday.core), the console and the board. Its resolver
      # checks JOLT_CEDAR_LIB, then /usr/local/lib and /usr/lib, then the
      # jolt-cedar checkout's native/target/release — and a git dependency's
      # checkout never carries a built target/, so with no env var nothing is
      # ever found. Linux only: the resolver names .so and the shim is a cdylib.
      cedar-shim =
        pkgs:
        if pkgs.stdenv.hostPlatform.isLinux then
          pkgs.rustPlatform.buildRustPackage {
            pname = "jolt-cedar-ffi";
            version = "0.1.0";
            src = "${self.inputs.jolt-cedar}/native";
            cargoHash = "sha256-BTwPpT4YUNKlljo3ddBtEim4xutESHoKgASkP2ZGjsY=";
            doCheck = false;
          }
        else
          null;

      cedar-lib = pkgs: "${cedar-shim pkgs}/lib/libcedar_policy.so";

      # Native shared objects faraday's tree dlopens by bare soname at
      # runtime: sqlite3 (jolt-lang/db), z + zstd (ring-chez-adapter), ncursesw
      # (glimmer-tui). A nix-built jolt cannot open the host's copies (host
      # glibc vs nix glibc), so these are nix-provided and exported on
      # LD_LIBRARY_PATH.
      native-libs = pkgs: [
        pkgs.sqlite
        pkgs.zlib
        pkgs.zstd
        pkgs.ncurses
        pkgs.openssl
      ];
    in
    {
      # `nix build .#jolt` / `nix run .#jolt` — the jolt toolchain faraday runs on.
      # `nix build .#libcedar` — libcedar_policy.so, the Cedar policy engine's
      # native shim (install it at /usr/local/lib to resolve it with no env var).
      packages = forAllSystems (
        system: pkgs:
        let
          j = jolt-bin system;
          cedar = cedar-shim pkgs;
        in
        {
          jolt = j;
          default = j;
          # faraday CLI: the repo's bin/faraday behind a wrapper that puts the
          # nix-built jolt, the cedar shim and the dlopen'd native libs on its
          # env, so it runs with no devShell, no vendored .so and no host jolt.
          faraday =
            pkgs.runCommand "faraday-cli" { } ''
              mkdir -p $out/bin
              cat > $out/bin/faraday <<'WRAP'
#!/bin/sh
export PATH="${j}/bin:$PATH"
export LD_LIBRARY_PATH="$HOME/.local/lib:${pkgs.lib.makeLibraryPath (native-libs pkgs)}''${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
${if cedar == null then "" else "export JOLT_CEDAR_LIB=\"${cedar-lib pkgs}\"\n"}exec ${self}/bin/faraday "$@"
WRAP
              chmod +x $out/bin/faraday
            '';
        }
        // (if cedar == null then { } else { libcedar = cedar; })
      );

      # `nix develop` — the faraday dev toolchain. jolt is the language/toolchain
      # (faraday is Clojure on Chez, run via `jolt -M:...`); git + openssl back
      # jolt's deps.edn git/https fetches; openssh provides ssh/ssh-keygen for the
      # jolt-sandbox microVM; ripgrep + clj-kondo + jq for search, lint, scripting.
      devShells = forAllSystems (
        system: pkgs:
        let
          libs = native-libs pkgs;
          cedar = cedar-shim pkgs;
        in
        {
          default = pkgs.mkShell {
            packages = [
              (jolt-bin system)
              pkgs.ripgrep
              pkgs.git
              pkgs.openssl
              pkgs.openssh
              pkgs.clj-kondo
              pkgs.jq
            ]
            ++ libs
            ++ (if cedar == null then [ ] else [ cedar ]);

            shellHook = ''
              export LD_LIBRARY_PATH=${pkgs.lib.makeLibraryPath libs}''${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}
              export JOLT_LIBKRUN_INIT=/usr/local/lib/krun-init
            ''
            + (if cedar == null then "" else "export JOLT_CEDAR_LIB=${cedar-lib pkgs}\n")
            + ''
              echo "faraday dev env — jolt, ripgrep, sandbox tooling"
            '';
          };
        }
      );

      # `nix run .#faraday` — the installed CLI without installing anything.
      apps = forAllSystems (system: _pkgs: {
        faraday = { type = "app"; program = "${self.packages.${system}.faraday}/bin/faraday"; };
      });

      formatter = forAllSystems (system: _pkgs: nixpkgs.legacyPackages.${system}.nixfmt);
    };
}
