;; faraday.harness.flake-plan — relative-ref handling under writ.
(ns faraday.flake-plan-spec
  (:require [faraday.harness.flake-plan :as fp]))

(ann relative? [Any -> Any])
(ann split-output [Any -> Any])

(spec faraday.harness.flake-plan {:require :tested}

  (law relative-is-dot-prefixed
    (and (fp/relative? ".#default") (not (fp/relative? "github:x/y"))))

  (law split-output-splits-at-hash
    (= ["." "default"] (fp/split-output ".#default")))

  (law split-output-no-hash
    (= ["github:x/y" nil] (fp/split-output "github:x/y"))))
