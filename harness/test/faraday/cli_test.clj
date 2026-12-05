;; faraday.cli-test — the deftest proof for faraday.harness.cli's self-
;; documenting help: the command list is data, and the generated help mentions
;; every command (including serve), so the doc cannot drift from the dispatch.
(ns faraday.cli-test
  (:require [faraday.harness.cli :as cli]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]))

(deftest commands-include-serve
  (is (some #(= "serve" (:name %)) cli/commands)))

(deftest help-mentions-every-command
  (let [text (cli/help-text cli/commands)]
    (is (every? #(str/includes? text (:name %)) cli/commands))))

(deftest command-names-keeps-count-and-order
  (is (= (mapv :name cli/commands) (cli/command-names cli/commands))))
