@covered-by faraday.harness.chat/ensure-project!
Feature: Chat auto-initializes a fresh directory
  The first `faraday chat` in a directory with no project initializes it in
  place, so a new directory or scope works without the operator knowing the
  `faraday init` incantation; a subdirectory of an initialized project still
  walks up to its root and is left alone; and an initialized directory is
  never re-initialized. These pin the Dec-15 gap where `faraday chat` in a
  fresh folder refused to run until the operator had run `faraday init`
  first.

    @covered-by faraday.harness.chat/ensure-project!
  Scenario: a fresh directory is initialized on the first chat
    Given a directory with no project anywhere in its ancestors
    When the chat prepares that directory
    Then the directory holds a faraday project
    And the chat reports the initialization once

    @covered-by faraday.harness.chat/ensure-project!
  Scenario: a subdirectory of an initialized project walks up to its root
    Given an initialized project with a subdirectory inside it
    When the chat prepares the subdirectory
    Then the subdirectory is left without its own project
    And the root still stands as the project's root

    @covered-by faraday.harness.chat/ensure-project!
  Scenario: an initialized directory is never initialized twice
    Given an already initialized directory
    When the chat prepares that directory again
    Then the project's identity is unchanged
    And nothing is reported as newly initialized
