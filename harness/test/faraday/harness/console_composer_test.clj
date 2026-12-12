;; faraday.harness.console-composer-test — pin M4 (nc-BD41): the composer leaf
;; (faraday.board.composer). The scenario proofs run on the harness classpath
;; against the pure leaf (where faraday.console does not resolve after M0): the
;; composer surfaces the tool approval with the draft and the attached context
;; riding through untouched, and resolving an approval settles the verdict with
;; the draft untouched. The handler-level proof (the door, the routes, the
;; render) is console/test/faraday/composer_test.clj (make test).
(ns faraday.harness.console-composer-test
  (:require [clojure.test :refer [deftest is]]
            [faraday.board.composer :as comp]))

(deftest surfaces-approval-and-attached-context
  (let [s (-> (comp/new-store)
              (comp/set-draft "c1" "draft text")
              (comp/attach "c1" :context "notes.md")
              (comp/request-approval "c1" {:tool "run_shell" :args {:argv ["ls"]}}))
        c (comp/composer s "c1")]
    (is (= {:tool "run_shell" :args {:argv ["ls"]} :status :pending} (:approval c))
        "the approval did not surface pending")
    (is (= "draft text" (:draft c))
        "the approval request did not keep the draft")
    (is (= [{:kind :context :path "notes.md"}] (:attachments c))
        "the attached context did not ride")))

(deftest resolving-an-approval-settles-the-composer
  (let [s (-> (comp/new-store)
              (comp/set-draft "c1" "hi")
              (comp/request-approval "c1" {:tool "run_shell"})
              (comp/resolve-approval "c1" :approved))
        c (comp/composer s "c1")]
    (is (= :approved (get-in c [:approval :status]))
        "the approval did not settle to the verdict")
    (is (= "hi" (:draft c))
        "settling the approval did not keep the draft")
    (is (= (comp/new-store) (comp/resolve-approval (comp/new-store) "c1" :approved))
        "resolving a chat with no approval was not a no-op")))
