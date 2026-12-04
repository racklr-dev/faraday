@covered-by faraday.ensemble
Feature: Sandbox pool (OTP ensemble)
  The pool boots warm microVMs keyed by image, with sane boot-opt defaults so
  a missing or blank image never reaches the VM as nil, and a real request
  image wins over the pool default.

  Scenario: no image anywhere falls back to the default
    Given a fresh policy context
    When I resolve boot options with no image
    Then the image is alpine:3.20
    And the project directory defaults to the harness directory

  Scenario: a blank request image does not override the pool image
    Given a fresh policy context
    When I resolve boot options with pool image alpine:3.21 and a blank request image
    Then the image is alpine:3.21

  Scenario: a real request image wins over the pool image
    Given a fresh policy context
    When I resolve boot options with pool image alpine:3.21 and request image alpine:3.22
    Then the image is alpine:3.22
