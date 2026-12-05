;; faraday.cli-spec — the writ spec for faraday.harness.cli. States the CLI
;; self-documentation invariant: the generated help text mentions every command
;; in the commands data, so the doc can never drift from the command list.
(ns faraday.cli-spec
  (:require [faraday.harness.cli :as cli]
            [clojure.string :as str]
            [writ.spec :refer [spec ann law graph]]))

(spec faraday.harness.cli {:require :tested})

(ann command-names [(List Any) -> (List String)])
(ann help-text [(List Any) -> String])

(graph command-names
  {:states {:cmds (List Any), :names (List String)}
   :edges  {:cmds {[command-names] #{:names}}}})

;; the help text mentions every command's name
(law help-mentions-every-command
  (every? #(str/includes? (cli/help-text cli/commands) (:name %))
          cli/commands))

;; command-names keeps the count (one name per command)
(law command-names-keeps-count
  (= (count cli/commands) (count (cli/command-names cli/commands))))

;; every command has a name and a one-line summary (so help is never empty)
(law every-command-has-a-summary
  (every? #(and (string? (:name %)) (seq (:summary %)))
          cli/commands))

;; command-names preserves the order of the command list
(law command-names-preserves-order
  (= ["init" "project" "scope"] (cli/command-names (take 3 cli/commands))))

;; help-text has a fixed shape: it ends with a newline (so an impostor that
;; appends a character is rejected)
(law help-text-ends-with-a-newline
  (str/ends-with? (cli/help-text cli/commands) (str (char 10))))
