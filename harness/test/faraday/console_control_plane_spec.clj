;; faraday.console-control-plane-spec — the writ spec for M5's pure core: the
;; control-plane leaf (faraday.board.control-plane). The three read surfaces —
;; runs, sandboxes, settings — shape off the board's live model the way the web
;; app consumes them: the runs surface counts the rows and keeps them in board
;; order (non-map rows dropped), the sandboxes surface carries the pool counts
;; and the sandbox rows (zero counts when the pool is absent), the settings
;; surface carries the image, the default egress's id and the last notice.
;; Every surface function is total on any input (a stray board shapes empty
;; surfaces). The console only adapts Ring requests onto this
;; (faraday.console.control-plane); the surface is derived from the board
;; ratom, never stored.
(ns faraday.console-control-plane-spec
  (:require [faraday.board.control-plane :as cp]
            [writ.spec :refer [spec ann law refine graph]]))

(spec faraday.board.control-plane {:require :tested})

(ann runs-surface [Any -> Any])
(ann sandboxes-surface [Any -> Any])
(ann settings-surface [Any -> Any])
(ann surface [Any -> Any])

(refine Surface [m Any] (map? m))

(graph surface {})

;; ---- the runs surface -------------------------------------------------------------

;; the runs surface counts the rows and keeps them in board order
(law runs-surface-counts-and-keeps-the-rows
  (let [s (cp/runs-surface {:runs [{:agent "alice" :status "ok"}
                                   {:agent "bob" :status "denied"}]})]
    (and (= 2 (:count s))
         (= [{:agent "alice" :status "ok"} {:agent "bob" :status "denied"}]
            (:runs s)))))

;; a row that is not a map is dropped rather than shaped
(law runs-surface-drops-non-map-rows
  (let [s (cp/runs-surface {:runs [{:agent "alice"} "stray" 42]})]
    (and (= 1 (:count s))
         (= [{:agent "alice"}] (:runs s)))))

;; a board with no runs shapes an empty surface
(law runs-surface-of-a-board-without-runs-is-empty
  (= {:count 0 :runs []} (cp/runs-surface {})))

;; ---- the sandboxes surface -----------------------------------------------------------

;; the sandboxes surface carries the pool's counts and its sandbox rows
(law sandboxes-surface-carries-the-pool
  (let [s (cp/sandboxes-surface {:pool {:warm 1 :total 2 :snapshots 0
                                        :sandboxes [{:id "sb1" :state "warm"}]}})]
    (and (= 1 (:warm s))
         (= 2 (:total s))
         (= 0 (:snapshots s))
         (= [{:id "sb1" :state "warm"}] (:sandboxes s)))))

;; a pool that is not a map shapes zero counts and no sandboxes
(law sandboxes-surface-of-a-missing-pool-is-zero
  (= {:warm 0 :total 0 :snapshots 0 :sandboxes []} (cp/sandboxes-surface {:pool nil})))

;; a sandbox row that is not a map is dropped
(law sandboxes-surface-drops-non-map-rows
  (let [s (cp/sandboxes-surface {:pool {:sandboxes [{:id "sb1"} "stray"]}})]
    (= [{:id "sb1"}] (:sandboxes s))))

;; ---- the settings surface ---------------------------------------------------------------

;; the settings surface carries the image, the default egress's id, the notice
(law settings-surface-carries-the-defaults
  (let [s (cp/settings-surface {:image "alpine:3.20"
                                :egress [{:egress-id "egr_bad"}
                                         {:egress-id "egr_clean" :default true}]
                                :notice "hi"})]
    (and (= "alpine:3.20" (:image s))
         (= "egr_clean" (:egress s))
         (= "hi" (:notice s)))))

;; no egress marked default shapes no egress
(law settings-surface-without-a-default-egress-is-nil
  (= nil (:egress (cp/settings-surface {:egress [{:egress-id "egr_bad"}]}))))

;; ---- the whole surface + totality ---------------------------------------------------------

;; the surface combines the three reads
(law surface-combines-the-three-reads
  (let [b {:runs [{:agent "alice"}]
           :pool {:warm 1 :total 1 :snapshots 0 :sandboxes []}
           :image "img" :egress [{:egress-id "egr" :default true}] :notice nil}
        s (cp/surface b)]
    (and (= {:count 1 :runs [{:agent "alice"}]} (:runs s))
         (= {:warm 1 :total 1 :snapshots 0 :sandboxes []} (:sandboxes s))
         (= {:image "img" :egress "egr" :notice nil} (:settings s)))))

;; every surface is total on a stray input: nothing throws
(law runs-surface-is-total-on-a-stray-board
  (= {:count 0 :runs []} (cp/runs-surface {:nope 1})))

(law sandboxes-surface-is-total-on-a-stray-board
  (= {:warm 0 :total 0 :snapshots 0 :sandboxes []} (cp/sandboxes-surface nil)))

(law settings-surface-is-total-on-a-stray-board
  (= {:image nil :egress nil :notice nil} (cp/settings-surface "stray")))

(law surface-is-total-on-a-stray-board
  (= {:runs {:count 0 :runs []}
      :sandboxes {:warm 0 :total 0 :snapshots 0 :sandboxes []}
      :settings {:image nil :egress nil :notice nil}}
     (cp/surface 42)))

;; ---- the round trip the scenario names ----------------------------------------------------

;; the board-shaped map shapes the three reads the scenario names
(law a-board-shapes-the-three-reads
  (let [b {:runs [{:agent "alice" :tool "run_shell" :argv "ls" :status "ok"}]
           :pool {:warm 1 :total 2 :snapshots 0 :sandboxes [{:id "sb1" :state "warm"}]}
           :image "alpine:3.20"
           :egress [{:egress-id "egr_clean" :default true} {:egress-id "egr_bad"}]
           :notice nil}
        s (cp/surface b)]
    (and (= {:count 1 :runs [{:agent "alice" :tool "run_shell" :argv "ls" :status "ok"}]}
            (:runs s))
         (= {:warm 1 :total 2 :snapshots 0 :sandboxes [{:id "sb1" :state "warm"}]}
            (:sandboxes s))
         (= {:image "alpine:3.20" :egress "egr_clean" :notice nil}
            (:settings s)))))
