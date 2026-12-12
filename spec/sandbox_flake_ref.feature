# faraday sandbox: a relative flake ref must point at a flake that exists
# `faraday chat` sets the sandbox workspace to the directory the operator ran
# from, and jolt-microvm resolves a relative devShell ref (.#default) against
# that workspace. Run from a folder holding no flake.nix, `nix print-dev-env`
# fails before the VM ever boots — the warm dies and chat exits at it.
# faraday.harness.flake rewrites a relative ref to the nearest flake.nix at or
# above that directory, falling back to faraday's own repo root, since a
# relative ref in faraday's settings is faraday's devShell. Accept: a chat
# started outside a project still boots its sandbox, and a ref that already says
# where it lives is left alone.

@covered-by faraday.harness.flake
Feature: a relative flake ref points at a flake that exists

    @covered-by faraday.harness.flake/absolute-flake-ref
    @covered-by-writ faraday.flake-spec
    @covered-by-test faraday.flake-test/a-relative-ref-from-a-project-names-that-project
  Scenario: a relative ref from a project folder names that project's flake
    Given a project folder holding a flake.nix
    When faraday resolves the ref .#default from it
    Then the ref names that folder's flake

    @covered-by faraday.harness.flake/absolute-flake-ref
    @covered-by-writ faraday.flake-spec
    @covered-by-test faraday.flake-test/a-relative-ref-outside-a-project-falls-back-to-faraday
  Scenario: a relative ref from a folder with no flake falls back to faraday's repo
    Given a folder holding no flake.nix
    And faraday's own repo holding a flake.nix
    When faraday resolves the ref .#default from it
    Then the ref names faraday's repo flake

    @covered-by faraday.harness.flake/absolute-flake-ref
    @covered-by-writ faraday.flake-spec
    @covered-by-test faraday.flake-test/an-absolute-or-remote-ref-is-left-alone
  Scenario: a ref that already says where it lives is left alone
    Given a folder holding no flake.nix
    When faraday resolves the ref github:o/r#default from it
    Then the ref is unchanged
