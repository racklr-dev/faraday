@covered-by faraday.ensemble
Feature: Sandbox pool (OTP ensemble)
  The pool boots warm microVMs keyed by image, with sane boot-opt defaults so
  a missing or blank image never reaches the VM as nil, and a real request
  image wins over the pool default.

    @covered-by faraday.ensemble/request->boot-opts
  Scenario: no image anywhere falls back to the default
    Given a fresh policy context
    When I resolve boot options with no image
    Then the image is alpine:3.20
    And the project directory defaults to the harness directory

    @covered-by faraday.ensemble/request->boot-opts
  Scenario: a blank request image does not override the pool image
    Given a fresh policy context
    When I resolve boot options with pool image alpine:3.21 and a blank request image
    Then the image is alpine:3.21

    @covered-by faraday.ensemble/request->boot-opts
  Scenario: a real request image wins over the pool image
    Given a fresh policy context
    When I resolve boot options with pool image alpine:3.21 and request image alpine:3.22
    Then the image is alpine:3.22

    @covered-by faraday.ensemble/acquire
  Scenario: acquiring boots distinct workers and stats count them
    Given a fresh policy context
    Given a fake sandbox pool with max-warm 2
    When I acquire a worker
    And I acquire another worker
    Then the workers are distinct
    And the pool stats are 2 busy and 0 warm

    @covered-by faraday.ensemble/release
  Scenario: releasing a worker warms it and re-acquire reuses it
    Given a fresh policy context
    Given a fake sandbox pool with max-warm 2
    When I acquire a worker
    And I release the worker
    Then the pool stats are 0 busy and 1 warm
    When I re-acquire a worker
    Then the re-acquired worker reuses the warm one

    @covered-by faraday.ensemble/exec
  Scenario: exec runs the command on the held worker
    Given a fresh policy context
    Given a fake sandbox pool with max-warm 1
    When I acquire a worker
    And I exec on the worker
    Then the exec returns the command output

    @covered-by faraday.ensemble/acquire
  Scenario: a crashed worker does not strand a max-warm-1 pool
    Given a fresh policy context
    Given a fake sandbox pool with max-warm 1
    When I acquire a worker
    And I make the next boot crash
    When I exec on the worker and it crashes
    Then the exec crashed
    When I make the next boot succeed
    And I acquire another worker
    Then the fresh worker runs

    @covered-by faraday.ensemble.egress/egress-pairs
    @covered-by-writ faraday.ensemble-spec
  Scenario: the static egress allow-list maps to domain:port pairs
    Given a fresh policy context
    Given a static egress config allowing github.com and pypi.org on ports 80 and 443
    When I compute the egress pairs
    Then the allow pairs cover each domain on each port

    @covered-by faraday.ensemble/warm
  Scenario: warming applies the configured egress allow-list
    Given a fresh policy context
    Given a fake sandbox pool with egress github.com on ports 80 and 443
    When I warm the pool
    Then the sandbox applied egress github.com on ports 80 and 443

    @covered-by faraday.harness.turn/egress-hint
    @covered-by-test faraday.turn-hint-test/egress-hint-maps-denied-to-allow
    @covered-by-test faraday.turn-hint-test/egress-hint-nil-for-non-egress
  Scenario: an egress-denied result asks the operator to /allow the domain
    Given an exec result that is egress-denied for npmjs.org on port 443
    When I map it to a hitl request
    Then the request carries domain npmjs.org and port 443
    And the error names the /allow npmjs.org:443 command
    And a non-egress result produces no hitl request

    @covered-by faraday.ensemble/request->boot-opts
  Scenario: a sandbox cell's mounts and resource keys map into boot opts and the pool execs over them
    Given a fresh policy context
    Given a fake sandbox pool with max-warm 1
    When I resolve boot options from a request with a mount at /data under tag data
    Then the boot opts carry mount host /data guest /mnt/data tag data
    And the boot opts carry cpu 2 as cpus and mem-mb 512 as memory-mib
    When I acquire the pool with the resolved boot options
    And I exec on the worker
    Then the exec returns the command output

    @covered-by faraday.ensemble.egress/egress-denied?
    @covered-by-writ faraday.ensemble-spec
    @covered-by-test faraday.ensemble-egress-test/egress-denied-detects-sinkhole-connect-failure
    @covered-by-test faraday.ensemble-egress-test/egress-denied-false-on-success-and-non-network
  Scenario: a sinkholed host's connection failure is classified as egress-denied
    Given an exec result whose curl failed to connect after 1 ms
    When I classify it as egress-denied
    Then it is egress-denied
    And a success or non-network failure is not egress-denied
