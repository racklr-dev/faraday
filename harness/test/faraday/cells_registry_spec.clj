;; faraday.cells-registry-spec — the writ spec for M7b (nc-98DE): the cell
;; registry's pure seams (faraday.cells.registry). A manifest is valid exactly
;; when it is a map carrying :name and :version and a map :provides; an index
;; is valid exactly when it carries :format 1 and a vector of entries each
;; carrying :name :git :commit; a slug collapses every run of characters
;; outside A-Za-z0-9._- to a single dash and its cache name is the slug with an
;; .edn suffix; a hook is clean exactly when it is a shipped *.sample; install
;; options are complete exactly when :git :commit :name are all present; and a
;; pin updates exactly when the index offers a differing commit. Every fn is
;; total on any input. The impure namespaces lean on these: validate-manifest!
;; and validate-index! throw over the problems, cache-file names from the slug,
;; no-hooks! and install!'s option check over the predicates, check-update over
;; the decision.
(ns faraday.cells-registry-spec
  (:require [faraday.cells.registry :as reg]
            [writ.spec :refer [spec ann law]]))

(spec faraday.cells.registry {:require :tested})

(ann manifest-problems [Any -> Any])
(ann manifest-valid? [Any -> Any])
(ann entry-problems [Any -> Any])
(ann index-problems [Any -> Any])
(ann index-valid? [Any -> Any])
(ann slug [Any -> Any])
(ann cache-file-name [Any -> Any])
(ann hook-ok? [Any -> Any])
(ann hooks-clean? [Any -> Any])
(ann install-opts-problems [Any -> Any])
(ann update-decision [Any Any -> Any])

;; ---- manifest validation ---------------------------------------------------------------

;; a well-formed manifest carries no problems
(law well-formed-manifest-has-no-problems
  (= [] (reg/manifest-problems {:name "demo-cell" :version "0.1.0"})))

;; a manifest without :name carries exactly the :name missing-key problem
(law missing-name-is-exactly-the-name-problem
  (= [{:problem :missing-key :data {:key :name}}]
     (reg/manifest-problems {:version "0.1.0"})))

;; a manifest without :version carries exactly the :version missing-key problem
(law missing-version-is-exactly-the-version-problem
  (= [{:problem :missing-key :data {:key :version}}]
     (reg/manifest-problems {:name "demo-cell"})))

;; both missing: the name problem comes first, then the version's
(law both-keys-missing-list-name-then-version
  (= [{:problem :missing-key :data {:key :name}}
      {:problem :missing-key :data {:key :version}}]
     (reg/manifest-problems {})))

;; a present but non-map :provides carries exactly the provides problem
(law bad-provides-is-exactly-the-provides-problem
  (= [{:problem :provides-not-a-map :data {:provides 42}}]
     (reg/manifest-problems {:name "demo-cell" :version "0.1.0" :provides 42})))

;; a non-map manifest carries exactly the not-a-map problem, on any stray input
(law stray-manifest-is-exactly-the-not-a-map-problem
  (let [ps (doall (map reg/manifest-problems [nil 42 "x" [:a]]))]
    (and (every? vector? ps)
         (every? (fn [v] (= :not-a-map (-> v first :problem))) ps))))

;; manifest-valid? is exactly the absence of problems
(law manifest-valid-is-exactly-the-absence-of-problems
  (let [good {:name "demo-cell" :version "0.1.0" :provides {:tools ["demo-cell/hello"]}}]
    (and (true? (reg/manifest-valid? good))
         (false? (reg/manifest-valid? {:version "0.1.0"}))
         (false? (reg/manifest-valid? {:name "demo-cell"}))
         (false? (reg/manifest-valid? {:name "demo-cell" :version "1" :provides 42}))
         (false? (reg/manifest-valid? 42)))))

;; ---- index validation ---------------------------------------------------------------------

;; a well-formed index carries no problems
(law well-formed-index-has-no-problems
  (= [] (reg/index-problems
         {:format 1
          :cells [{:name "demo-cell"
                   :git "https://github.com/racklr-dev/demo-cell"
                   :commit "0123456789abcdef0123456789abcdef01234567"}]})))

;; a format other than 1 carries exactly the bad-format problem
(law bad-format-is-exactly-the-format-problem
  (= [{:problem :bad-format :data {:format 2}}]
     (reg/index-problems {:format 2 :cells []})))

;; a :cells that is not a vector carries exactly the bad-cells problem
(law bad-cells-is-exactly-the-cells-problem
  (= [{:problem :bad-cells :data {:cells {:a 1}}}]
     (reg/index-problems {:format 1 :cells {:a 1}})))

;; a malformed entry carries exactly the bad-entry problem with the entry's own
(law bad-entry-carries-the-entry-problems
  (= [{:problem :bad-entry
       :data {:entry {:name "demo-cell" :git "https://example.com/demo-cell"}
              :problems [{:problem :missing-key :data {:key :commit}}]}}]
     (reg/index-problems
       {:format 1
        :cells [{:name "demo-cell" :git "https://example.com/demo-cell"}]})))

;; an index that is not a map carries exactly the not-a-map problem
(law stray-index-is-exactly-the-not-a-map-problem
  (= [{:problem :not-a-map :data {:index 42}}]
     (reg/index-problems 42)))

;; index-valid? is exactly the absence of problems
(law index-valid-is-exactly-the-absence-of-problems
  (let [good {:format 1
              :cells [{:name "demo-cell"
                       :git "https://github.com/racklr-dev/demo-cell"
                       :commit "0123456789abcdef0123456789abcdef01234567"}]}]
    (and (true? (reg/index-valid? good))
         (false? (reg/index-valid? {:format 2 :cells []}))
         (false? (reg/index-valid? {:format 1}))
         (false? (reg/index-valid? nil)))))

;; ---- slug and cache naming --------------------------------------------------------------------

;; every run of characters outside the safe set collapses to one dash
(law slug-collapses-unsafe-runs-to-one-dash
  (and (= "a-b" (reg/slug "a/b"))
       (= "https-github.com-x" (reg/slug "https://github.com/x"))
       (= "a-b" (reg/slug "a  b"))))

;; the safe characters survive untouched
(law slug-preserves-the-safe-characters
  (= "A_b.0-x_y" (reg/slug "A_b.0-x_y")))

;; a slug is total on stray input
(law slug-is-total-on-stray-input
  (and (= "" (reg/slug nil))
       (= "42" (reg/slug 42))
       (= "-x-" (reg/slug " x "))))

;; the cache name is the slug with an .edn suffix
(law cache-name-is-the-slug-plus-edn
  (and (= "x.edn" (reg/cache-file-name "x"))
       (= "a-b.edn" (reg/cache-file-name "a b"))
       (= "https-github.com-x.edn" (reg/cache-file-name "https://github.com/x"))))

;; ---- check predicates ------------------------------------------------------------------------------

;; only shipped samples are ok hooks
(law only-shipped-samples-are-ok
  (and (true? (reg/hook-ok? "pre-commit.sample"))
       (false? (reg/hook-ok? "pre-commit"))
       (false? (reg/hook-ok? "pre-commit.sampled"))
       (false? (reg/hook-ok? nil))))

;; clean hooks carry nothing but samples; stray input carries no hooks
(law hooks-clean-is-exactly-all-samples
  (and (true? (reg/hooks-clean? nil))
       (true? (reg/hooks-clean? []))
       (true? (reg/hooks-clean? ["apply-patch.sample" "post-commit.sample"]))
       (false? (reg/hooks-clean? ["apply-patch.sample" "post-commit"]))
       (true? (reg/hooks-clean? 42))))

;; install options are complete exactly when git, commit and name are present
(law complete-install-opts-have-no-problems
  (= [] (reg/install-opts-problems {:git "https://example.com/demo-cell"
                                    :commit "0123456789abcdef0123456789abcdef01234567"
                                    :name "demo-cell"})))

;; each missing or blank option carries exactly its missing-opt problem
(law each-blank-install-opt-carries-its-key
  (and (= [{:problem :missing-opt :data {:key :git}}]
           (reg/install-opts-problems {:commit "abc" :name "demo-cell"}))
         (= [{:problem :missing-opt :data {:key :name}}]
            (reg/install-opts-problems {:git "https://example.com/x" :commit "abc"}))
         (= [{:problem :not-a-map :data {:opts nil}}]
            (reg/install-opts-problems nil))))

;; ---- update decision ----------------------------------------------------------------------------------

;; a pin updates exactly when the index offers a differing commit
(law update-is-exactly-a-differing-available-commit
  (and (false? (reg/update-decision "aaa" "aaa"))
       (true? (reg/update-decision "aaa" "bbb"))
       (false? (reg/update-decision "aaa" nil))
       (true? (reg/update-decision nil "bbb"))))
