(ns faraday.harness.cells-registry-test
  "Hermetic laws for the cell registry's pure seams (M7b, nc-98DE):
faraday.cells.registry pins the manifest/index validation, slug/cache naming,
hook and install-option predicates, and the update decision that
faraday.cells, faraday.cells.hub and faraday.cells.install lean on. The full
law set is writ-proven by harness/test/faraday/cells_registry_spec.clj; the
impure side's proofs are cells/test/faraday/cells_test.clj."
  (:require [clojure.test :refer [deftest is testing]]
            [faraday.cells.registry :as reg]))

(deftest manifests-and-indexes-validate-total
  (testing "a well-formed manifest carries no problems and validates"
    (let [m {:name "demo-cell" :version "0.1.0" :provides {:tools ["demo-cell/hello"]}}]
      (is (= [] (reg/manifest-problems m)))
      (is (true? (reg/manifest-valid? m)))))
  (testing "each manifest defect carries exactly its problem"
    (is (= [{:problem :missing-key :data {:key :name}}]
           (reg/manifest-problems {:version "0.1.0"})))
    (is (= [{:problem :missing-key :data {:key :version}}]
           (reg/manifest-problems {:name "demo-cell"})))
    (is (= [{:problem :provides-not-a-map :data {:provides 42}}]
           (reg/manifest-problems {:name "demo-cell" :version "1" :provides 42})))
    (is (= [{:problem :not-a-map :data {:manifest 42}}]
           (reg/manifest-problems 42)))
    (is (false? (reg/manifest-valid? {:version "0.1.0"}))))
  (testing "a well-formed index carries no problems; each defect its own"
    (let [good {:format 1
                :cells [{:name "demo-cell"
                         :git "https://github.com/racklr-dev/demo-cell"
                         :commit "0123456789abcdef0123456789abcdef01234567"}]}]
      (is (= [] (reg/index-problems good)))
      (is (true? (reg/index-valid? good))))
    (is (= [{:problem :bad-format :data {:format 2}}]
           (reg/index-problems {:format 2 :cells []})))
    (is (= [{:problem :bad-cells :data {:cells nil}}]
           (reg/index-problems {:format 1})))
    (is (= [{:problem :bad-entry
             :data {:entry {:name "demo-cell" :git "https://example.com/x"}
                    :problems [{:problem :missing-key :data {:key :commit}}]}}]
           (reg/index-problems {:format 1
                                :cells [{:name "demo-cell" :git "https://example.com/x"}]})))
    (is (false? (reg/index-valid? nil)))))

(deftest slugs-hooks-and-update-decisions-are-safe
  (testing "a slug collapses unsafe runs and preserves the safe characters"
    (is (= "https-github.com-x" (reg/slug "https://github.com/x")))
    (is (= "a-b" (reg/slug "a  b")))
    (is (= "A_b.0-x_y" (reg/slug "A_b.0-x_y")))
    (is (= "" (reg/slug nil))))
  (testing "the cache name is the slug plus .edn"
    (is (= "a-b.edn" (reg/cache-file-name "a b"))))
  (testing "only shipped samples are ok hooks; stray input carries no hooks"
    (is (true? (reg/hook-ok? "pre-commit.sample")))
    (is (false? (reg/hook-ok? "pre-commit")))
    (is (true? (reg/hooks-clean? ["apply-patch.sample" "post-commit.sample"])))
    (is (false? (reg/hooks-clean? ["apply-patch.sample" "post-commit"])))
    (is (true? (reg/hooks-clean? nil))))
  (testing "install options are complete exactly when git, commit and name are"
    (is (= [] (reg/install-opts-problems
               {:git "https://example.com/demo-cell"
                :commit "0123456789abcdef0123456789abcdef01234567"
                :name "demo-cell"})))
    (is (= [{:problem :missing-opt :data {:key :git}}]
           (reg/install-opts-problems {:commit "abc" :name "demo-cell"})))
    (is (= [{:problem :not-a-map :data {:opts nil}}]
           (reg/install-opts-problems nil))))
  (testing "a pin updates exactly when the index offers a differing commit"
    (is (false? (reg/update-decision "aaa" "aaa")))
    (is (true? (reg/update-decision "aaa" "bbb")))
    (is (false? (reg/update-decision "aaa" nil)))
    (is (true? (reg/update-decision nil "bbb")))))

(let [s (clojure.test/run-tests 'faraday.harness.cells-registry-test)]
  (when-not (zero? (+ (:fail s) (:error s)))
    (System/exit 1)))
