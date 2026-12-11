;; faraday-harness tools test: the chat's non-shell tools (taskboard/scope/hook)
;; dispatch against a real harness DB. Hermetic: temp dir, no network, no KVM.
(ns faraday.tools-test
  (:require [faraday.harness.tools :as tools]
            [faraday.harness :as h]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(defn check-true [label got] (check label true got))

(def root (str (System/getProperty "java.io.tmpdir") "/faraday-tools-" (System/nanoTime)))
(.mkdirs (java.io.File. root))

(def hd (tools/open root))
(def p (h/project-add! hd {:root-path root :name "t" :default-manifest "default"}))
(h/scope-add! hd {:project-id (:id p) :rel-path "src" :is-root false})

(defn call [name & [args]] (tools/dispatch hd root nil name (or args {})))

(check "board starts empty"
       "stale = open/in_progress idle >= 14d (move them to backlog)\nopen (0)\nin_progress (0)\nblocked (0)\nbacklog (0)\ndone (0)\ncancelled (0)"
       (:stdout (call "board")))

(def added (call "task_add" {:title "wire tools into chat" :priority "high" :scope "src"}))
(check "task_add ok" :ok (:status added))
(def tid (subs (:stdout added) (count "added ")))
(check "task_add returns id" true (str/starts-with? tid "faraday-"))

(let [r (call "task_list")]
  (check "task_list shows the task" true (str/includes? (:stdout r) "wire tools into chat")))

(let [r (call "task_set_status" {:id tid :status "in_progress"})]
  (check "task_set_status ok" :ok (:status r))
  (check "task_set_status moved" true (str/includes? (:stdout r) "in_progress")))

(check-true "scope_list shows src" (str/includes? (:stdout (call "scope_list")) "src"))

(let [r (call "hooks_for" {:rel-path "src"})]
  (check "hooks_for ok" :ok (:status r))
  (check-true "hooks_for empty vector" (str/includes? (:stdout r) ":hooks-vector []")))

(check "unknown tool errors" :error (:status (call "nope")))

;; -- UC1: dispatch validates args against the per-tool JSON schema ------------
(let [r (call "task_add" {})]
  (check "task_add without title is refused" :error (:status r))
  (check-true "task_add refusal names the missing field"
              (str/includes? (:error r) "missing-required")))

(let [r (call "task_show" {:id 42})]
  (check "task_show with a non-string id is refused" :error (:status r))
  (check-true "task_show refusal names the type mismatch"
              (str/includes? (:error r) "type-mismatch")))

(let [r (call "hooks_for" {})]
  (check "hooks_for without rel-path still resolves the root scope" :ok (:status r)))

;; -- UC1 sweep: validate-tool-args (the file tools' shared gate) -------------
(check "validate-tool-args passes valid read_file"
       nil (tools/validate-tool-args "read_file" {:path "notes.txt"}))

(let [r (tools/validate-tool-args "read_file" {})]
  (check "validate-tool-args refuses read_file without :path" :error (:status r))
  (check-true "validate-tool-args names the missing field"
              (str/includes? (:error r) "missing-required")))

(let [r (tools/validate-tool-args "grep" {:pattern 42})]
  (check "validate-tool-args refuses grep with a non-string :pattern" :error (:status r))
  (check-true "validate-tool-args names the type mismatch"
              (str/includes? (:error r) "type-mismatch")))

(check "validate-tool-args passes an unknown tool (no schema)"
       nil (tools/validate-tool-args "no_such_tool" {}))

(let [tp (tools/tool-prompt)]
  (check-true "prompt lists run_shell" (str/includes? tp "run_shell"))
  (check-true "prompt lists board" (str/includes? tp "board"))
  (check-true "prompt lists task_add" (str/includes? tp "task_add"))
  (check-true "prompt lists run_jolt" (str/includes? tp "run_jolt"))
  (check-true "prompt lists snapshot" (str/includes? tp "snapshot"))
  (check-true "prompt lists restore" (str/includes? tp "restore")))

(check-true "snapshot and restore are read-only tools"
            (and (contains? tools/read-only-tools "snapshot")
                 (contains? tools/read-only-tools "restore")))
(check-true "openai-tools carries snapshot and restore"
            (let [names (set (map (comp :name :function) (tools/openai-tools)))]
              (and (contains? names "snapshot") (contains? names "restore"))))

(check-true "run-code-tool? knows run_jolt" (tools/run-code-tool? "run_jolt"))
(check "run-code-tool? rejects run_shell" false (tools/run-code-tool? "run_shell"))

(let [{:keys [argv path]} (tools/run-code-argv "run_jolt" "(println 1)" root)]
  (check "run-code-argv runs jolt on the scratch file" ["jolt" "run" path] argv)
  (check-true "run-code-argv writes a .clj file" (str/ends-with? path ".clj"))
  (check-true "run-code-argv file exists" (.isFile (java.io.File. path)))
  (check-true "run-code-argv file holds the code" (str/includes? (slurp path) "(println 1)")))

(let [a (:path (tools/run-code-argv "run_jolt" "(println 1)" root))
      b (:path (tools/run-code-argv "run_jolt" "(println 2)" root))]
  (check "run-code-argv names each call uniquely" false (= a b)))

(let [lp (tools/language-prompt)]
  (check-true "language prompt names run_jolt" (str/includes? lp "run_jolt"))
  (check-true "language prompt says where it runs" (str/includes? lp "project root"))
  (check-true "language prompt says when to prefer it" (str/includes? lp "Prefer run_jolt")))

(let [ots (tools/openai-tools)]
  (check-true "openai tools include run_jolt"
              (boolean (some #(= "run_jolt" (get-in % [:function :name])) ots))))

;; -- structured file tools (read_file / edit_file / write_file) --------------
(let [nl (str (char 10))]
  (let [f "notes.txt"
        _ (spit (str root "/" f) (str "alpha" nl "beta" nl "gamma" nl "delta" nl))]
    (check "read_file whole file" (str "alpha" nl "beta" nl "gamma" nl "delta") (:stdout (tools/read-file root {:path f})))
    (check "read_file line range" (str "beta" nl "gamma") (:stdout (tools/read-file root {:path f :start 2 :end 3})))
    (check "read_file read-only progress" false (:progress? (tools/read-file root {:path f})))
    (check "read_file missing errors" :error (:status (tools/read-file root {:path "nope.txt"})))))

(let [f "edit.txt"
      _ (spit (str root "/" f) "hello world")]
  (let [r (tools/edit-file root {:path f :old "world" :new "there"})]
    (check "edit_file ok" :ok (:status r))
    (check "edit_file content" "hello there" (slurp (str root "/" f)))
    (check "edit_file progress" true (:progress? r))))

(let [f "dup.txt"
      _ (spit (str root "/" f) "x x x")]
  (check "edit_file non-unique errors" :error (:status (tools/edit-file root {:path f :old "x" :new "y"}))))

(let [f "absent.txt"
      _ (spit (str root "/" f) "abc")]
  (check "edit_file missing old errors" :error (:status (tools/edit-file root {:path f :old "zzz" :new "y"}))))

(let [r (tools/write-file root {:path "sub/dir/out.txt" :content "payload"})]
  (check "write_file ok" :ok (:status r))
  (check-true "write_file creates parents" (.isFile (java.io.File. (str root "/sub/dir/out.txt"))))
  (check "write_file content" "payload" (slurp (str root "/sub/dir/out.txt"))))

(check-true "read_file is read-only" (contains? tools/read-only-tools "read_file"))

(let [ots (tools/openai-tools)]
  (check-true "openai tools include read_file" (boolean (some #(= "read_file" (get-in % [:function :name])) ots)))
  (check-true "openai tools include edit_file" (boolean (some #(= "edit_file" (get-in % [:function :name])) ots)))
  (check-true "openai tools include write_file" (boolean (some #(= "write_file" (get-in % [:function :name])) ots))))

(let [tp (tools/tool-prompt)]
  (check-true "prompt lists read_file" (str/includes? tp "read_file"))
  (check-true "prompt lists edit_file" (str/includes? tp "edit_file"))
  (check-true "prompt lists write_file" (str/includes? tp "write_file")))

;; -- grep / outline (file scoping) --------------------------------------------
(let [f "foo.clj"
      _ (spit (str root "/" f) "(ns foo.core)\n\n(defn bar [x] (+ x 1))\n(def ^:private answer 42)\n")]
  (let [r (tools/outline root {:path f})]
    (check "outline ok" :ok (:status r))
    (check-true "outline names the defn" (str/includes? (:stdout r) "bar"))
    (check-true "outline names the metadata'd def" (str/includes? (:stdout r) "answer"))
    (check-true "outline drops ^metadata from the name" (not (str/includes? (:stdout r) "^:private"))))
  (let [r (tools/grep root {:pattern "defn bar" :path f})]
    (check "grep ok" :ok (:status r))
    (check-true "grep finds the defn with a line number" (str/includes? (:stdout r) "bar"))
    (check-true "grep reports path:line" (boolean (re-find #"foo\.clj:\d+:" (:stdout r))))))

(check-true "grep is read-only" (contains? tools/read-only-tools "grep"))
(check-true "outline is read-only" (contains? tools/read-only-tools "outline"))

(let [ots (tools/openai-tools)]
  (check-true "openai tools include grep" (boolean (some #(= "grep" (get-in % [:function :name])) ots)))
  (check-true "openai tools include outline" (boolean (some #(= "outline" (get-in % [:function :name])) ots))))

(let [tp (tools/tool-prompt)]
  (check-true "prompt lists grep" (str/includes? tp "grep"))
  (check-true "prompt lists outline" (str/includes? tp "outline")))

(println "ALL TOOLS TESTS PASSED")

(deftest spawn-tool
  "Spawn is an agent action, not a tool: the registry carries no tool named
  spawn, so fan-out is reached through the agent's spawn action and the
  scheduler rather than through a tool call."
  (let [names (set (map :name tools/tool-specs))]
    (is (not (contains? names "spawn")))
    (is (contains? names "run_shell"))
    (is (contains? names "run_jolt"))))

(let [s (clojure.test/run-tests 'faraday.tools-test)]
  (when-not (zero? (+ (:fail s 0) (:error s 0))) (System/exit 1)))
