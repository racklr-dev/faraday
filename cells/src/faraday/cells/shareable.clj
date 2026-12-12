(ns faraday.cells.shareable
  "The first shareable cell (nc-ADBB): faraday.harness.taskboard's pure
  core, extracted into the taskboard cell - the canonical source as data.
  The repo racklr-dev/faraday-cell-taskboard holds exactly these files
  (repo-files), byte for byte, so code and repo never drift: publishing
  means writing repo-files out and pinning the commit in `entry`. The
  manifest passes faraday.cells.registry's gate; the entry passes
  index-problems. The hermetic steps build a repo from repo-files and
  install it through the real faraday.cells.hub
  (spec/cells_first_shareable.feature); the laws are writ-proven by
  faraday.cells-shareable-spec."
  {:author "racklr"}
  (:require [clojure.edn :as edn]
            [faraday.cells.registry :as registry]))

(def manifest
  "The cell's :faraday/cell manifest - the :faraday/cell section of
  deps-text, as data for the gate checks."
  {:name "taskboard", :version "0.1.0", :description "The taskboard cell - /task parsing and kanban rows, extracted from the harness (the first shareable cell).", :license "EPL-2.0", :min-runtime "0.8.32", :provides {:tools ["taskboard/parse-task" "taskboard/render-board" "taskboard/show-task"]}})

(def deps-text
  "The exact text of the repo's deps.edn."
  "{:paths [\"src\" \"test\"]\n :deps {}\n :faraday/cell {:name \"taskboard\"\n                :version \"0.1.0\"\n                :description \"The taskboard cell - /task parsing and kanban rows, extracted from the harness (the first shareable cell).\"\n                :license \"EPL-2.0\"\n                :min-runtime \"0.8.32\"\n                :provides {:tools [\"taskboard/parse-task\"\n                                   \"taskboard/render-board\"\n                                   \"taskboard/show-task\"]}}}\n")

(def src-text
  "The exact text of the repo's src/taskboard.clj."
  "(ns taskboard\n  \"The taskboard cell: /task rest-text parsing and kanban row rendering,\n  extracted from faraday.harness.taskboard - the first shareable cell\n  (nc-ADBB). The pure core is the harness's own: the canonical board columns,\n  the /task parser, and the row renderers, republished as a cell so any store\n  can install it from faraday-marketplace and the loader can register its\n  tools: taskboard/parse-task, taskboard/render-board, taskboard/show-task.\"\n  (:require [clojure.string :as str]))\n\n(def task-board-statuses\n  \"The canonical board columns, in order, for /board and the boot context.\"\n  [\"open\" \"in_progress\" \"blocked\" \"done\" \"cancelled\"])\n\n(defn parse-task-line\n  \"Parse the /task rest text into {:sub .. :positional [..] :flags {..}}.\n  --k v and --k=v are collected as keyword flags (the task flag set: priority,\n  scope, body, status, epic, assignee, dedup-key); bare tokens accumulate, the\n  first being the subcommand. A blank line -> :sub nil (the shell defaults it\n  to list). Pure, so tests pin the flag/positional split.\"\n  [line]\n  (let [line (str/trim (str line))]\n    (if (str/blank? line)\n      {:sub nil :positional [] :flags {}}\n      (loop [tokens (str/split line #\"\\s+\")\n             pos []\n             flags {}]\n        (if (empty? tokens)\n          {:sub (first pos) :positional (vec (rest pos)) :flags flags}\n          (let [t (first tokens)\n                more (next tokens)]\n            (cond\n              (and (str/starts-with? t \"--\") (str/includes? t \"=\"))\n              (let [[k v] (str/split (subs t 2) #\"=\" 2)]\n                (recur more pos (assoc flags (keyword k) v)))\n\n              (str/starts-with? t \"--\")\n              (let [k (keyword (subs t 2))]\n                (if (seq more)\n                  (recur (next more) pos (assoc flags k (first more)))\n                  (recur more pos (assoc flags k true))))\n\n              :else\n              (recur more (conj pos t) flags))))))))\n\n(defn task-row\n  \"One task as a dialog row: the title labels the row; the value carries the\n  id, priority and status. Pure over the task map.\"\n  [t]\n  {:label (str (:title t))\n   :value (str (:id t) \"  [\" (or (:priority t) \"normal\") \"]  \" (or (:status t) \"\"))\n   :task-id (:id t)})\n\n(defn board-rows\n  \"Dialog rows for /board: every task in canonical column order, so the sheet\n  reads as a kanban grouped by status. Pure over the task list.\"\n  [tasks]\n  (let [order (zipmap task-board-statuses (range))]\n    (->> tasks\n         (sort-by (fn [t] [(get order (:status t) 99) (or (:priority t) \"normal\") (:title t)]))\n         (mapv task-row))))\n\n(defn task-detail-rows\n  \"Dialog rows for /task show: one row per key field, body/manifest clipped.\n  Pure over the task map.\"\n  [t]\n  (let [clip (fn [s n] (let [s (str s)] (if (> (count s) n) (str (subs s 0 n) \"…\") s)))]\n    (vec\n     (concat\n      [{:label \"id\" :value (str (:id t))}\n       {:label \"title\" :value (str (:title t))}\n       {:label \"status\" :value (str (:status t))}\n       {:label \"priority\" :value (str (:priority t))}]\n      (when (:scope_id t) [{:label \"scope\" :value (str (:scope_id t))}])\n      (when (:epic_id t) [{:label \"epic\" :value (str (:epic_id t))}])\n      (when (:assignee t) [{:label \"assignee\" :value (str (:assignee t))}])\n      (when (seq (str (:body t))) [{:label \"body\" :value (clip (:body t) 64)}])\n      (when (:manifest t) [{:label \"manifest\" :value (clip (pr-str (:manifest t)) 64)}])))))\n\n;; -- tools (the cell's provides) -------------------------------------------------\n;; Each tool takes the args map the loader hands it and answers with the pure\n;; core's own value; faraday.harness.tools renders the result as stdout.\n\n(defn parse-task\n  \"taskboard/parse-task: parse a /task rest line. Args {:line s} -> the\n  parsed {:sub :positional :flags} map.\"\n  [args]\n  (parse-task-line (:line args)))\n\n(defn render-board\n  \"taskboard/render-board: render tasks as kanban rows. Args {:tasks [..]} ->\n  the rows in canonical column order.\"\n  [args]\n  (board-rows (vec (:tasks args))))\n\n(defn show-task\n  \"taskboard/show-task: one task's detail rows. Args {:task {..}} -> the\n  detail rows, body and manifest clipped.\"\n  [args]\n  (task-detail-rows (:task args)))\n")

(def test-text
  "The exact text of the repo's test/taskboard_test.clj."
  "(ns taskboard-test\n  \"The taskboard cell's own tests: every provide (taskboard/parse-task,\n  taskboard/render-board, taskboard/show-task) driven over the pure core's\n  contracts - the /task flag split, the blank line, the kanban ordering, the\n  clipped detail rows. Run from the cell repo: jolt run test/taskboard_test.clj\n  (deps.edn's :paths puts src on the classpath). Faraday installs this file\n  with the cell and runs it from the installed store (the shareable step test),\n  so the cell travels with its own passing tests.\"\n  (:require [clojure.string :as str]\n            [clojure.test :refer [deftest is testing]]\n            [taskboard :as tb]))\n\n(deftest parse-task-splits-sub-positional-and-flags\n  (testing \"--k v and --k=v collect as keyword flags; bare tokens accumulate\"\n    (is (= {:sub \"add\" :positional [\"foo\" \"bar\"]\n            :flags {:priority \"high\" :scope \"s1\"}}\n           (tb/parse-task {:line \"add foo bar --priority high --scope=s1\"})))))\n\n(deftest parse-task-blank-line-parses-to-nil-sub\n  (testing \"a blank line parses to :sub nil - the shell defaults it to list\"\n    (is (= {:sub nil :positional [] :flags {}} (tb/parse-task {:line \"\"})))))\n\n(deftest parse-task-bare-flag-gets-true\n  (testing \"a --k with no value collects true\"\n    (is (= {:sub \"rm\" :positional [\"nc-1\"] :flags {:force true}}\n           (tb/parse-task {:line \"rm nc-1 --force\"})))))\n\n(deftest render-board-orders-rows-by-canonical-status\n  (testing \"rows come back in canonical column order: open before done\"\n    (let [rows (tb/render-board {:tasks [{:id \"b\" :title \"z\" :status \"done\"}\n                                         {:id \"a\" :title \"y\" :status \"open\"}]})]\n      (is (= [\"a\" \"b\"] (mapv :task-id rows)))\n      (is (= \"a  [normal]  open\" (:value (first rows)))))))\n\n(deftest render-board-defaults-priority-and-status\n  (testing \"a task without priority or status renders the defaults\"\n    (let [rows (tb/render-board {:tasks [{:id \"c\" :title \"w\"}]})]\n      (is (= \"c  [normal]  \" (:value (first rows)))))))\n\n(deftest show-task-rows-carry-key-fields\n  (testing \"detail rows lead with id/title/status/priority\"\n    (let [rows (tb/show-task {:task {:id \"nc-1\" :title \"t\" :status \"open\"\n                                     :priority \"high\"}})]\n      (is (= [\"id\" \"title\" \"status\" \"priority\"] (mapv :label rows)))\n      (is (= \"high\" (:value (nth rows 3)))))))\n\n(deftest show-task-clips-a-long-body\n  (testing \"a body over 64 chars clips with an ellipsis\"\n    (let [rows (tb/show-task {:task {:id \"nc-2\" :title \"t\"\n                                     :body (apply str (repeat 100 \"x\"))}})\n          body-row (first (filter #(= \"body\" (:label %)) rows))]\n      (is (some? body-row))\n      (is (str/ends-with? (:value body-row) \"…\"))\n      (is (= 65 (count (:value body-row)))))))\n\n(let [s (clojure.test/run-tests 'taskboard-test)]\n  (when-not (zero? (+ (:fail s) (:error s)))\n    (System/exit 1)))\n")

(def feature-text
  "The exact text of the repo's feature/taskboard.feature."
  "# The taskboard cell's own feature: every provide driven. A store installs the\n# cell from faraday-marketplace; the loader registers taskboard/parse-task,\n# taskboard/render-board and taskboard/show-task from the cell's src. The\n# executable proof is test/taskboard_test.clj (same repo), which faraday runs\n# from the installed store.\n\nFeature: taskboard cell provides: /task parsing and kanban rows\n\n    Scenario: parse-task splits a /task rest line\n      Given the rest line \"add foo bar --priority high --scope=s1\"\n      When taskboard/parse-task runs over it\n      Then the result is {:sub \"add\" :positional [\"foo\" \"bar\"] :flags {:priority \"high\" :scope \"s1\"}}\n\n    Scenario: render-board orders rows by canonical status\n      Given tasks [{\"id\" \"b\" \"status\" \"done\"} {\"id\" \"a\" \"status\" \"open\"}]\n      When taskboard/render-board runs over them\n      Then the rows come back in order [a b] - open before done\n\n    Scenario: show-task clips a long body\n      Given a task whose body is 100 characters long\n      When taskboard/show-task runs over it\n      Then the body row ends with an ellipsis\n")

(def readme-text
  "The exact text of the repo's README.md."
  "# faraday-cell-taskboard\n\nThe taskboard cell - the first shareable cell extracted from faraday\n([nc-ADBB](https://github.com/racklr-dev/faraday)). The pure core is\n`faraday.harness.taskboard`'s: the canonical board columns, the `/task`\nrest-text parser, and the kanban row renderers, republished as a cell so any\nstore can install it from faraday-marketplace and the loader can register its\ntools.\n\n## What it provides\n\n| tool | args | answers |\n| --- | --- | --- |\n| `taskboard/parse-task` | `{:line s}` | the `/task` rest text parsed: `{:sub :positional :flags}` |\n| `taskboard/render-board` | `{:tasks [..]}` | dialog rows in canonical column order |\n| `taskboard/show-task` | `{:task {..}}` | one task's detail rows, body and manifest clipped |\n\nThe extracted contract is faraday's committed `faraday.harness.taskboard`\n(the five canonical statuses; later harness-local edits do not travel with the\ncell).\n\n## Files\n\n- `src/taskboard.clj` - the pure core plus the three tool wrappers.\n- `test/taskboard_test.clj` - the cell's own tests: every provide driven. Run\n  from this repo: `jolt run test/taskboard_test.clj` (`:paths [\"src\"]` puts\n  the source on the classpath). Faraday installs this file with the cell and\n  runs it from the installed store, so the cell travels with its own passing\n  tests.\n- `feature/taskboard.feature` - the provides' scenarios (the executable proof\n  is the test file).\n\n## Publish\n\nPush the repo, then add an entry to faraday-marketplace's `cells.edn` pinned\nat the full sha - see that repo's README for the entry schema. Faraday's\ncanonical source for this cell lives in `faraday.cells.shareable`; the repo is\ngenerated from it, so code and repo never drift.\n")

(def repo-files
  "The cell repo's files, path -> exact text. The repo is generated from
  this map; nothing in it lives only in the repo."
  {"deps.edn" deps-text
   "src/taskboard.clj" src-text
   "test/taskboard_test.clj" test-text
   "feature/taskboard.feature" feature-text
   "README.md" readme-text})

(def entry
  "The marketplace index entry, pinned at the repo's published commit."
  {:name "taskboard", :git "git@github.com:racklr-dev/faraday-cell-taskboard.git", :commit "95607b77f4192f362d2990802dfbe4e010e24d1d", :description "The taskboard cell - /task parsing and kanban rows, extracted from the harness (the first shareable cell).", :license "EPL-2.0", :category "productivity"})

(defn tool-names
  "The cell's provides: the tool names the loader registers, in manifest
  order."
  []
  (vec (get-in manifest [:provides :tools])))

(defn repo-paths
  "The repo's file paths, sorted."
  []
  (sort (keys repo-files)))

(defn entry-valid?
  "True when the entry passes the registry's index gate - the gate every
  published index entry passes."
  []
  (registry/index-valid? {:format 1 :cells [entry]}))

(defn manifest-valid?
  "True when the manifest passes the registry's manifest gate."
  []
  (empty? (registry/manifest-problems manifest)))

(defn deps-manifest
  "The manifest parsed back out of deps-text - the drift check between the
  data and the shipped deps.edn text."
  []
  (get (edn/read-string deps-text) :faraday/cell))
