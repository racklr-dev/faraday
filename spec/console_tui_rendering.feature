Feature: TUI tool call lines show compact paths
  The TUI renders path arguments on tool call lines using only the last
  three directory components plus the filename. Long paths are prefixed
  with an ellipsis so truncation is visible. Short paths are left intact.
  Shortening the path must not hide the tool name, status, exit code, or
  line count.

  @covered-by-test faraday.tui-test/tool-call-line-shortens-long-paths
  Scenario Outline: Long paths are shortened to the last three directories and filename
    Given a TUI tool call line for "<tool>" with path "<path>"
    When the TUI renders the tool call line
    Then the displayed path is "<displayed>"
    And the tool call line does not contain the full path "<path>"

    Examples:
      | tool      | path                                                      | displayed                     |
      | read_file | /home/alice/projects/faraday/src/faraday/harness/cli.clj | …/src/faraday/harness/cli.clj |
      | grep      | /tmp/a/b/c/d/e.txt                                        | …/b/c/d/e.txt                 |
      | read_file | relative/a/b/c/d/file.txt                                 | …/b/c/d/file.txt              |

  @covered-by-test faraday.tui-test/tool-call-line-keeps-short-paths
  Scenario Outline: Paths with three or fewer directories are shown without truncation
    Given a TUI tool call line for "<tool>" with path "<path>"
    When the TUI renders the tool call line
    Then the displayed path is "<displayed>"

    Examples:
      | tool      | path             | displayed        |
      | read_file | a/b/c/file.txt   | a/b/c/file.txt   |
      | read_file | a/b/file.txt     | a/b/file.txt     |
      | read_file | file.txt         | file.txt         |
      | read_file | /a/b/c/file.txt  | /a/b/c/file.txt  |

  @covered-by-test faraday.tui-test/tool-call-line-keeps-metadata
  Scenario: Shortening a path does not hide tool call metadata
    Given a TUI tool call line for "read_file" with path "/home/alice/projects/faraday/src/faraday/harness/cli.clj"
    And the tool call is "ok" with exit code "0" and "23 lines"
    When the TUI renders the tool call line
    Then the displayed path is "…/src/faraday/harness/cli.clj"
    And the line still shows the tool name "read_file"
    And the line still shows status "ok"
    And the line still shows exit code "0"
    And the line still shows line count "23 lines"
