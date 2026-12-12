;; faraday.cells-surface-spec — the writ spec for the console's cells tab
;; (nc-4730, M8): the pure seams faraday.cells.surface ships. browse-rows
;; merges an index with the store into the rows the tab renders, and the
;; nodecode "Default updated" compare flow is proved here: file drift, the
;; cell's :up-to-date / :clean / :drifted state, and the Keep mine / Take new
;; resolution's action. The impure side (compare!/resolve-update! over a real
;; git repo — the hermetic round-trip) is proved by the tagged deftests in
;; cells/test/faraday/cells_surface_step_test.clj.
(ns faraday.cells-surface-spec
  (:require [faraday.cells.surface :as s]
            [writ.spec :refer [spec ann law]]))

(spec faraday.cells.surface {:require :tested})

(ann browse-rows [Any Any -> Any])
(ann file-drift? [Any -> Any])
(ann comparison-state [Any -> Any])
(ann resolution-problems [Any -> Any])
(ann resolve-update [Any -> Any])

;; ---- the fixtures ---------------------------------------------------------------------------

(def index
  "A marketplace index: hello at aaa, taskboard at bbb."
  [{:name "hello" :git "g1" :commit "aaa" :description "the demo"}
   {:name "taskboard" :git "g2" :commit "bbb" :description "tasks"}])

(def installed
  "The store: hello installed and enabled at its pin, local-only installed
but off, at a pin the index never heard of."
  [{:name "hello" :version "0.1.0" :sha "aaa" :enabled? true
    :description "the demo"}
   {:name "local-only" :version "0.2.0" :sha "ccc" :enabled? false}])

;; ---- browse rows -------------------------------------------------------------------------------

;; the rows merge both sides by name, sorted
(law rows-merge-index-and-store-by-name
  (= ["hello" "local-only" "taskboard"]
     (map :name (s/browse-rows index installed))))

;; an installed+enabled cell at its pin reads the whole surface
(law a-row-carries-every-surface-fact
  (let [r (first (filter #(= "hello" (:name %)) (s/browse-rows index installed)))]
    (and (true? (:installed? r))
         (true? (:enabled? r))
         (= "0.1.0" (:version r))
         (= "aaa" (:pinned r))
         (= "aaa" (:available r))
         (false? (:update? r))
         (= "the demo" (:description r)))))

;; an installed cell absent from the index never updates
(law an-installed-cell-absent-from-the-index-never-updates
  (let [r (first (filter #(= "local-only" (:name %)) (s/browse-rows index installed)))]
    (and (true? (:installed? r))
         (false? (:enabled? r))
         (= "ccc" (:pinned r))
         (nil? (:available r))
         (false? (:update? r)))))

;; a moved index flags the update, through the registry's own decision
(law a-moved-index-flags-the-update
  (let [r (first (filter #(= "taskboard" (:name %))
                         (s/browse-rows [{:name "taskboard" :commit "zzz"}]
                                        [{:name "taskboard" :sha "bbb"
                                          :enabled? true}]))) ]
    (and (= "bbb" (:pinned r))
         (= "zzz" (:available r))
         (true? (:update? r)))))

;; totality: stray inputs give no rows, never a crash
(law stray-inputs-give-no-rows
  (and (= [] (s/browse-rows nil nil))
       (= [] (s/browse-rows "stray" 42))
       (= [] (s/browse-rows [{:no-name true}] [{:no-name true}]))) )

;; ---- the Default-updated compare flow ----------------------------------------------------------

;; drift is text inequality, a missing side reading empty
(law file-drift-is-text-inequality
  (and (false? (s/file-drift? {:default "a" :local "a"}))
       (true? (s/file-drift? {:default "a" :local "b"}))
       (true? (s/file-drift? {:default "a"}))
       (true? (s/file-drift? {:local "a"}))
       (false? (s/file-drift? {:default "" :local ""}))))

;; no available commit: nothing to resolve, whatever the text
(law no-update-reads-up-to-date
  (= :up-to-date (s/comparison-state {:pinned "aaa"
                                      :files [{:default "a" :local "b"}]})))

;; the available commit equals the pin: same reading
(law available-equals-pinned-reads-up-to-date
  (= :up-to-date (s/comparison-state {:pinned "aaa" :available "aaa"
                                      :files [{:default "a" :local "b"}]})))

;; an update over matching text: clean, safe to take
(law a-clean-cell-is-safe-to-take
  (= :clean (s/comparison-state {:pinned "aaa" :available "bbb"
                                 :files [{:default "a" :local "a"}]})))

;; one drifted file among matching ones makes the cell drifted
(law any-drifted-file-makes-the-cell-drifted
  (= :drifted (s/comparison-state {:pinned "aaa" :available "bbb"
                                   :files [{:default "a" :local "a"}
                                           {:default "x" :local "y"}]})))

;; a file the default does not carry drifts against any local text
(law a-file-the-default-does-not-carry-drifts
  (= :drifted (s/comparison-state {:pinned "aaa" :available "bbb"
                                   :files [{:default nil :local "mine"}]})))

;; totality: stray comparison inputs degrade, never crash
(law stray-comparison-inputs-degrade
  (and (= :up-to-date (s/comparison-state nil))
       (= :clean (s/comparison-state {:pinned "a" :available "b"}))
       (= :clean (s/comparison-state {:pinned "a" :available "b"
                                      :files "stray"}))))

;; ---- the Keep mine / Take new resolution -------------------------------------------------------

;; only two resolutions exist
(law keep-mine-and-take-new-are-the-only-resolutions
  (and (= [] (s/resolution-problems :keep-mine))
       (= [] (s/resolution-problems :take-new))
       (= :bad-resolution (:problem (first (s/resolution-problems :whatever))))
       (= :bad-resolution (:problem (first (s/resolution-problems nil))))
       (= {:resolution :whatever}
          (:data (first (s/resolution-problems :whatever))))))

;; Keep mine: the local text stands, the cell stays at its pin
(law keep-mine-stays-at-the-pin
  (= {:action :stay :commit "aaa"}
     (s/resolve-update {:resolution :keep-mine
                        :pinned "aaa" :available "bbb"})))

;; Take new: the cell checks out the available commit
(law take-new-checks-out-the-available-commit
  (= {:action :checkout :commit "bbb"}
     (s/resolve-update {:resolution :take-new
                        :pinned "aaa" :available "bbb"})))

;; an invalid resolution takes no action
(law an-invalid-resolution-takes-no-action
  (= {:action :none}
     (s/resolve-update {:resolution :nope
                        :pinned "aaa" :available "bbb"})))

;; nothing new to take: Take new is a no-op, Keep mine still reads stay
(law take-new-on-an-up-to-date-cell-takes-no-action
  (= {:action :none}
     (s/resolve-update {:resolution :take-new
                        :pinned "aaa" :available "aaa"})))

;; and a stray resolution input is just :none, never a crash
(law stray-resolution-input-takes-no-action
  (= {:action :none} (s/resolve-update nil)))
