;; faraday-harness chat test: word-wrap, build-messages/format-tool-result/
;; parse-action, and the agentic component mounted headlessly (in-memory screen,
;; injected :call/:exec) — a user message runs a tool, the transcript shows the
;; tool call, its result, and the final answer, and the draft clears.
;; Run: cd harness && jolt run test/faraday/chat_test.clj
(ns faraday.chat-test
  (:require [faraday.harness :as h]
            [faraday.harness.bootstrap :as bootstrap]
            [faraday.harness.app :as app]
            [faraday.harness.render :as render]
            [faraday.harness.exec :as exec]
            [faraday.harness.taskboard :as taskboard]
            [faraday.harness.turn :as turn]
            [faraday.harness.session :as session]
            [faraday.harness.guard :as guard]
            [faraday.harness.tools :as tools]
            [faraday.ledger :as ledger]
            [faraday.memo :as memo]
            [faraday.memory :as memory]
            [clojure.string :as str]
            [glimmer.core :as ui]
            [glimmer-tui.core :as tui]
            [glimmer-tui.screen :as scr]
            [glimmer-tui.widget :as w]))

(do (require (quote jolt.host)) (jolt.host/agent-threads-daemon!))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

;; -- word-wrap ----------------------------------------------------------------
(check "wrap: short string" ["short"] (render/word-wrap "short" 20))
(check "wrap: at width"
       ["hello world" "this is a" "test of" "wrapping"]
       (render/word-wrap "hello world this is a test of wrapping" 12))
(check "wrap: hard-breaks a long word"
       ["supercal" "ifragili" "stic"]
       (render/word-wrap "supercalifragilistic" 8))
(check "wrap: preserves newlines"
       ["line1" "second" "line here"]
       (render/word-wrap "line1\nsecond line here" 10))

;; -- build-messages ------------------------------------------------------------
(check "build-messages: system+user"
       [{:role "system" :content "S"} {:role "user" :content "hi"}]
       (turn/build-messages "S" [{:role :user :content "hi"}]))

(check "build-messages: tool-call becomes assistant EDN"
       [{:role "system" :content "S"}
        {:role "assistant" :content (pr-str {:tool-call {:name "run_shell" :args {:argv ["ls"]}}})}]
       (turn/build-messages "S" [{:role :tool-call :name "run_shell" :args {:argv ["ls"]}}]))

(check "build-messages: tool-result becomes a user turn"
       [{:role "system" :content "S"}
        {:role "user" :content "tool run_shell finished with status ok, exit 0:\nout\n"}]
       (turn/build-messages "S" [{:role :tool-result :name "run_shell" :status :ok :exit 0 :text "out\n"}]))

(check "build-messages: compressed summary becomes a user turn (string)"
       [{:role "system" :content "S"}
        {:role "user" :content "Active Task: ...\nGoal: ..."}]
       (turn/build-messages "S" [{:role :compressed :content "Active Task: ...\nGoal: ..."}]))

(check "build-messages: compressed deterministic fold renders as EDN"
       [{:role "system" :content "S"}
        {:role "user" :content "{:count 7, :kinds {:user 1, :tool-result 6}}"}]
       (turn/build-messages "S" [{:role :compressed :content {:count 7 :kinds {:user 1 :tool-result 6}}}]))

;; -- format-tool-result ---------------------------------------------------------
(check "format-tool-result includes status+exit+output"
       "tool run_shell finished with status ok, exit 0:\nout"
       (turn/format-tool-result {:name "run_shell" :status :ok :exit 0 :text "out"}))

;; -- parse-action ---------------------------------------------------------------
(check "parse-action: done map" {:done "ok"} (turn/parse-action "{:done \"ok\"}"))
(check "parse-action: tool-call map"
       {:tool-call {:name "run_shell" :args {:argv ["ls"]}}}
       (turn/parse-action "{:tool-call {:name \"run_shell\" :args {:argv [\"ls\"]}}}"))
(check "parse-action: plain text is nil" nil (turn/parse-action "just some words"))
(check "parse-action: fenced EDN is stripped"
       {:done "ok"}
       (turn/parse-action "```clojure\n{:done \"ok\"}\n```"))

;; -- wrap-compress token fold (chat threads :cfg; entry-count is the fallback)
(let [captured (atom nil)
      state (atom {:messages []})
      long (apply str (repeat 200 "x"))
      fake-call (fn [msgs]
                  (reset! captured msgs)
                  "{:done \"ok\"}")
      fake-exec (fn [_ _] {:status :ok :exit 0 :stdout "x"})
      entries (into [{:role :user :content "go"}]
                    (for [i (range 6)]
                      {:role :tool-result :name "read_file" :status :ok :exit 0
                       :text (str "chunk " i " " long)}))]
  (binding [turn/*on-eval* (fn [_])]
    (turn/run-turn! {:call fake-call :exec fake-exec :system "S" :max-turns 8
                     :cfg {:provider "p" :model "m" :context-tokens 100
                           :context-tokens-operator-p false}}
                    state entries))
  (let [roles (mapv :role @captured)
        summary (nth @captured 2)]
    (check "wrap-compress folds a long transcript to head+summary+tail"
           ["system" "user" "user" "user"] roles)
    (check "compressed summary names the folded entry count"
           true (str/includes? (:content summary) "count"))
    (check "the head entry survives the fold"
           "go" (:content (nth @captured 1)))
    (check "the tail entry survives the fold"
           true (str/includes? (:content (peek @captured)) "chunk 5"))))

;; -- wrap-compress threads a real :summarize seam through run-turn! ----------
(let [captured (atom nil)
      seen (atom nil)
      state (atom {:messages []})
      long (apply str (repeat 200 "x"))
      fake-call (fn [msgs]
                  (reset! captured msgs)
                  "{:done \"ok\"}")
      fake-exec (fn [_ _] {:status :ok :exit 0 :stdout "x"})
      entries (into [{:role :user :content "go"}]
                    (for [i (range 6)]
                      {:role :tool-result :name "read_file" :status :ok :exit 0
                       :text (str "chunk " i " " long)}))]
  (binding [turn/*on-eval* (fn [_])]
    (turn/run-turn! {:call fake-call :exec fake-exec :system "S" :max-turns 8
                     :cfg {:provider "p" :model "m" :context-tokens 100
                           :context-tokens-operator-p false}
                     :summarize (fn [prompt] (reset! seen prompt) "CUSTOM-SUMMARY")}
                    state entries))
  (let [summary (nth @captured 2)]
    (check "run-turn! threads :summarize into wrap-compress"
           true (str/starts-with? (:content summary) "CUSTOM-SUMMARY"))
    (check "the summarize seam got the 7-section prompt"
           true (str/includes? @seen "Active Task"))))

;; -- M5 session rotation: compress fires -> rotate thread id + parent chain --
(let [dir (str (System/getProperty "java.io.tmpdir") "/faraday-chat-rot-" (java.util.UUID/randomUUID))
      stores (session/open dir)
      tid "chat-rot-e2e"
      thread-ref (atom tid)
      long (apply str (repeat 200 "x"))
      ;; seed a long transcript under tid so resume loads it and the first
      ;; model call already exceeds the token trigger
      _ (session/persist! stores tid
                          (into [{:role :user :content "go"}]
                                (for [i (range 6)]
                                  {:role :tool-result :name "read_file" :status :ok :exit 0
                                   :text (str "chunk " i " " long)})))
      fake-call (fn [_msgs] "{:done \"ok\"}")
      fake-exec (fn [_ _] {:status :ok :exit 0 :stdout "x"})
      sess (app/chat-session {:call fake-call :exec fake-exec :system "S"
                              :max-turns 8
                              :stores stores :thread-id thread-ref
                              :memory (:memory stores)
                              :cfg {:provider "p" :model "m" :context-tokens 100
                                    :context-tokens-operator-p false}})
      _ ((:send! sess) "hi")
      _ (Thread/sleep 400)
      new-id @thread-ref]
  (check "compress-triggered turn rotates the thread id" true (not= new-id tid))
  (check "the rotation parent chain is recorded" tid (session/parent-of stores new-id))
  (let [h (ledger/history (:ledger stores) new-id)]
    (check "the new thread's ledger opens with one compacted message" 1 (count h))
    (check "the compacted message links the parent" tid (:parent-id (first h)))
    (check "the compacted message is a system event" "system" (:kind (first h)))
    (check "the compacted payload names the parent" tid
           (get-in (first h) [:payload :data :from-thread-id])))
  (check "the new thread resumes the full transcript" 9
         (count (session/resume stores new-id)))
  (session/close! stores new-id))

;; -- wrap-memory threads a real faraday-memory handle through run-turn! ------
(let [dir (str (System/getProperty "java.io.tmpdir") "/faraday-chat-mem-" (java.util.UUID/randomUUID))
      ledg (ledger/new-ledger {:path (str dir "/ledger.db")})
      mem (memory/new-memory {:path (str dir "/memory.db")
                              :ledger ledg
                              :memo (memo/new-memo {:path (str dir "/memo")})})
      tid "thr_chat_mem_test"
      _ (ledger/append! ledg {:thread-id tid :msg-id "m1" :kind "system"
                              :payload {:content "the chat indexed token zzq"}})
      state (atom {:messages []})
      fake-call (fn [_msgs] "{:done \"ok\"}")
      fake-exec (fn [_ _] {:status :ok :exit 0 :stdout "x"})]
  (binding [turn/*on-eval* (fn [_])]
    (turn/run-turn! {:call fake-call :exec fake-exec :system "S" :max-turns 8
                     :memory mem :thread-id tid}
                    state [{:role :user :content "go"}]))
  (check "run-turn! finishes with a memory handle" false (:busy? @state))
  (check "the assistant answer landed" "ok" (get-in (last (:messages @state)) [:content]))
  (check "wrap-memory indexed the thread for FTS5" true
         (boolean (seq (memory/search mem "zzq"))))
  (memory/close! mem))

;; -- task-done-goal (goal-fn must not fire on a refused done call) ------------
(let [goal (app/task-done-goal "faraday-04ba793a4af7")
      refused [{:role :tool-call :name "task_set_status" :args {:id "faraday-04ba793a4af7" :status "done"}}
               {:role :tool-result :name "task_set_status" :status :error :error "No task is claimed."}]
      done    [{:role :tool-call :name "task_set_status" :args {:id "faraday-04ba793a4af7" :status "done"}}
               {:role :tool-result :name "task_set_status" :status :ok :exit 0 :text ""}]
      claimed [{:role :tool-call :name "task_set_status" :args {:id "faraday-04ba793a4af7" :status "in_progress"}}
               {:role :tool-result :name "task_set_status" :status :ok :exit 0 :text ""}]]
  (check "task-done-goal: refused done call does not count" false (goal {:entries refused}))
  (check "task-done-goal: successful done counts" true (goal {:entries done}))
  (check "task-done-goal: claim alone does not count" false (goal {:entries claimed})))

;; -- active-goal (a task already done must not arm the judge on later turns) ---
(let [tid "faraday-04ba793a4af7"
      done    [{:role :tool-call :name "task_set_status" :args {:id tid :status "done"}}
               {:role :tool-result :name "task_set_status" :status :ok :exit 0 :text ""}]
      claimed [{:role :tool-call :name "task_set_status" :args {:id tid :status "in_progress"}}
               {:role :tool-result :name "task_set_status" :status :ok :exit 0 :text ""}]]
  (check "active-goal: an open task arms the goal judge" true (boolean (app/active-goal tid claimed)))
  (check "active-goal: an already-done task does not arm the judge" nil (app/active-goal tid done))
  (check "active-goal: no task-id means no goal to track" nil (app/active-goal nil done)))

;; -- guard claim/done result pairing ------------------------------------------
(check "guard: refused claim does not mark claimed"
       false
       (guard/claimed? [{:role :tool-call :name "task_set_status" :args {:id "x" :status "in_progress"}}
                        {:role :tool-result :name "task_set_status" :status :error :error "boom"}]))
(check "guard: successful claim marks claimed"
       true
       (guard/claimed? [{:role :tool-call :name "task_set_status" :args {:id "x" :status "in_progress"}}
                        {:role :tool-result :name "task_set_status" :status :ok :exit 0 :text ""}]))
(check "guard: done refusal echoes the refused id"
       true
       (str/includes? (guard/verdict {:name "task_set_status" :args {:id "faraday-04ba793a4af7" :status "done"}} [])
                      "faraday-04ba793a4af7"))

(check "mutating-shell?: touch/mv/sed -i mutate"
       [true true true]
       (mapv guard/mutating-shell? [["touch" "x"] ["mv" "a" "b"] ["sed" "-i" "s/x/y/" "f"]]))
(check "mutating-shell?: git status/log/diff do not"
       [false false false]
       (mapv guard/mutating-shell? [["git" "status"] ["git" "log" "--oneline"] ["git" "diff"]]))
(check "mutating-shell?: git checkout/reset/stash do"
       [true true true]
       (mapv guard/mutating-shell? [["git" "checkout" "main"] ["git" "reset" "--hard"] ["git" "stash"]]))

;; -- claim-before-work: every work tool needs a claimed task -----------------
(let [claimed [{:role :tool-call :name "task_set_status" :args {:id "t1" :status "in_progress"}}
               {:role :tool-result :name "task_set_status" :status :ok :exit 0 :text ""}]]
  (check "unclaimed read_file is refused with the critique"
         true (str/includes? (guard/verdict {:name "read_file" :args {:path "x"}} [])
                             "No task is claimed"))
  (check "unclaimed read-only run_shell is refused too"
         true (str/includes? (guard/verdict {:name "run_shell" :args {:argv ["ls"]}} [])
                             "No task is claimed"))
  (check "the critique says what to do and why"
         true (and (str/includes? (guard/verdict {:name "read_file" :args {}} [])
                                  "task_set_status")
                   (str/includes? (guard/verdict {:name "read_file" :args {}} [])
                                  "durable record")))
  (check "board/meta tools are allowed unclaimed"
         [nil nil nil]
         [(guard/verdict {:name "board" :args {}} [])
          (guard/verdict {:name "task_add" :args {:title "t"}} [])
          (guard/verdict {:name "list_tools" :args {}} [])])
  (check "claimed read_file is allowed"
         nil (guard/verdict {:name "read_file" :args {:path "x"}} claimed))
  (check "claimed run_shell still applies reject rules"
         true (str/includes? (guard/verdict {:name "run_shell" :args {:argv ["rm" "-rf" "/"]}} claimed)
                             "Blocked")))

;; -- undo/redo (branch rewind) ------------------------------------------------
(check "last-user-index: nil with no user turn"
       nil
       (app/last-user-index [{:role :assistant :content "ok"}]))
(check "last-user-index: last user entry"
       2
       (app/last-user-index [{:role :user :content "a"}
                              {:role :assistant :content "b"}
                              {:role :user :content "c"}]))
(check "undo-turn: splits the last user turn"
       [[{:role :user :content "a"} {:role :assistant :content "b"}]
        [{:role :user :content "c"} {:role :assistant :content "d"} {:role :tool-call :name "x"}]]
       (app/undo-turn [{:role :user :content "a"} {:role :assistant :content "b"}
                        {:role :user :content "c"} {:role :assistant :content "d"}
                        {:role :tool-call :name "x"}]))
(check "undo-turn: nil with no user turn"
       nil
       (app/undo-turn [{:role :assistant :content "ok"}]))
(check "history-undo moves the last turn onto :redo"
       {:messages [{:role :user :content "a"} {:role :assistant :content "b"}]
        :redo [[{:role :user :content "c"} {:role :assistant :content "d"}]]}
       (app/history-undo {:messages [{:role :user :content "a"} {:role :assistant :content "b"}
                                      {:role :user :content "c"} {:role :assistant :content "d"}]}))
(check "history-undo nil with nothing to rewind"
       nil
       (app/history-undo {:messages [{:role :assistant :content "ok"}]}))
(check "history-redo returns the last rewound branch"
       {:messages [{:role :user :content "a"} {:role :user :content "c"} {:role :assistant :content "d"}]
        :redo []}
       (app/history-redo {:messages [{:role :user :content "a"}]
                           :redo [[{:role :user :content "c"} {:role :assistant :content "d"}]]}))
(check "history-redo nil with nothing rewound"
       nil
       (app/history-redo {:messages [{:role :user :content "a"}]}))
(check "undo then redo round-trips"
       {:messages [{:role :user :content "a"} {:role :assistant :content "b"}]
        :redo []}
       (-> {:messages [{:role :user :content "a"} {:role :assistant :content "b"}]
            :redo []}
           app/history-undo
           app/history-redo))

;; -- transcript->markdown -----------------------------------------------------
(check "transcript->markdown: user+assistant"
       "# faraday session\n\n## user\n\nhi\n\n## assistant\n\nok"
       (bootstrap/transcript->markdown [{:role :user :content "hi"}
                                   {:role :assistant :content "ok"}]))
(check "transcript->markdown: tool-call fences name + argv"
       "# faraday session\n\n## tool-call\n\n```\n$ run_shell ls -la\n```"
       (bootstrap/transcript->markdown [{:role :tool-call :name "run_shell" :args {:argv ["ls" "-la"]}}]))
(check "transcript->markdown: tool-result reuses format-tool-result"
       "# faraday session\n\n## tool-result\n\ntool run_shell finished with status ok, exit 0:\nout"
       (bootstrap/transcript->markdown [{:role :tool-result :name "run_shell" :status :ok :exit 0 :text "out"}]))
(check "transcript->markdown: system entry"
       "# faraday session\n\n## system\n\nContext so far: x"
       (bootstrap/transcript->markdown [{:role :system :content "Context so far: x"}]))

;; -- export-session! ----------------------------------------------------------
(let [written (atom nil)]
  (bootstrap/export-session! [{:role :user :content "hi"}] "t1" "/tmp/faraday-export-test.md"
                        {:spit-fn (fn [p md] (reset! written {:p p :md md}))})
  (check "export-session! writes markdown via seam"
         {:p "/tmp/faraday-export-test.md"
          :md "# faraday session\n\n## user\n\nhi"}
         @written))
(let [written (atom nil)]
  (bootstrap/export-session! [{:role :user :content "hi"}] "t1" "" {:cwd "/tmp" :spit-fn (fn [p _] (reset! written p))})
  (check "export-session! blank path -> cwd/faraday-<id>.md"
         "/tmp/faraday-t1.md"
         @written))
(let [written (atom nil)]
  (bootstrap/export-session! [{:role :user :content "hi"}] "t1" "/tmp" {:spit-fn (fn [p _] (reset! written p))})
  (check "export-session! directory -> default filename inside"
         "/tmp/faraday-t1.md"
         @written))

;; -- taskboard pure pieces -------------------------------------------------------
(check "parse-task-line: add with flags"
       {:sub "add" :positional ["fix" "the" "bug"] :flags {:priority "high" :scope "src/db"}}
       (taskboard/parse-task-line "add fix the bug --priority high --scope src/db"))
(check "parse-task-line: --k=v form"
       {:sub "list" :positional [] :flags {:status "open"}}
       (taskboard/parse-task-line "list --status=open"))
(check "parse-task-line: blank defaults sub to nil"
       {:sub nil :positional [] :flags {}}
       (taskboard/parse-task-line "  "))
(check "parse-task-line: no flags"
       {:sub "show" :positional ["faraday-1"] :flags {}}
       (taskboard/parse-task-line "show faraday-1"))

(check "task-row carries id/priority/status"
       {:label "fix the thing" :value "faraday-1  [high]  open" :task-id "faraday-1"}
       (taskboard/task-row {:id "faraday-1" :title "fix the thing" :priority "high" :status "open"}))

(check "board-rows orders by canonical column then priority"
       ["faraday-2" "faraday-1" "faraday-3"]
       (mapv :task-id
             (taskboard/board-rows [{:id "faraday-3" :title "done" :priority "high" :status "done"}
                               {:id "faraday-1" :title "open" :priority "low" :status "open"}
                               {:id "faraday-2" :title "open" :priority "high" :status "open"}])))

(check "task-detail-rows shows the key fields and clips body"
       ["id" "title" "status" "priority" "body"]
       (mapv :label (taskboard/task-detail-rows {:id "faraday-1" :title "t" :status "open"
                                            :priority "normal" :body "a long body"})))

;; -- markdown highlighter --------------------------------------------------------
(let [md #'render/markdown-lines]
  (check "md: heading" [:heading "Title"] (first (md "# Title")))
  (check "md: code fence" [:code "x"] (first (md "```\nx\n```")))
  (check "md: bold stripped" [:text "hello world"] (first (md "**hello** world")))
  (check "md: inline code stripped" [:text "run bb"] (first (md "run `bb`")))
  (check "md: link collapses to label" [:text "docs"] (first (md "[docs](https://x)")))
  (check "md: plus bullet" [:bullet "item"] (first (md "+ item")))
  (check "md: numbered item" [:numbered "1. item"] (first (md "1. item")))
  (check "md: italic stripped" [:text "italic"] (first (md "*italic*")))
  (check "md: underscore italic stripped" [:text "under"] (first (md "_under_")))
  (check "md: snake_case intact" [:text "snake_case_here"] (first (md "snake_case_here")))
  (check "md: bold in heading" [:heading "bold"] (first (md "## **bold**"))))

(let [segs (render/entry-segments {:role :assistant :content "para one\n\n- item a\n- item b\n\npara two"} 40)]
  (check "entry-segments: tight list, single blank rows"
         [{:t :line :kind :text} {:t :spacer} {:t :line :kind :bullet}
          {:t :line :kind :bullet} {:t :spacer} {:t :line :kind :text}]
         (mapv #(select-keys % [:t :kind]) segs)))

(check "entry-segments: a thought renders as a card, header then the folded tail"
       ["Thinking…" "three" "four" "five" "six"]
       (mapv :text (render/entry-segments {:role :thinking
                                           :text "one\ntwo\nthree\nfour\nfive\nsix"
                                           :live? true} 40)))
(check "entry-segments: an unknown role still streams inline highlight"
       [{:style #{:strong}} {:style nil} {:style #{:code}}]
       (mapv #(select-keys % [:style])
             (:spans (first (render/entry-segments {:role :whatever :text "**bold** and `code`"} 40)))))

(let [ww #'app/wrap-width]
  (check "wrap-width: explicit --wrap wins" 60 (ww {:wrap 60} 200))
  (check "wrap-width: live cols minus scrollbar+inset" 178 (ww {} 180))
  (check "wrap-width: headless fallback" 92 (ww {} nil)))

(let [msgs (turn/build-messages "S" (vec (repeat 45 {:role :user :content "hi"})) :context-budget 40)]
  (check "folding prepends a summary" true (str/includes? (:content (second msgs)) "so far"))
  (check "folding caps the transcript" 42 (count msgs)))

;; -- the component, headless -----------------------------------------------------
(defn- find-widget [tag w]
  (when w
    (if (= tag (:tag @w))
      w
      (some #(find-widget tag %) (:children @w)))))

(let [calls (atom [])
      fake-call (fn [msgs]
                  (swap! calls conj (mapv :role msgs))
                  (if (= 1 (count @calls))
                    "{:tool-call {:name \"run_shell\" :args {:argv [\"echo\" \"hi\"]}}}"
                    "{:done \"did it\"}"))
      fake-exec (fn [name args]
                  {:status :ok :exit 0 :stdout "hi\n" :stderr ""})
      app (app/chat-app {:call fake-call :exec fake-exec :wrap 40})
      root (w/node :window {})
      screen (scr/buffer-screen 60 20)]
  (tui/attach! root screen)
  (ui/mount root :window [app])
  (tui/frame!)
  ;; type "hi" and press Enter
  (tui/press! 104)
  (tui/press! 105)
  (tui/press! 10)
  ;; let the agentic future finish, then apply its queued re-renders
  (Thread/sleep 1000)
  (tui/drain!)
  (tui/frame!)
  (let [text (apply str (scr/lines screen))]
    (check "transcript shows the user message prefixed" true (str/includes? text "you> hi"))
    (check "transcript shows the tool call" true (str/includes? text "→"))
    (check "transcript shows the final answer" true (str/includes? text "did it"))
    (check "two model calls (tool then done)" 2 (count @calls))
    (check "draft cleared after send" "" (get-in @(find-widget :composer root) [:props :text])))

;; -- composer recall: ctrl+p/n walk past user prompts ------------------------
(let [fake-call (fn [_] "{:done \"ok\"}")
      fake-exec (fn [_ _] {:status :ok :exit 0 :stdout ""})
      app (app/chat-app {:call fake-call :exec fake-exec :wrap 40})
      root (w/node :window {})
      screen (scr/buffer-screen 60 20)
      entry-text (fn [] (get-in @(find-widget :composer root) [:props :text]))]
  (tui/attach! root screen)
  (ui/mount root :window [app])
  (tui/frame!)
  (doseq [c (map int "one")] (tui/press! c))
  (tui/press! 10)
  (Thread/sleep 400) (tui/drain!) (tui/frame!)
  (doseq [c (map int "two")] (tui/press! c))
  (tui/press! 10)
  (Thread/sleep 400) (tui/drain!) (tui/frame!)
  (check "composer empty after two sends" "" (entry-text))
  (tui/press! 16) (tui/drain!) (tui/frame!)
  (check "ctrl+p recalls the latest prompt" "two" (entry-text))
  (tui/press! 16) (tui/drain!) (tui/frame!)
  (check "ctrl+p again recalls the previous prompt" "one" (entry-text))
  (tui/press! 16) (tui/drain!) (tui/frame!)
  (check "ctrl+p at oldest prompt stays" "one" (entry-text))
  (tui/press! 14) (tui/drain!) (tui/frame!)
  (check "ctrl+n returns to the newer prompt" "two" (entry-text))
  (tui/press! 14) (tui/drain!) (tui/frame!)
  (check "ctrl+n past newest clears the composer" "" (entry-text)))

;; -- run_jolt routes to the executor ------------------------------------------
(let [exec-names (atom [])
      fake-call (fn [_]
                  (if (empty? @exec-names)
                    "{:tool-call {:name \"run_jolt\" :args {:code \"(println 1)\"}}}"
                    "{:done \"ok\"}"))
      fake-exec (fn [name args]
                  (swap! exec-names conj name)
                  {:status :ok :exit 0 :stdout "1\n" :stderr ""})
      app (app/chat-app {:call fake-call :exec fake-exec :wrap 40})
      root (w/node :window {})
      screen (scr/buffer-screen 60 20)]
  (tui/attach! root screen)
  (ui/mount root :window [app])
  (tui/frame!)
  (tui/press! 104)   ; h
  (tui/press! 10)    ; enter
  ;; the turn runs on a worker thread: poll until the executor has been called
  ;; (the contract itself), then drain so the result band renders. The old wait
  ;; on the screen text raced: ANY "1" matches it - the ctx counter alone paints
  ;; "2.1k" before the turn's exec lands, and the newer glimmer-tui paints the
  ;; footer faster, so the poll exited at i=0 with the exec still in flight.
  (loop [i 0]
    (tui/drain!) (tui/frame!)
    (when (and (< i 40) (empty? @exec-names))
      (Thread/sleep 50)
      (recur (inc i))))
  (check "run_jolt routes to the executor" ["run_jolt"] @exec-names)
  (loop [i 0]
    (tui/drain!) (tui/frame!)
    (when (and (< i 40) (not (str/includes? (apply str (scr/lines screen)) "exit 0")))
      (Thread/sleep 50)
      (recur (inc i))))
  (check "run_jolt result reaches the transcript" true
         (str/includes? (apply str (scr/lines screen)) "exit 0")))

;; -- scroll: arrows/page keys scroll the transcript even though the composer
;; -- is always focused; a long transcript overflows and auto-pins to the bottom
(let [fake-call (fn [_] "{:done \"ok\"}")
      fake-exec (fn [_ _] {:status :ok :exit 0 :stdout ""})
      app (app/chat-app {:call fake-call :exec fake-exec :wrap 40})
      root (w/node :window {})
      screen (scr/buffer-screen 60 20)]
  (tui/attach! root screen)
  (ui/mount root :window [app])
  (tui/frame!)
  (dotimes [_ 10]
    (tui/press! 104) (tui/press! 10)   ; send "h" x10 -> overflow
    (Thread/sleep 80) (tui/drain!) (tui/frame!))
  (let [n (some (fn [x] (when (= :scroll (w/container-kind (:tag x))) x))
                (w/walk (:tree @@#'tui/app)))]
    (check "long transcript overflows the viewport" true
           (> (:h (:content n 0)) (:h (:viewport n 0)))))
  (let [before (apply str (scr/lines screen))]
    (tui/press! {:type :up}) (tui/drain!) (tui/frame!)   ; up detaches follow, scrolls up
    (check "up arrow scrolls the transcript" true
           (not= before (apply str (scr/lines screen)))))
  (let [scrolled-up (apply str (scr/lines screen))]
    (tui/press! {:type :page-down}) (tui/drain!) (tui/frame!) ; pgdn jumps back to bottom
    (check "pgdn jumps back to the bottom" true
           (not= scrolled-up (apply str (scr/lines screen))))))

;; -- composer kill/yank: ctrl+a/e/k + ctrl+y (readline loop) ----------------
(let [fake-call (fn [_] "{:done \"ok\"}")
      fake-exec (fn [_ _] {:status :ok :exit 0 :stdout ""})
      app (app/chat-app {:call fake-call :exec fake-exec :wrap 40})
      root (w/node :window {})
      screen (scr/buffer-screen 60 20)
      entry-text #(get-in @(find-widget :composer root) [:props :text])]
  (tui/attach! root screen)
  (ui/mount root :window [app])
  (tui/frame!)
  (doseq [c (map int "hello")] (tui/press! c))
  (check "typed text lands in the composer" "hello" (entry-text))
  (tui/press! 1)    ; ctrl+a -> start
  (tui/press! 11)   ; ctrl+k -> kill to end
  (check "ctrl+k clears the composer and saves the kill" "" (entry-text))
  (tui/press! 25)   ; ctrl+y -> yank
  (check "ctrl+y yanks the killed text back" "hello" (entry-text)))

;; -- send while busy interrupts the running tool and stages the message ------
(let [calls (atom 0)
      saw-interrupt (atom false)
      fake-call (fn [_]
                  (if (zero? @calls)
                    (do (swap! calls inc) "{:tool-call {:name \"run_shell\" :args {:argv [\"slow\"]}}}")
                    "{:done \"ok\"}"))
      fake-exec (fn [_ _]
                  (loop [i 0]
                    (cond
                      @turn/*interrupt*
                      (do (reset! saw-interrupt true)
                          {:status :error :error "interrupted" :interrupted? true})

                      (>= i 400)
                      {:status :ok :exit 0 :stdout "done"}

                      :else
                      (do (Thread/sleep 10) (recur (inc i))))))
      app (app/chat-app {:call fake-call :exec fake-exec :wrap 40})
      root (w/node :window {})
      screen (scr/buffer-screen 60 20)]
  (tui/attach! root screen)
  (ui/mount root :window [app])
  (tui/frame!)
  (doseq [c (map int "go")] (tui/press! c))
  (tui/press! 10)
  (Thread/sleep 120)   ; the tool is now mid-flight
  (doseq [c (map int "steer")] (tui/press! c))
  (tui/press! 10)      ; send while busy -> interrupt + stage
  (Thread/sleep 300) (tui/drain!) (tui/frame!)
  (check "send while busy interrupts the running tool" true @saw-interrupt)
  (check "staged message lands as the next turn" true
         (str/includes? (apply str (scr/lines screen)) "steer")))

;; -- fatal tool errors stop the turn -----------------------------------------
(check "group-members parses /etc/group"
       #{"jm" "bob"}
       (exec/group-members ["kvm:x:108:jm,bob"] "kvm"))
(check "group-members missing group is nil"
       nil
       (exec/group-members ["kvm:x:108:jm"] "docker"))
(check "group-members empty members is empty set"
       #{}
       (exec/group-members ["kvm:x:108:"] "kvm"))

(let [calls (atom 0)
      fake-call (fn [msgs] (swap! calls inc) "{:tool-call {:name \"run_shell\" :args {:argv [\"ls\"]}}}")
      fake-exec (fn [name args] {:status :error :error "sandbox exec failed (kvm)" :fatal? true})
      sess (app/chat-session {:call fake-call :exec fake-exec :max-stall 8 :max-turns 8})
      _ ((:send! sess) "look at this")
      _ (Thread/sleep 200)
      st @(:state sess)]
  (check "fatal tool error stops the turn" "sandbox exec failed (kvm)" (:error st))
  (check "fatal tool error makes one model call" 1 @calls)
  (check "fatal tool error records call+result+answer" 4 (count (:messages st)))
  (check "fatal tool error ends with an assistant answer" "sandbox exec failed (kvm)" (-> st :messages last :content)))

(check "transcript drops blank prose lines"
       ["hi"]
       (map :text (render/transcript-segments [{:role :user :content "hi"}
                                             {:role :assistant :content ""}
                                             {:role :assistant :content "\n\n"}]
                                            40)))

(check "system-with-context injects context before facts"
       "base\n\nContext:\nc1\nc2\n\nYou remember these facts from earlier sessions:\n{:a 1}"
       (app/system-with-context "base" ["c1" "c2"] {:a 1}))

(check "system-with-context no context no facts"
       "base"
       (app/system-with-context "base" nil nil))

;; -- max turns force a final answer instead of a dead stop ---------------------
(let [calls (atom 0)
      fake-call (fn [msgs]
                  (swap! calls inc)
                  (if (some #(str/includes? (str (:content %)) "do not call tools") msgs)
                    "{:done \"best effort answer\"}"
                    "{:tool-call {:name \"run_shell\" :args {:argv [\"ls\"]}}}"))
      fake-exec (fn [_ _] {:status :ok :exit 0 :stdout "x"})
      sess (app/chat-session {:call fake-call :exec fake-exec :max-turns 2})
      _ ((:send! sess) "do the thing")
      _ (Thread/sleep 250)
      st @(:state sess)]
  (check "max-turns forces a final answer"
         "best effort answer"
         (-> st :messages last :content))
  (check "max-turns clears the error banner" nil (:error st))
  (check "max-turns clears busy" false (:busy? st)))

;; -- max-turns exhaustion folds + continues, force-final only after N folds --
(let [compactions (atom 0)
      calls (atom 0)
      seen (atom [])
      state (atom {:messages []})
      fake-call (fn [msgs]
                  (swap! calls inc)
                  (swap! seen into msgs)
                  (if (some #(str/includes? (str (:content %)) "do not call tools") msgs)
                    "{:done \"best effort answer\"}"
                    "{:tool-call {:name \"read_file\" :args {:path \"a.clj\"}}}"))
      fake-exec (fn [_ _] {:status :ok :exit 0 :stdout "x"})]
  (binding [turn/*on-eval* (fn [_])]
    (turn/run-turn! {:call fake-call :exec fake-exec :system "S"
                     :max-turns 2 :max-compactions 2
                     :on-compress! (fn [_] (swap! compactions inc))
                     :summarize (fn [_] "FOLDED-SUMMARY")}
                    state [{:role :user :content "do the thing"}]))
  (let [msgs (:messages @state)]
    (check "max-turns exhaustion compacts instead of force-stopping at once"
           2 @compactions)
    (check "a folded summary reached the model (continuation, not a dead stop)"
           true (some #(str/includes? (str (:content %)) "FOLDED-SUMMARY") @seen))
    (check "the agent still reaches a final answer after folding"
           "best effort answer" (-> msgs last :content))
    (check "the agent kept working past the first budget boundary"
           true (> @calls 3))))

;; -- malformed tool calls are fed back for repair, not treated as the answer --
(let [calls (atom 0)
      fake-call (fn [msgs]
                  (swap! calls inc)
                  (let [txt (str/join " " (map #(str (:content %)) msgs))]
                    (cond
                      (str/includes? txt "(ns a)") "{:done \"(ns a)\"}"
                      (str/includes? txt "did not parse") "{:tool-call {:name \"read_file\" :args {:path \"a.clj\"}}}"
                      :else "{:tool_calls {:read_file {:path \"a.clj\"}}")))
      fake-exec (fn [name args]
                  (if (= name "read_file")
                    {:status :ok :exit 0 :stdout "(ns a)"}
                    {:status :error :error "unexpected tool"}))
      sess (app/chat-session {:call fake-call :exec fake-exec :max-turns 8 :max-repairs 3})
      _ ((:send! sess) "sync")
      _ (Thread/sleep 250)
      st @(:state sess)]
  (check "a malformed tool call is fed back, then the repaired call runs"
         "(ns a)"
         (-> st :messages last :content))
  (check "the repair took exactly three model calls"
         3
         @calls))

;; -- an empty model reply is a fault, not an empty answer --------------------
(let [calls (atom 0)
      fake-call (fn [_] (swap! calls inc) "")
      fake-exec (fn [_ _] {:status :ok :exit 0 :stdout "x"})
      sess (app/chat-session {:call fake-call :exec fake-exec :max-turns 8})
      _ ((:send! sess) "go")
      _ (Thread/sleep 250)
      st @(:state sess)]
  (check "an empty model reply stops the turn with a fault banner"
         "model returned an empty response"
         (:error st))
  (check "an empty model reply clears busy" false (:busy? st))
  (check "an empty model reply makes one model call" 1 @calls))

;; -- working context lines ------------------------------------------------------
(check "boot-context-lines with board not ready (cwd = project root)"
       ["Working directory (project root): /x"
        "Taskboard: NOT initialized — board/scope/hook tools will error; use run_shell instead (or run `faraday init` first)."]
       (bootstrap/boot-context-lines {:cwd "/x" :proj-root "/x" :board-ready? false}))

(check "boot-context-lines with board ready (cwd = project root)"
       ["Working directory (project root): /x"
        "Taskboard: ready — board/scope/hook/pool tools work."]
       (bootstrap/boot-context-lines {:cwd "/x" :proj-root "/x" :board-ready? true}))

(check "boot-context-lines full context"
       ["Working directory: /repo/sub"
        "Project root: /repo"
        "Project: a control plane"
        "Taskboard: ready — board/scope/hook/pool tools work."
        "Git: main · dirty (1 changed, 1 untracked)"
        "Recent commits: abc123 first | def456 second"
        "Open tasks:\n  t-1 [high][open] fix the thing"]
       (bootstrap/boot-context-lines {:cwd "/repo/sub"
                                 :proj-root "/repo"
                                 :board-ready? true
                                 :project-desc "a control plane"
                                 :git-summary "main · dirty (1 changed, 1 untracked)"
                                 :recent-commits "abc123 first | def456 second"
                                 :tasks ["t-1 [high][open] fix the thing"]}))

(let [d (str (.toAbsolutePath (java.nio.file.Files/createTempDirectory "fctx" (make-array java.nio.file.attribute.FileAttribute 0))))
      _ (spit (str d "/b.txt") "")
      _ (spit (str d "/a.txt") "")]
  (check "top-level-summary sorts names"
         "a.txt b.txt"
         (bootstrap/top-level-summary d)))

(let [d (str (.toAbsolutePath (java.nio.file.Files/createTempDirectory "fctx" (make-array java.nio.file.attribute.FileAttribute 0))))
      _ (spit (str d "/README.md") "# Title\n\nA one-line project descriptor.\n")
      _ (spit (str d "/other.txt") "")]
  (check "readme-desc skips the heading and reads the description"
         "A one-line project descriptor."
         (bootstrap/readme-desc d)))

(let [d (str (.toAbsolutePath (java.nio.file.Files/createTempDirectory "fctx" (make-array java.nio.file.attribute.FileAttribute 0))))]
  (check "git-status outside a repo is nil" nil (bootstrap/git-status d))
  (check "git-summary outside a repo is nil" nil (bootstrap/git-summary d))
  (h/run-command ["git" "-C" d "init" "-q"] 4000)
  (spit (str d "/f.txt") "x")
  (h/run-command ["git" "-C" d "-c" "user.email=a@b.c" "-c" "user.name=t" "add" "f.txt"] 4000)
  (h/run-command ["git" "-C" d "-c" "user.email=a@b.c" "-c" "user.name=t" "commit" "-qm" "first"] 4000)
  (check "git-status clean repo" "clean" (bootstrap/git-status d))
  (spit (str d "/f.txt") "y")
  (check "git-status dirty repo counts the change" "dirty (1 changed)" (bootstrap/git-status d))
  (check "git-summary joins branch and status" true (str/includes? (bootstrap/git-summary d) "dirty (1 changed)")))

;; -- live eval streaming: the executor's stdout flows through *on-eval* --------
(let [streamed (atom [])
      calls (atom 0)
      state (atom {:messages []})
      fake-call (fn [_]
                  (if (= 1 (swap! calls inc))
                    "{:tool-call {:name \"run_shell\" :args {:argv [\"x\"]}}}"
                    "{:done \"ok\"}"))
      fake-exec (fn [_ _]
                  (when turn/*on-eval*
                    (turn/*on-eval* "one")
                    (turn/*on-eval* "two"))
                  {:status :ok :exit 0 :stdout "one\ntwo\n"})]
  (binding [turn/*on-eval* (fn [line] (swap! streamed conj line))]
    (turn/run-turn! {:call fake-call :exec fake-exec :system "S" :max-turns 8} state [{:role :user :content "go"}]))
  (check "executor stdout streams through *on-eval*" ["one" "two" nil] @streamed)
  (check "live turn records call+result+answer" 3 (count (:messages @state)))
  (check "live turn ends with the answer" "ok" (-> @state :messages last :content)))

(check "entry-segments renders live eval as muted output"
       [{:t :line :role :eval :kind :text :text "one"}
        {:t :line :role :eval :kind :text :text "two"}]
       (render/entry-segments {:role :eval :text "one\ntwo"} 40))

;; -- within-turn repeat short-circuit (thrash-kill / self-heal) ---------------
(let [execs (atom [])
      calls (atom 0)
      state (atom {:messages []})
      fake-call (fn [_]
                  (case (swap! calls inc)
                    1 "{:tool-call {:name \"read_file\" :args {:path \"a.clj\"}}}"
                    2 "{:tool-call {:name \"read_file\" :args {:path \"a.clj\"}}}"
                    "{:done \"ok\"}"))
      fake-exec (fn [name args]
                  (swap! execs conj [name args])
                  {:status :ok :exit 0 :stdout "file contents"})]
  (binding [turn/*on-eval* (fn [_])]
    (turn/run-turn! {:call fake-call :exec fake-exec :system "S" :max-turns 8} state [{:role :user :content "go"}]))
  (check "repeat of a read-only call is cached, not re-executed"
         [["read_file" {:path "a.clj"}]] @execs)
  (check "cached repeat carries the unchanged note"
         true
         (str/includes? (-> @state :messages (nth 3) :text) "repeat this turn")))

(let [execs (atom [])
      calls (atom 0)
      state (atom {:messages []})
      fake-call (fn [_]
                  (case (swap! calls inc)
                    1 "{:tool-call {:name \"read_file\" :args {:path \"gone.clj\"}}}"
                    2 "{:tool-call {:name \"read_file\" :args {:path \"gone.clj\"}}}"
                    "{:done \"ok\"}"))
      fake-exec (fn [name args]
                  (swap! execs conj [name args])
                  {:status :error :error "read_file: gone.clj does not exist"})]
  (binding [turn/*on-eval* (fn [_])]
    (turn/run-turn! {:call fake-call :exec fake-exec :system "S" :max-turns 8} state [{:role :user :content "go"}]))
  (check "repeat of a failed call is refused, not re-executed"
         [["read_file" {:path "gone.clj"}]] @execs)
  (check "refused repeat echoes the earlier error"
         true
         (str/includes? (-> @state :messages (nth 3) :error) "already tried this exact call")))

(let [execs (atom [])
      calls (atom 0)
      state (atom {:messages []})
      fake-call (fn [_]
                  (case (swap! calls inc)
                    1 "{:tool-call {:name \"read_file\" :args {:path \"a.clj\"}}}"
                    2 "{:tool-call {:name \"run_shell\" :args {:argv [\"touch\" \"x\"]}}}"
                    3 "{:tool-call {:name \"read_file\" :args {:path \"a.clj\"}}}"
                    "{:done \"ok\"}"))
      fake-exec (fn [name args]
                  (swap! execs conj [name args])
                  {:status :ok :exit 0 :stdout "x"})]
  (binding [turn/*on-eval* (fn [_])]
    (turn/run-turn! {:call fake-call :exec fake-exec :system "S" :max-turns 8} state [{:role :user :content "go"}]))
  (check "a successful mutating shell drops the memo, so the re-read re-executes"
         [["read_file" {:path "a.clj"}]
          ["run_shell" {:argv ["touch" "x"]}]
          ["read_file" {:path "a.clj"}]]
         @execs))

(let [execs (atom [])
      calls (atom 0)
      state (atom {:messages []})
      fake-call (fn [_]
                  (case (swap! calls inc)
                    1 "{:tool-call {:name \"read_file\" :args {:path \"a.clj\"}}}"
                    2 "{:tool-call {:name \"run_shell\" :args {:argv [\"git\" \"status\"]}}}"
                    3 "{:tool-call {:name \"read_file\" :args {:path \"a.clj\"}}}"
                    "{:done \"ok\"}"))
      fake-exec (fn [name args]
                  (swap! execs conj [name args])
                  {:status :ok :exit 0 :stdout "x"})]
  (binding [turn/*on-eval* (fn [_])]
    (turn/run-turn! {:call fake-call :exec fake-exec :system "S" :max-turns 8} state [{:role :user :content "go"}]))
  (check "a read-only shell keeps the memo, so the re-read is cached"
         [["read_file" {:path "a.clj"}]
          ["run_shell" {:argv ["git" "status"]}]]
         @execs))

;; -- read-only steps are no-progress, but the stall guard arms only after the
;;    turn has already made progress (dirge): a pure-read task isn't truncated.
(let [execs (atom [])
      calls (atom 0)
      state (atom {:messages []})
      fake-call (fn [_]
                  (case (swap! calls inc)
                    1 "{:tool-call {:name \"read_file\" :args {:path \"a.clj\"}}}"
                    2 "{:tool-call {:name \"run_shell\" :args {:argv [\"git\" \"status\"]}}}"
                    3 "{:tool-call {:name \"run_shell\" :args {:argv [\"git\" \"log\"]}}}"
                    4 "{:tool-call {:name \"edit_file\" :args {:path \"a.clj\"}}}"
                    "{:done \"ok\"}"))
      fake-exec (fn [name args]
                  (swap! execs conj [name args])
                  {:status :ok :exit 0 :stdout "x"})]
  (binding [turn/*on-eval* (fn [_])]
    (turn/run-turn! {:call fake-call :exec fake-exec :system "S" :max-turns 8 :max-stall 3} state [{:role :user :content "go"}]))
  (check "pure-read steps before any progress don't trip the stall guard (4th tool runs)"
         [["read_file" {:path "a.clj"}]
          ["run_shell" {:argv ["git" "status"]}]
          ["run_shell" {:argv ["git" "log"]}]
          ["edit_file" {:path "a.clj"}]]
         @execs))

(let [captured (atom [])
      calls (atom 0)
      state (atom {:messages []})
      fake-call (fn [msgs]
                  (swap! captured conj msgs)
                  (case (swap! calls inc)
                    1 "{:tool-call {:name \"edit_file\" :args {:path \"a.clj\"}}}"
                    2 "{:tool-call {:name \"read_file\" :args {:path \"b.clj\"}}}"
                    3 "{:tool-call {:name \"read_file\" :args {:path \"c.clj\"}}}"
                    4 "{:tool-call {:name \"read_file\" :args {:path \"d.clj\"}}}"
                    "{:done \"ok\"}"))
      fake-exec (fn [name args]
                  {:status :ok :exit 0 :stdout "x"})]
  (binding [turn/*on-eval* (fn [_])]
    (turn/run-turn! {:call fake-call :exec fake-exec :system "S" :max-turns 8 :max-stall 3} state [{:role :user :content "go"}]))
  (check "after progress, consecutive no-progress reads nudge the model to act"
         true
         (boolean (some (fn [msgs]
                          (some (fn [m]
                                  (and (= "user" (:role m))
                                       (str/includes? (str (:content m)) "act now")))
                                msgs))
                        @captured)))
  (check "after progress, the stall guard forces a final answer"
         :assistant
         (-> @state :messages last :role)))

;; -- dirge/nodecode-inspired pieces: staleness + resume context ---------------
(check "idle-days counts whole days from an ISO-8601 Instant"
       0
       (tools/idle-days (.toString (java.time.Instant/now))))

(check "idle-days is large for a task idle 40 days"
       true
       (>= (tools/idle-days (.toString (.minus (java.time.Instant/now) (java.time.Duration/ofDays 40)))) 40))

(check "in-progress-lines renders the body so resume needs no task_show"
       ["faraday-1 [high] fold cells\n  body: merge the two surfaces"]
       (bootstrap/in-progress-lines [{:id "faraday-1" :priority "high" :status "in_progress" :title "fold cells" :body "merge the two surfaces"}
                                {:id "faraday-2" :status "open" :title "ignored"}]))

(check "git-uncommitted-lines returns status+stat when dirty"
       ["Uncommitted (git status --short):\nM a.clj"
        "Uncommitted diff (git diff --stat HEAD):\na.clj | 1 +"]
       (bootstrap/git-uncommitted-lines "/x" (fn [argv]
                                          (if (some #(= "status" %) argv)
                                            {:exit 0 :out " M a.clj\n"}
                                            {:exit 0 :out " a.clj | 1 +\n"}))))

(check "git-uncommitted-lines is nil when the tree is clean"
       nil
       (bootstrap/git-uncommitted-lines "/x" (fn [_] {:exit 0 :out ""})))

  (println "chat_test OK"))

(shutdown-agents)
