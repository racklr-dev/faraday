;; faraday.harness.console-control-plane-test — pin M5 (nc-6973): the
;; control-plane leaf (faraday.board.control-plane). The scenario proofs run on
;; the harness classpath against the pure leaf (where faraday.console does not
;; resolve after M0): the three read surfaces shape off a board-shaped map, and
;; each surface is total on a stray board. The handler-level proof (the
;; /api/ endpoints, the EDN body, the open reads) is
;; console/test/faraday/control_plane_test.clj (make test).
(ns faraday.harness.console-control-plane-test
  (:require [clojure.test :refer [deftest is]]
            [faraday.board.control-plane :as cp]))

(def board
  {:runs [{:agent "alice" :tool "run_shell" :argv "ls" :status "ok"}]
   :pool {:warm 1 :total 2 :snapshots 0 :sandboxes [{:id "sb1" :state "warm"}]}
   :image "alpine:3.20"
   :egress [{:egress-id "egr_clean" :default true} {:egress-id "egr_bad"}]
   :notice nil})

(deftest surfaces-shape-the-three-reads
  (let [s (cp/surface board)]
    (is (= {:count 1 :runs [{:agent "alice" :tool "run_shell" :argv "ls" :status "ok"}]}
           (:runs s))
        "the runs surface did not shape")
    (is (= {:warm 1 :total 2 :snapshots 0 :sandboxes [{:id "sb1" :state "warm"}]}
           (:sandboxes s))
        "the sandboxes surface did not shape")
    (is (= {:image "alpine:3.20" :egress "egr_clean" :notice nil}
           (:settings s))
        "the settings surface did not shape")))

(deftest surfaces-are-total-on-stray-inputs
  (is (= {:count 0 :runs []} (cp/runs-surface {:nope 1}))
      "a stray board did not shape an empty runs surface")
  (is (= {:warm 0 :total 0 :snapshots 0 :sandboxes []} (cp/sandboxes-surface nil))
      "a stray pool did not shape zero counts")
  (is (= {:image nil :egress nil :notice nil} (cp/settings-surface "stray"))
      "a stray board did not shape empty settings")
  (is (= {:runs {:count 0 :runs []}
          :sandboxes {:warm 0 :total 0 :snapshots 0 :sandboxes []}
          :settings {:image nil :egress nil :notice nil}}
         (cp/surface 42))
      "the whole surface was not total on a stray board"))

(let [s (clojure.test/run-tests 'faraday.harness.console-control-plane-test)]
  (when-not (zero? (+ (:fail s) (:error s))) (System/exit 1)))
