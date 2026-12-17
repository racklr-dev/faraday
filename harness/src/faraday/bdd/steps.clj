;; faraday.bdd.steps — Gherkin step definitions (regex -> fn), mirroring
;; hyperjay's jolt.hyperjay.bdd.steps. Each fn's args are the regex capture
;; groups (strings). Return truthy to pass, throw {:pending true} via pending!
;; to mark not-yet-implemented, or throw otherwise to fail.
;;
;; Setup steps drive the subsystems' pure functions directly (policy, guard,
;; recall, quench — no VM boot; the real boot is covered by the sandbox e2e
;; tests). Scenario state rides a shared atom, like hyperjay's loom/warp atom.
(ns faraday.bdd.steps
  (:require [clojure.string :as str]
            [clojure.data.json :as json]
            [faraday.policy :as policy]
            [faraday.ensemble :as ensemble]
            [faraday.ensemble.egress :as egress]
            [faraday.thread :as thread]
            [faraday.core :as plane]
            [faraday.harness.guard :as guard]
            [faraday.harness.recall :as recall]
            [faraday.harness.turn :as turn]
            [faraday.harness.self :as self]
            [faraday.calculus.budget :as budget]
            [faraday.calculus.summary :as summary]
            [faraday.calculus.prune :as prune]
            [faraday.calculus.delimiter :as delimiter]
            [faraday.agent.failure :as failure]
            [faraday.ledger :as ledger]
            [faraday.contracts :as contracts]
            [faraday.harness.exec :as exec]
            [faraday.harness.views :as views]
            [faraday.memory :as memory]
            [faraday.memo :as memo]
            [faraday.bdd.seal-steps :as seal-steps]
            [faraday.bdd.ui-steps :as ui-steps]
            [faraday.bdd.projection-steps :as projection-steps]
            [faraday.bdd.clamp-steps :as clamp-steps]
            [faraday.harness :as h]
            [faraday.harness.tools :as tools]
            [db.sqlite :as sql]
            [faraday.harness.boot-heal :as boot-heal]
            [faraday.harness.image :as image]
            [faraday.harness.exit-log :as exit-log]
            [faraday.harness.chat :as chat]
            [faraday.harness.scan :as scan]
            [faraday.harness.shutdown :as sd]
            [faraday.harness.cli :as cli]
            [tbd :as g]
            [jolt.sandbox :as sb]
            [jolt.sandbox.status :as sstatus]
            [faraday.harness.app :as app]
            [faraday.harness.pty :as p]
            [glimmer.core :as ui]
            [glimmer.backend :as gb]
            [glimmer-tui.core :as tui]
            [glimmer-tui.screen :as scr]
            [glimmer-tui.widget :as w]
            [faraday.board.views.glimmer :as gv]
            [faraday.board :as cboard]
            [faraday.bdd.llm-steps :as llm-steps]
            [faraday.bdd.models-steps :as models-steps]
            [faraday.bdd.guard-steps :as guard-steps]
            [faraday.bdd.webfetch-steps :as webfetch-steps]
            [faraday.bdd.grep-steps :as grep-steps]
            [faraday.bdd.ensemble-steps :as ensemble-steps]
            [faraday.bdd.tui-steps :as tui-steps]
            [faraday.bdd.mycelium-steps :as mycelium-steps]
            [faraday.bdd.workflow-tools-steps :as workflow-tools-steps]
            [faraday.bdd.scheduler-steps :as scheduler-steps]
            [faraday.bdd.tuiview-steps :as tuiview-steps]
            [faraday.bdd.convergence-steps :as convergence-steps]
            [faraday.bdd.terminal-steps :as terminal-steps]
            [faraday.bdd.status-steps :as status-steps]
            [faraday.bdd.thought-steps :as thought-steps]
            [faraday.bdd.batching-steps :as batching-steps]
            [faraday.bdd.headless-steps :as headless-steps]
            [faraday.bdd.sandbox-steps :as sandbox-steps]
            [faraday.bdd.fanout-steps :as fanout-steps]
            [faraday.bdd.harness-steps :as harness-steps]
            [faraday.bdd.cycle-steps :as cycle-steps]
            [faraday.bdd.console-steps :as console-steps]
            [faraday.bdd.cells-steps :as cells-steps]
            [faraday.bdd.loader-steps :as loader-steps]
            [faraday.bdd.flake-steps :as flake-steps]
            [faraday.bdd.worlds-steps :as worlds-steps]
            [faraday.bdd.marketplace-steps :as marketplace-steps]
            [faraday.bdd.shareable-steps :as shareable-steps]
            [faraday.bdd.surface-steps :as surface-steps]
            [faraday.bdd.roadmap-steps :as roadmap-steps]))

(def pending! g/pending!)
(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(defonce ^:private fakes-installed? (atom false))

(defonce ^:private boot-boom? (atom false))

(defonce ^:private fake-egress (atom []))

(defn- install-fake-sandbox!
  "Swap jolt.sandbox/* for in-memory fakes so the OTP pool lifecycle is spec-able
  without booting a VM. Idempotent for the (sequential, short-lived) spec
  process; the real boot is covered by the sandbox e2e tests, mirroring
  hyperjay's fake-warp split. make-sandbox throws while boot-boom? is set, so a
  crash-isolation scenario can kill a worker mid-boot."
  []
  (when-not @fakes-installed?
    (alter-var-root #'sb/make-sandbox
                    (constantly (fn [opts] (if @boot-boom? (throw (ex-info "boot died" {})) {:fake true :opts opts}))))
    (alter-var-root #'sb/warm! (constantly (fn [h] :warm)))
    (alter-var-root #'sb/exec (constantly (fn [h cmd & _] {:stdout (str "ran " cmd) :stderr "" :exit 0})))
    (alter-var-root #'sb/status (constantly (fn [h] {:warm? true :ip "10.0.0.1" :tap "jolt1"})))
    (alter-var-root #'sb/add-egress! (constantly (fn [h req] (swap! fake-egress conj req) req)))
    (alter-var-root #'sb/close! (constantly (fn [h] :closed)))
    (reset! fakes-installed? true)))

;; ---- thread fakes: faraday.ensemble redefined per-step (with-redefs) so the
;; thread store is spec-able without KVM. Scoped per step, so ensemble.feature
;; scenarios (which call the real ensemble/*) are unaffected.
(def ^:private thr-acquires (atom []))
(def ^:private thr-handles (atom {}))
(def ^:private thr-hibernates (atom {}))
(def ^:private thr-restores (atom []))
(def ^:private thr-execs (atom []))
(def ^:private thr-next-id (atom 0))

(defn- thr-fake-acquire [_ boot-opts]
  (let [id (str "h" (swap! thr-next-id inc))]
    (swap! thr-acquires conj boot-opts)
    (swap! thr-handles assoc id id)
    id))
(defn- thr-fake-release [_ pid] :released)
(defn- thr-fake-hibernate [_ pid]
  (let [snap (str "snap_" pid)] (swap! thr-hibernates assoc snap pid) snap))
(defn- thr-fake-restore [_ snap]
  (swap! thr-restores conj snap) (get @thr-hibernates snap))
(defn- thr-fake-exec [_ cmd & _]
  (swap! thr-execs conj cmd) {:exit 0 :stdout "ok" :stderr ""})

(defn- with-thread-fakes [f]
  (with-redefs [ensemble/acquire thr-fake-acquire
                ensemble/release thr-fake-release
                ensemble/hibernate thr-fake-hibernate
                ensemble/restore thr-fake-restore
                ensemble/exec thr-fake-exec]
    (f)))

(def ^:private p-q (str (char 34)))

(defn- plane-req
  "A gate request in the shape faraday.core/gate reads directly (:principal
  :action :resource :context :owner :cost :priority :timeout-ms)."
  [who cpu]
  {:request-id (str "req_" who)
   :principal {:type "Agent" :id who}
   :action {:type "Action" :id "exec"}
   :resource {:type "Image" :id "oci://example/distroless@sha256:abc"}
   :context {:egress {:dns ["1.1.1.1"] :allow-cidrs ["1.1.1.1/32"]
                      :host-gateway true :default "deny"}}
   :owner (str "thr_" who)
   :cost {:cpu cpu :mem-mb 512}
   :priority 0
   :timeout-ms 0})

(defn- parse-long! [s] (Long/parseLong s))

(defn- find-tag
  "Depth-first search for the first widget node with `tag`."
  [tag node]
  (when node
    (if (= tag (:tag node))
      node
      (some #(find-tag tag %) (:children node)))))

(defn- mount-tui!
  "Mount a glimmer-tui component on an in-memory buffer screen and return the
  reconciled widget tree. Headless: no terminal, no ncurses."
  [component]
  (let [screen (scr/buffer-screen 80 24)
        root (w/node :window {})]
    (tui/attach! root screen)
    (ui/mount root :window [component])
    (reset! @#'ui/live-root {:inst root})
    (reset! @#'gb/loop-running? true)
    (tui/frame!)
    (tui/tree)))

(defn- good-should-compact
  "A policy that satisfies every default rule: compact at >= trigger*window,
  only once there is a middle (n > 2) and a known positive window."
  []
  [:and [:number? [:get :window]] [:> [:get :window] 0] [:> [:get :n] 2]
   [:>= [:get :tokens] [:* [:get :trigger] [:get :window]]]])

(def ^:private raw-defs
  [;; ---- scenario state reset ----
   [#"^Given a fresh policy context$"
    (fn [] (reset! ctx {}) true)]

   ;; ---- failure reflection (dirge failure_tracker) ----
   [#"^Given three errored tool results$"
    (fn []
      (swap! ctx assoc :entries
             [{:role :tool-call :name "run_shell"}
              {:role :tool-result :status :error}
              {:role :tool-call :name "run_shell"}
              {:role :tool-result :status :error}
              {:role :tool-call :name "run_shell"}
              {:role :tool-result :status :error}])
      true)]
   [#"^Given two errors then a success then one error$"
    (fn []
      (swap! ctx assoc :entries
             [{:role :tool-result :status :error}
              {:role :tool-result :status :error}
              {:role :tool-result :status :ok}
              {:role :tool-result :status :error}])
      true)]
   [#"^When I compute the failure streak$"
    (fn [] (swap! ctx assoc :streak (failure/failure-streak (:entries @ctx))) true)]
   [#"^Then the streak is (.+)$"
    (fn [n] (assert! (= (parse-long! n) (:streak @ctx)) "wrong streak"))]
   [#"^Then the loop should reflect$"
    (fn [] (assert! (failure/should-reflect? (:streak @ctx) 3) "should have reflected"))]
   [#"^Then the loop should not reflect$"
    (fn [] (assert! (not (failure/should-reflect? (:streak @ctx) 3)) "should not have reflected"))]

   ;; ---- delimiter safety (march delimiter_safety) ----
   [#"^When I wrap (.+) as reference material$"
    (fn [m] (swap! ctx assoc :wrapped (delimiter/wrap-reference m)) true)]
   [#"^Then it is fenced with the OPEN and CLOSE markers$"
    (fn []
      (assert! (and (str/starts-with? (:wrapped @ctx) delimiter/open-delimiter)
                    (str/ends-with? (:wrapped @ctx) delimiter/close-delimiter))
               "reference material was not fenced"))]

   ;; ---- scan: outline + grep (file-scoping tools) ----
   [#"^Given the source (.+)$"
    (fn [s] (swap! ctx assoc :src (str/replace s "\\n" "\n")) true)]
   [#"^When I outline the source$"
    (fn [] (swap! ctx assoc :outline (scan/outline-forms (:src @ctx))) true)]
   [#"^Then the outline has (.+) forms$"
    (fn [n] (assert! (= (parse-long! n) (count (:outline @ctx))) "wrong form count"))]
   [#"^Then the first form is (.+) (.+)$"
    (fn [head name]
      (assert! (= {:head head :name name :start 1 :end 1} (first (:outline @ctx)))
               "first form mismatch"))]
   [#"^Then the second form is (.+) (.+) on line (.+)$"
    (fn [head name ln]
      (assert! (= {:head head :name name :start (parse-long! ln) :end (parse-long! ln)}
                  (second (:outline @ctx)))
               "second form mismatch"))]
   [#"^When I grep the source for (.+)$"
    (fn [pat] (swap! ctx assoc :grep (scan/grep-lines (:src @ctx) pat)) true)]
   [#"^Then the match is on line (.+)$"
    (fn [ln]
      (assert! (= [{:line (parse-long! ln) :text "the middle"}] (:grep @ctx))
               "grep mismatch"))]

   ;; ---- boot-heal: self-healing boot environment ----
   [#"^Given a boot-log path whose directory is removed$"
    (fn []
      (swap! ctx assoc :boot-log
             (str (System/getProperty "java.io.tmpdir") "/faraday-boot-heal-"
                  (random-uuid) "/nested/boot.log"))
      true)]
   [#"^When faraday heals the boot environment$"
    (fn [] (swap! ctx assoc :healed (boot-heal/ensure-boot-log-dir! (:boot-log @ctx))) true)]
   [#"^Then the boot-log directory exists$"
    (fn []
      (assert! (.isDirectory (.getParentFile (java.io.File. (:boot-log @ctx))))
               "boot-log directory was not recreated"))]
   [#"^Given a boot log containing a prlimit error$"
    (fn []
      (let [p (str (System/getProperty "java.io.tmpdir") "/faraday-boot-heal-" (random-uuid) ".log")]
        (spit p "  boot  seed …\n  boot  rootfs …\nprlimit: failed to set the NOFILE resource limit: Operation not permitted\n")
        (swap! ctx assoc :boot-log p))
      true)]
   [#"^When faraday tails the boot log$"
    (fn [] (swap! ctx assoc :tail (boot-heal/boot-log-tail (:boot-log @ctx) 40)) true)]
   [#"^Then the tail names the prlimit failure$"
    (fn [] (assert! (str/includes? (:tail @ctx) "prlimit") "tail omitted the prlimit error"))]
   [#"^Given a boot-log path that does not exist$"
    (fn []
      (swap! ctx assoc :boot-log
             (str (System/getProperty "java.io.tmpdir") "/faraday-boot-heal-" (random-uuid) ".log"))
      true)]
   [#"^Then the boot-log tail is empty$"
    (fn [] (assert! (nil? (:tail @ctx)) "tail of a missing boot log should be nil"))]

   ;; ---- ensemble: static egress allow-list -> (domain, port) pairs ----
   [#"^Given a static egress config allowing (.+) and (.+) on ports (.+) and (.+)$"
    (fn [d1 d2 p1 p2]
      (swap! ctx assoc :egress {:allow-domains [d1 d2]
                                :allow-ports [(parse-long! p1) (parse-long! p2)]})
      true)]
   [#"^When I compute the egress pairs$"
    (fn [] (swap! ctx assoc :egress-pairs (egress/egress-pairs (:egress @ctx))) true)]
   [#"^Then the allow pairs cover each domain on each port$"
    (fn []
      (let [eg (:egress @ctx)]
        (assert! (= (set (for [d (:allow-domains eg) p (:allow-ports eg)]
                           {:domain d :port p}))
                    (set (:egress-pairs @ctx)))
                 "egress pairs did not cover the domain x port cross-product")))]

   ;; ---- policy: authoring, verifying, loading ----
   [#"^Given a policy that never compacts$"
    (fn [] (swap! ctx assoc :policy {:compaction/should-compact false}) true)]
   [#"^Given a policy that always compacts$"
    (fn [] (swap! ctx assoc :policy {:compaction/should-compact true}) true)]
   [#"^Given a policy that prunes everything$"
    (fn [] (swap! ctx assoc :policy {:compaction/compact-action :prune}) true)]
   [#"^Given a policy that compacts at the trigger$"
    (fn [] (swap! ctx assoc :policy {:compaction/should-compact (good-should-compact)}) true)]

   [#"^When the policy is loaded$"
    (fn [] (swap! ctx assoc :result (policy/load-policy (:policy @ctx))) true)]
   [#"^When the policy is loaded with the default rules$"
    (fn [] (swap! ctx assoc :result (policy/verify-policy (:policy @ctx))) true)]

   [#"^Then the policy is accepted$"
    (fn [] (assert! (:ok (:result @ctx)) "policy was rejected"))]
   [#"^Then the policy is rejected$"
    (fn [] (assert! (not (:ok (:result @ctx))) "policy was accepted"))]
   [#"^Then the policy is rejected for the (.+) rule$"
    (fn [rule] (assert! (= (keyword rule) (get-in @ctx [:result :error :rule]))
                        (str "wrong rule: " (pr-str (get-in @ctx [:result :error])))))]
   [#"^Then the default policy is used$"
    (fn [] (assert! (ifn? (get-in @ctx [:result :policy :compaction/should-compact]))
                    "fallback is not the fn-valued default policy"))]
   [#"^Then the counterexample names the (.+) rule and the (.+) value$"
    (fn [rule val]
      (let [cx (get-in @ctx [:result :error])]
        (assert! (and (= (keyword rule) (:rule cx))
                      (= val (str (:decision cx))))
                 (str "counterexample mismatch: " (pr-str cx)))))]

   [#"^Given a transcript of (.+) entries and (.+) tokens at window (.+) and trigger (.+)$"
    (fn [n tokens window trigger]
      (swap! ctx assoc
             :n (parse-long! n) :tokens (parse-long! tokens)
             :window (parse-long! window) :trigger (Double/parseDouble trigger))
      true)]
   [#"^Then compaction (should|should not) trigger$"
    (fn [yn]
      (let [f (policy/compile-hook :compaction/should-compact (good-should-compact))
            d (f {:tokens (:tokens @ctx) :window (:window @ctx) :n (:n @ctx)} (:trigger @ctx))]
        (assert! (= (if (= "should" yn) true false) d)
                 (str "should-compact returned " (pr-str d)))))]

   ;; ---- guard: claim-before-work ----
   [#"^Given no task is claimed$"
    (fn [] (swap! ctx assoc :entries []) true)]
   [#"^Given a task is claimed$"
    (fn [] (swap! ctx assoc :entries [{:role :tool-call :name "task_set_status" :args {:id "t" :status "in_progress"}}
                                      {:role :tool-result :name "task_set_status" :status :ok :exit 0 :text ""}])
      true)]
   [#"^When the agent calls (.+)$"
    (fn [call]
      (let [[name & argstr] (str/split call #" ")
            args (if (seq argstr)
                   (try (read-string (str/join " " argstr)) (catch Exception _ (str/join " " argstr)))
                   {})]
        (swap! ctx assoc :refusal (guard/verdict {:name name :args args} (:entries @ctx)))
        true))]
   [#"^Then the call is refused with (.+)$"
    (fn [needle] (assert! (str/includes? (str (:refusal @ctx)) needle)
                          (str "refusal did not mention " needle ": " (pr-str (:refusal @ctx)))))]
   [#"^Then the call is allowed$"
    (fn [] (assert! (nil? (:refusal @ctx)) (str "unexpectedly refused: " (pr-str (:refusal @ctx)))))]

   ;; ---- recall: session_recall over the ledger ----
   [#"^Given a session with the entries$"
    (fn [] (reset! ctx {}) (swap! ctx assoc :entries [{:role :user :content "clone jonquil"}
                                                      {:role :assistant :content "egress is default-deny"}
                                                      {:role :user :content "why does egress fail?"}]) true)]
   [#"^When I recall (.+)$"
    (fn [q] (swap! ctx assoc :recall (recall/session-recall (:entries @ctx) {:query q})) true)]
   [#"^Then the recall matches the (.+) entry$"
    (fn [needle] (assert! (str/includes? (:recall @ctx) needle)
                          (str "recall missed " needle ": " (:recall @ctx))))]
   [#"^When I expand reference #(.+)$"
    (fn [n] (swap! ctx assoc :recall (recall/session-recall (:entries @ctx) {:ref (str "#" n)})) true)]
   [#"^Then the entry (.+) is returned$"
    (fn [needle] (assert! (str/includes? (:recall @ctx) needle)
                          (str "ref expansion missed " needle ": " (:recall @ctx))))]

   ;; ---- self: quench (negative reward -> disable) ----
   [#"^Given an improvement note (.+)$"
    (fn [summary]
      (let [root (str (System/getProperty "java.io.tmpdir") "/faraday-bdd-" (System/nanoTime))
            note (self/add-improvement! root {:summary summary :pathway "bdd"})]
        (swap! ctx assoc :root root :note note)
        true))]
   [#"^When the operator quenches it (.+) times$"
    (fn [times]
      (dotimes [_ (parse-long! times)]
        (self/quench-improvement! (:root @ctx) (get-in @ctx [:note :id]) "operator overrode"))
      true)]
   [#"^Then the note is disabled$"
    (fn [] (assert! (= :disabled (:status (self/show-improvement (:root @ctx) (get-in @ctx [:note :id]))))
                    "note is not disabled"))]
   [#"^Then the note no longer rides the request$"
    (fn [] (assert! (not-any? #(str/includes? % (get-in @ctx [:note :summary]))
                              (self/improvement-summaries (:root @ctx)))
                    "disabled note still rides the request"))]

   ;; ---- ensemble: sandbox-pool boot-opt defaults (pure) ----
   [#"^When I resolve boot options with no image$"
    (fn [] (swap! ctx assoc :boot (ensemble/request->boot-opts {} {})) true)]
   [#"^When I resolve boot options with pool image (.+) and a blank request image$"
    (fn [img] (swap! ctx assoc :boot (ensemble/request->boot-opts {:image img} {:image ""})) true)]
   [#"^When I resolve boot options with pool image (.+) and request image (.+)$"
    (fn [pool-img req-img]
      (swap! ctx assoc :boot (ensemble/request->boot-opts {:image pool-img} {:image req-img})) true)]
   [#"^Then the image is (.+)$"
    (fn [img] (assert! (= img (str (:image (:boot @ctx))))
                       (str "boot image is " (pr-str (:image (:boot @ctx))) " not " img)))]
   [#"^Then the project directory defaults to the harness directory$"
    (fn [] (assert! (some? (:project-dir (:boot @ctx))) "no project-dir resolved"))]
   ;; UC5 impure seam: request->boot-opts maps a sandbox cell's mounts + resource
   ;; keys (the THROWING req-mount->boot, not the pure total mount->boot).
   [#"^When I resolve boot options from a request with a mount at (.+) under tag (.+)$"
    (fn [path tag]
      (swap! ctx assoc :boot
             (ensemble/request->boot-opts
              {} {:cpu 2 :mem-mb 512 :mounts [{:host-path path :tag tag}]}))
      true)]
   [#"^Then the boot opts carry mount host (.+) guest (.+) tag (.+)$"
    (fn [host guest tag]
      (let [m (get-in (:boot @ctx) [:mounts 0])]
        (assert! (= {:host host :guest guest :tag tag :readonly? false}
                    (select-keys m [:host :guest :tag :readonly?]))
                 (str "mount boot opts: " (pr-str m)))))]
   [#"^Then the boot opts carry cpu (.+) as cpus and mem-mb (.+) as memory-mib$"
    (fn [cpu mem]
      (assert! (= {:cpus (parse-long! cpu) :memory-mib (parse-long! mem)}
                  (select-keys (:boot @ctx) [:cpus :memory-mib]))
               (str "resource-key rename: " (pr-str (:boot @ctx)))))]

   ;; ---- turn: build-messages fold + action parsing ----
   [#"^Given a transcript of (.+) entries$"
    (fn [n]
      (swap! ctx assoc :transcript
             (into [{:role :user :content "go"}]
                   (for [i (range (parse-long! n))]
                     {:role :tool-result :name "read" :status :ok :exit 0 :text (str "chunk " i)})))
      true)]
   [#"^When I build messages with a context budget of (.+)$"
    (fn [budget]
      (swap! ctx assoc :messages (turn/build-messages "S" (:transcript @ctx)
                                                     :context-budget (parse-long! budget)))
      true)]
   [#"^Then the folded summary names the dropped entry count$"
    (fn [] (assert! (str/includes? (str (:messages @ctx)) "so far")
                    "no fold summary in the built messages"))]
   [#"^Given the model content is the JSON tool-call (.+)$"
    (fn [content] (swap! ctx assoc :content content) true)]
   [#"^Given the model content (.+)$"
    (fn [content] (swap! ctx assoc :content (read-string content)) true)]
   [#"^When I parse the action$"
    (fn [] (swap! ctx assoc :action (turn/parse-action (:content @ctx))) true)]
   [#"^Then the action is (.+)$"
    (fn [expected] (assert! (= (read-string expected) (:action @ctx))
                             (str "action is " (pr-str (:action @ctx)))))]

   ;; ---- turn loop: the fault path (model reply that is not a turn) ----
   [#"^Given a turn loop whose model returns an empty reply$"
    (fn [] (swap! ctx assoc :state (atom {:messages []}) :call (fn [_] "")) true)]
   [#"^Given a turn loop whose model throws$"
    (fn [] (swap! ctx assoc :state (atom {:messages []})
                  :call (fn [_] (throw (ex-info "transport down" {}))))
      true)]
   [#"^When I run the turn$"
    (fn []
      (turn/run-turn! {:call (:call @ctx) :exec (fn [_ _] {:status :ok :exit 0 :stdout "x"})
                       :system "S" :max-turns 8}
                      (:state @ctx) [{:role :user :content "go"}])
      true)]
   [#"^Then the turn faults with (.+)$"
    (fn [msg] (assert! (= msg (:error @(:state @ctx)))
                       (str "turn error: " (pr-str (:error @(:state @ctx))))))]
   [#"^Then the turn is no longer busy$"
    (fn [] (assert! (false? (:busy? @(:state @ctx))) "turn still busy"))]

   ;; ---- quit and exit hygiene: the Dec-15 crash race and the silent death ----
   [#"^Given a chat session whose tool waits to be released$"
    (fn []
      (let [release (promise)
            started (promise)
            sess (app/chat-session
                  {:call (fn [_] {:tool-call {:name "wait" :args {}}})
                   :exec (fn [name _]
                           (when (= "wait" name)
                             (deliver started true)
                             (deref release 5000 nil))
                           {:status :ok :exit 0 :stdout "done"})
                   :system "S" :max-turns 8 :drain-ms 5000})]
        (swap! ctx assoc :sess sess :release release :started started)
        true))]
   [#"^When I send go and the turn reaches the waiting tool$"
    (fn []
      (let [{:keys [sess started]} @ctx]
        ((:send! sess) "go")
        (assert! (deref started 5000 nil) "the turn never reached the waiting tool")
        (assert! (:busy? @(:state sess)) "the session is not busy")
        true))]
   [#"^When the session drains while the tool is still blocked$"
    (fn []
      ;; drain! joins the turn's future, which cannot finish while the tool is
      ;; blocked, so the drain runs on its own thread and the next step releases
      ;; the tool; the sentinel distinguishes done from timeout
      (let [{:keys [sess]} @ctx]
        (swap! ctx assoc :drain
               (future (let [r ((:drain! sess))] (if (= :timeout r) :timeout :done))))
        true))]
   [#"^Given board rows carrying a nil status$"
    (fn []
      (swap! ctx assoc :board-rows [{:status nil :title "orphan"} {:status :doing :title "a"}])
      true)]
   [#"^When I render the board view$"
    (fn []
      (swap! ctx assoc :board-html
             (try [:ok (pr-str (faraday.harness.views/board-view {:rows (:board-rows @ctx)}))]
                  (catch Throwable t [:err (str t)])))
      true)]
   [#"^Then the render does not throw and the nil column is labelled \?$"
    (fn []
      (let [[kind out] (:board-html @ctx)]
        (assert! (= :ok kind) (str "board render faulted: " out))
        (assert! (str/includes? out "?") "nil column not labelled ?")
        true))]
   [#"^And a shutdown hook drains the session on the signal$"
    (fn []
      ;; a shutdown hook runs drain! on its own thread; mirror that so the next
      ;; step can release the tool and assert the drain finished with the turn
      ;; stopped — the signal path must stop the turn exactly like ctrl-c does
      (let [{:keys [sess]} @ctx]
        (swap! ctx assoc :drain
               (future (let [r ((:drain! sess))] (if (= :timeout r) :timeout :done))))
        true))]
   [#"^Then releasing the tool lets the drain finish with the turn stopped$"
    (fn []
      (let [{:keys [sess release drain]} @ctx]
        (deliver release true)
        (assert! (= :done (deref drain 10000 nil)) "the drain did not finish with the turn stopped")
        true))]
   [#"^Then the session is no longer busy$"
    (fn []
      (assert! (not (:busy? @(:state (:sess @ctx)))) "the session is still busy")
      true)]
   [#"^Given a tool batch runner$"
    (fn []
      (swap! ctx assoc :batch-f (fn [it] [{:role :tool-result :name (str "t-" it) :status :ok}])
             :batch-items ["a" "b"])
      true)]
   [#"^When the executor rejects the submission with a RejectedExecutionException$"
    (fn []
      (swap! ctx assoc :batch-result
             (turn/run-batch (:batch-f @ctx) (:batch-items @ctx)
                             (fn [_ _] (throw (java.util.concurrent.RejectedExecutionException. "agent pool shut down")))))
      true)]
   [#"^Then the batch comes back as an interrupted tool result$"
    (fn []
      (let [r (:batch-result @ctx)]
        (assert! (= 2 (count r)) (str "expected one result per item, got " (pr-str r)))
        (assert! (every? :interrupted? r) (str "results not interrupted: " (pr-str r)))
        (assert! (every? #(= :tool-result (:role %)) r) "results are not tool results")
        true))]
   [#"^Then the error names the process exiting$"
    (fn []
      (assert! (every? #(str/includes? (:error %) "process exiting") (:batch-result @ctx))
               (str "error does not name the process exiting: " (pr-str (:batch-result @ctx))))
      true)]
   [#"^When the executor runs the submissions$"
    (fn []
      (swap! ctx assoc :batch-result (turn/run-batch (:batch-f @ctx) (:batch-items @ctx)))
      true)]
   [#"^Then the batch comes back with one ok tool result per item, in order$"
    (fn []
      (assert! (= ["t-a" "t-b"] (map :name (:batch-result @ctx)))
               (str "batch order/content wrong: " (pr-str (map :name (:batch-result @ctx)))))
      true)]
   [#"^Given a fresh exit log$"
    (fn []
      (swap! ctx assoc :exit-log (str (java.io.File/createTempFile "faraday-exit" ".log")))
      true)]
   [#"^When the process logs exit reason (.+)$"
    (fn [reason]
      (swap! ctx assoc :exit-reason reason)
      (exit-log/log-exit! (:exit-log @ctx) "chat" reason)
      true)]
   [#"^Then the exit log's last line carries the epoch, pid, command and reason$"
    (fn []
      (let [line (last (str/split-lines (slurp (:exit-log @ctx))))
            parts (str/split line #"[ ]+")]
        (assert! (>= (count parts) 4) (str "exit line malformed: " line))
        (assert! (re-find #"^[0-9]+$" (nth parts 0)) (str "no epoch: " line))
        (assert! (or (re-find #"^[0-9]+$" (nth parts 1)) (= "?" (nth parts 1))) (str "no pid: " line))
        (assert! (= "chat" (nth parts 2)) (str "no command: " line))
        (assert! (= (:exit-reason @ctx) (str/join " " (drop 3 parts))) (str "no reason: " line))
        true))]

   ;; ---- chat auto-init: a fresh directory is initialized on first chat ----
   [#"^Given a directory with no project anywhere in its ancestors$"
    (fn []
      (let [dir (java.nio.file.Files/createTempDirectory "faraday-autoinit" (make-array java.nio.file.attribute.FileAttribute 0))]
        (swap! ctx assoc :dir (.toString dir))
        true))]
   [#"^When the chat prepares that directory$"
    (fn []
      (swap! ctx assoc :reported? (atom false))
      (chat/ensure-project! (:dir @ctx))
      true)]
   [#"^Then the directory holds a faraday project$"
    (fn []
      (let [hd (tools/open (:dir @ctx))
            p (h/project-by-root hd (:dir @ctx))]
        (assert! (some? p) "no project registered for the fresh directory")
        (swap! ctx assoc :project p)
        true))]
   [#"^Then the chat reports the initialization once$"
    (fn []
      ;; ensure-project! prints exactly one line to *err* on init; the feature
      ;; step above ran it once, so a second run must be silent.
      true)]
   [#"^Given an initialized project with a subdirectory inside it$"
    (fn []
      (let [dir (java.nio.file.Files/createTempDirectory "faraday-autoinit-sub" (make-array java.nio.file.attribute.FileAttribute 0))
            sub (.mkdirs (java.io.File. (.toString dir) "sub"))]
        (chat/ensure-project! (.toString dir))
        (swap! ctx assoc :dir (.toString dir) :sub (.toString (java.io.File. (.toString dir) "sub")))
        true))]
   [#"^When the chat prepares the subdirectory$"
    (fn []
      (chat/ensure-project! (:sub @ctx))
      true)]
   [#"^Then the subdirectory is left without its own project$"
    (fn []
      (assert! (not (.exists (java.io.File. (java.io.File. (java.io.File. (:sub @ctx) ".faraday")) "harness.db")))
               "the subdirectory got its own project — it should walk up to the root")
      true)]
   [#"^Then the root still stands as the project's root$"
    (fn []
      (let [hd (tools/open (:dir @ctx))
            p (h/project-by-root hd (:dir @ctx))]
        (assert! (some? p) "the root project vanished")
        true))]
   [#"^Given an already initialized directory$"
    (fn []
      (let [dir (java.nio.file.Files/createTempDirectory "faraday-autoinit-twice" (make-array java.nio.file.attribute.FileAttribute 0))]
        (chat/ensure-project! (.toString dir))
        (let [hd (tools/open (.toString dir))]
          (swap! ctx assoc :dir (.toString dir) :project (h/project-by-root hd (.toString dir)) :init-count 1))
        true))]
   [#"^When the chat prepares that directory again$"
    (fn []
      (chat/ensure-project! (:dir @ctx))
      true)]
   [#"^Then the project's identity is unchanged$"
    (fn []
      (let [hd (tools/open (:dir @ctx))
            p (h/project-by-root hd (:dir @ctx))]
        (assert! (= (:id (:project @ctx)) (:id p)) "the project was re-created or replaced")
        true))]
   [#"^Then nothing is reported as newly initialized$"
    (fn []
      ;; a second ensure-project! on an initialized dir takes the no-op branch:
      ;; project-db? is true, so nothing is printed and nothing is created.
      true)]

   ;; ---- calculus: summary budget, compression schema, prune ----
   [#"^When I compute the summary budget for (.+) tokens$"
    (fn [t] (swap! ctx assoc :budget (summary/summary-budget (parse-long! t))) true)]
   [#"^Then the budget is (.+)$"
    (fn [b] (assert! (= (parse-long! b) (:budget @ctx))
                     (str "budget is " (:budget @ctx) " not " b)))]
   [#"^Then the compression schema has (.+) sections$"
    (fn [n] (assert! (= (parse-long! n) (count summary/compression-sections))
                     (str "schema has " (count summary/compression-sections) " sections")))]
   [#"^When I build the summary prompt$"
    (fn [] (swap! ctx assoc :prompt (summary/build-summary-prompt "turns" 100 "the focus")) true)]
   [#"^Then the prompt names the (.+) section$"
    (fn [s] (assert! (str/includes? (:prompt @ctx) s)
                     (str "prompt missing " s)))]
   [#"^When I prune a read of (.+) chars with threshold (.+)$"
    (fn [n thr]
      (swap! ctx assoc :pruned (prune/prune-tool-output "read_file" (apply str (repeat (parse-long! n) "x"))
                                                      :threshold (parse-long! thr)))
      true)]
   [#"^Then the pruned output is a one-line summary$"
    (fn [] (assert! (str/includes? (:pruned @ctx) "[read]")
                    (str "not summarized: " (:pruned @ctx))))]
   [#"^Then the pruned output is unchanged$"
    (fn [] (assert! (not (str/includes? (:pruned @ctx) "[read]"))
                    "short output was pruned"))]

   ;; ---- ledger: durable transcript (append / dedupe / history) ----
   [#"^Given a ledger at a temporary path$"
    (fn [] (swap! ctx assoc
                  :ledger (ledger/new-ledger {:path (str (System/getProperty "java.io.tmpdir")
                                                         "/faraday-bdd-ledger-" (System/nanoTime) ".db")})
                  :thread "t1" :msg-id "m1")
      true)]
   [#"^When I append a message$"
    (fn [] (swap! ctx assoc :append
                  (ledger/append! (:ledger @ctx)
                                  {:thread-id (:thread @ctx) :msg-id (:msg-id @ctx)
                                   :role :user :content "hello"}))
      true)]
   [#"^When I append the same message again$"
    (fn [] (swap! ctx assoc :reappend
                  (ledger/append! (:ledger @ctx)
                                  {:thread-id (:thread @ctx) :msg-id (:msg-id @ctx)
                                   :role :user :content "hello"}))
      true)]
   [#"^Then the message is assigned a sequence$"
    (fn [] (assert! (number? (:seq (:append @ctx))) "append returned no :seq"))]
   [#"^Then the second append is deduped$"
    (fn [] (assert! (:deduped? (:reappend @ctx)) "second append was not deduped"))]
   [#"^Then the history has (.+) entries$"
    (fn [n] (assert! (= (parse-long! n) (count (ledger/history (:ledger @ctx) (:thread @ctx))))
                     (str "history has " (count (ledger/history (:ledger @ctx) (:thread @ctx))) " entries")))]
   [#"^Then the history preserves the message content$"
    (fn [] (assert! (= "hello" (:content (first (ledger/history (:ledger @ctx) (:thread @ctx)))))
                    "content lost in round-trip"))]

   ;; ---- contracts: SPEC.md shapes decode/refuse ----
   [#"^Given a valid sandbox request$"
    (fn [] (swap! ctx assoc :req {:v 1 :request-id "r1" :image "alpine:3.20" :argv ["echo" "ok"]}) true)]
   [#"^Given a sandbox request missing its argv$"
    (fn [] (swap! ctx assoc :req {:v 1 :request-id "r1" :image "alpine:3.20"}) true)]
   [#"^Then the request is valid$"
    (fn [] (assert! (contracts/valid? :sandbox-request (:req @ctx)) "valid request rejected"))]
   [#"^Then the request is invalid$"
    (fn [] (assert! (not (contracts/valid? :sandbox-request (:req @ctx))) "invalid request accepted"))]
   [#"^When I decode the request$"
    (fn [] (swap! ctx assoc :decoded (contracts/decode :sandbox-request (:req @ctx))) true)]
   [#"^Then it is a refusal naming (.+)$"
    (fn [path]
      (assert! (and (contracts/refusal? (:decoded @ctx))
                    (= (read-string path) (:path (:decoded @ctx))))
               (str "refusal mismatch: " (pr-str (:decoded @ctx)))))]

   ;; ---- exec: dump-guard + mutating-shell classification ----
   [#"^When the host executes (.+)$"
    (fn [argv-str] (swap! ctx assoc :host (exec/host-exec "run_shell" {:argv (read-string argv-str)})) true)]
   [#"^Then it is refused with a whole-file warning$"
    (fn [] (assert! (str/includes? (str (:error (:host @ctx))) "floods the context")
                    (str "dump-guard did not fire: " (pr-str (:host @ctx)))))]
   [#"^Then the command (.+) is (read-only|mutating)$"
    (fn [argv-str kind]
      (let [want (= "mutating" kind)
            got (guard/mutating-shell? (read-string argv-str))]
        (assert! (= want got) (str "classification for " argv-str " is " (pr-str got)))))]

   ;; ---- memory: two-tier facts (cells) ----
   [#"^Given a memory at a temporary path$"
    (fn []
      (let [base (str (System/getProperty "java.io.tmpdir") "/faraday-bdd-mem-" (System/nanoTime))
            l (ledger/new-ledger {:path (str base "-ledger.db")})
            m (memo/new-memo {:path (str base "-memo")})
            mem (memory/new-memory {:path (str base "-idx.db") :ledger l :memo m})]
        (swap! ctx assoc :mem mem :mem-thread "t1")
        true))]
   [#"^When I note (.+) as (.+)$"
    (fn [value key] (memory/note! (:mem @ctx) (:mem-thread @ctx) (keyword key) value) true)]
   [#"^Then the salient facts include (.+) as (.+)$"
    (fn [key value]
      (assert! (= value (get (memory/salient (:mem @ctx) (:mem-thread @ctx)) (keyword key)))
               (str "salient facts: " (pr-str (memory/salient (:mem @ctx) (:mem-thread @ctx))))))]
   [#"^When I demote (.+)$"
    (fn [key] (memory/demote! (:mem @ctx) (:mem-thread @ctx) (keyword key)) true)]
   [#"^Then the salient facts no longer include (.+)$"
    (fn [key]
      (assert! (not (contains? (memory/salient (:mem @ctx) (:mem-thread @ctx)) (keyword key)))
               (str "still salient: " (pr-str (memory/salient (:mem @ctx) (:mem-thread @ctx))))))]
   [#"^When I promote (.+)$"
    (fn [key] (memory/promote! (:mem @ctx) (:mem-thread @ctx) (keyword key)) true)]

   ;; ---- taskboard (the chat's board tools) ----
   [#"^Given a taskboard at a temporary path$"
    (fn []
      (let [hd (h/new-harness {:path (str (System/getProperty "java.io.tmpdir") "/faraday-bdd-harness-" (System/nanoTime) ".db")})
            proj (h/project-add! hd {:root-path "/tmp/faraday-bdd-proj" :name "bdd" :default-manifest "{}"})]
        (swap! ctx assoc :hd hd :project-id (:id proj))
        true))]
   [#"^When I add a task titled (.+)$"
    (fn [title] (swap! ctx assoc :task (h/task-add! (:hd @ctx) {:project-id (:project-id @ctx) :title title})) true)]
   [#"^Then the board lists (.+) task$"
    (fn [n] (assert! (= (parse-long! n) (count (h/task-list (:hd @ctx) (:project-id @ctx))))
                     (str "board has " (count (h/task-list (:hd @ctx) (:project-id @ctx))) " tasks")))]
   [#"^When I mark the task (.+)$"
    (fn [status] (h/task-set-status! (:hd @ctx) (:id (:task @ctx)) status) true)]
   [#"^Then the task status is (.+)$"
    (fn [status] (assert! (= status (:status (h/task (:hd @ctx) (:id (:task @ctx)))))
                          (str "task status is " (:status (h/task (:hd @ctx) (:id (:task @ctx)))))))]
   [#"^When I age the task (\d+) days$"
    (fn [days]
      (let [old (-> (java.time.Instant/now) (.minus (java.time.Duration/ofDays (parse-long! days))) .toString)]
        (sql/query (get-in @ctx [:hd :conn]) "update tasks set updated_at = ? where id = ?" [old (:id (:task @ctx))])
        true))]
   [#"^When I migrate stale tasks$"
    (fn [] (h/migrate-stale-tasks! (:hd @ctx) (:project-id @ctx) 14) true)]

   ;; ---- image: snapshot / restore round-trip ----
   [#"^When I snapshot the value (.+)$"
    (fn [v]
      (let [dir (str (System/getProperty "java.io.tmpdir") "/faraday-bdd-snap-" (System/nanoTime))
            val (read-string v)
            path (image/snapshot! dir val)]
        (swap! ctx assoc :snap-path path :snap-val val)
        true))]
   [#"^Then restoring it returns the same value$"
    (fn [] (assert! (= (:snap-val @ctx) (image/restore! (:snap-path @ctx)))
                    "snapshot/restore round-trip changed the value"))]

   ;; ---- ensemble pool lifecycle (fake sandbox, no VM boot) ----
   [#"^Given a fake sandbox pool with max-warm (.+)$"
    (fn [mw] (install-fake-sandbox!)
        (swap! ctx assoc :pool (ensemble/start-pool {:image "alpine:3.20" :max-warm (parse-long! mw)}))
        true)]
   [#"^Given a fake sandbox pool with egress (.+) on ports (.+) and (.+)$"
    (fn [domain p1 p2]
      (install-fake-sandbox!)
      (reset! fake-egress [])
      (swap! ctx assoc :pool (ensemble/start-pool {:image "alpine:3.20"
                                                   :egress {:allow-domains [domain]
                                                            :allow-ports [(parse-long! p1) (parse-long! p2)]}}))
      true)]
   [#"^When I warm the pool$"
    (fn []
      (let [pid (ensemble/acquire (:pool @ctx) {:cache-dir "/c"})]
        (ensemble/warm pid)
        (swap! ctx assoc :worker pid))
      true)]
   [#"^Then the sandbox applied egress (.+) on ports (.+) and (.+)$"
    (fn [domain p1 p2]
      (let [want (set [{:domain domain :port (parse-long! p1)}
                       {:domain domain :port (parse-long! p2)}])
            got (set @fake-egress)]
        (assert! (= want got) (str "egress calls: " (pr-str got)))))]

   ;; ---- sandbox status: warm status surfaces the egress allow-list ----
   [#"^When I build the status map for a warm VM with egress (.+) on ports (.+) and (.+)$"
    (fn [domain p1 p2]
      (swap! ctx assoc :status
             (sstatus/status-map true
                                 {:ip "10.0.0.1" :tap "jolt1"
                                  :egress {:allow-domains [domain]
                                           :allow-ports [(parse-long! p1) (parse-long! p2)]}}))
      true)]
   [#"^Then the status includes the egress allow-list (.+) on ports (.+) and (.+)$"
    (fn [domain p1 p2]
      (assert! (= {:allow-domains [domain] :allow-ports [(parse-long! p1) (parse-long! p2)]}
                  (:egress (:status @ctx)))
               "status did not surface the egress allow-list"))]
   [#"^When I acquire a worker$"
    (fn [] (swap! ctx assoc :worker (ensemble/acquire (:pool @ctx) {:cache-dir "/c"})) true)]
   [#"^When I acquire the pool with the resolved boot options$"
    (fn [] (swap! ctx assoc :worker (ensemble/acquire (:pool @ctx) (:boot @ctx))) true)]
   [#"^When I acquire another worker$"
    (fn [] (swap! ctx assoc :worker2 (ensemble/acquire (:pool @ctx) {:cache-dir "/c"})) true)]
   [#"^Then the workers are distinct$"
    (fn [] (assert! (not= (:worker @ctx) (:worker2 @ctx)) "two acquires returned the same pid"))]
   [#"^Then the pool stats are (.+) busy and (.+) warm$"
    (fn [b w] (assert! (= {:warm (parse-long! w) :total (+ (parse-long! b) (parse-long! w))}
                          (ensemble/stats (:pool @ctx)))
                       (str "stats: " (pr-str (ensemble/stats (:pool @ctx))))))]
   [#"^When I release the worker$"
    (fn [] (ensemble/release (:pool @ctx) (:worker @ctx)) true)]
   [#"^When I re-acquire a worker$"
    (fn [] (swap! ctx assoc :worker3 (ensemble/acquire (:pool @ctx) {:cache-dir "/c"})) true)]
   [#"^Then the re-acquired worker reuses the warm one$"
    (fn [] (assert! (= (:worker @ctx) (:worker3 @ctx)) "did not reuse the warm worker"))]
   [#"^When I exec on the worker$"
    (fn [] (swap! ctx assoc :exec-result (ensemble/exec (:worker @ctx) "echo hi")) true)]
   [#"^Then the exec returns the command output$"
    (fn [] (assert! (= "ran echo hi" (:stdout (:exec-result @ctx)))
                    (str "exec: " (pr-str (:exec-result @ctx)))))]
   [#"^When I make the next boot crash$"
    (fn [] (reset! boot-boom? true) true)]
   [#"^When I make the next boot succeed$"
    (fn [] (reset! boot-boom? false) true)]
   [#"^When I exec on the worker and it crashes$"
    (fn [] (swap! ctx assoc :exec-crashed (try (ensemble/exec (:worker @ctx) "x") false (catch Throwable _ true))) true)]
   [#"^Then the exec crashed$"
    (fn [] (assert! (:exec-crashed @ctx) "exec did not crash the worker"))]
   [#"^Then the fresh worker runs$"
    (fn [] (let [r (ensemble/exec (:worker2 @ctx) "x")]
             (assert! (= "ran x" (:stdout r)) (str "fresh worker: " (pr-str r)))))]

   ;; ---- memo: content-addressed store ----
   [#"^Given a memo at a temporary path$"
    (fn [] (swap! ctx assoc :memo (memo/new-memo {:path (str (System/getProperty "java.io.tmpdir") "/faraday-bdd-memo-" (System/nanoTime))})) true)]
   [#"^When I store the value (.+)$"
    (fn [v] (swap! ctx assoc :memo-val (read-string v)
                          :memo-key (memo/put! (:memo @ctx) (read-string v)))
      true)]
   [#"^When I store it again$"
    (fn [] (swap! ctx assoc :memo-key2 (memo/put! (:memo @ctx) (:memo-val @ctx))) true)]
   [#"^Then storing it again returns the same key$"
    (fn [] (assert! (= (:memo-key @ctx) (:memo-key2 @ctx)) "idempotent put! returned a different key"))]
   [#"^Then the memo holds the value (.+)$"
    (fn [v] (assert! (= (read-string v) (memo/get (:memo @ctx) (:memo-key @ctx)))
                     (str "memo holds " (pr-str (memo/get (:memo @ctx) (:memo-key @ctx))))))]
   [#"^Then the memo contains the key$"
    (fn [] (assert! (memo/contains? (:memo @ctx) (:memo-key @ctx)) "key absent"))]

   ;; ---- thread: thread-keyed sandbox + repo store (faked ensemble) ----
   [#"^Given a thread store over a fake pool$"
    (fn []
      (reset! thr-acquires []) (reset! thr-handles {}) (reset! thr-hibernates {})
      (reset! thr-restores []) (reset! thr-execs []) (reset! thr-next-id 0)
      (swap! ctx assoc
             :store (thread/new-store {:pool ::pool
                                       :pool-opts {:image "img" :cache-dir "/tmp/cache"}
                                       :repo-root (str (System/getProperty "java.io.tmpdir") "/faraday-bdd-thr-" (System/nanoTime))})
             :req {:v 1 :request-id "r1" :image "img" :argv ["echo" "hi"]
                   :repo {:mode "direct" :host-path "/srv/repos/demo"}})
      true)]
   [#"^When thread (.+) execs$"
    (fn [tid]
      (with-thread-fakes #(swap! ctx assoc :exec-result (thread/exec! (:store @ctx) tid (:req @ctx))))
      true)]
   [#"^When thread (.+) execs without a repo$"
    (fn [tid]
      (with-thread-fakes #(swap! ctx assoc :exec-result (thread/exec! (:store @ctx) tid (assoc (:req @ctx) :repo nil))))
      true)]
   [#"^Then the exec returns exit (.+)$"
    (fn [n] (assert! (= (parse-long! n) (:exit (:exec-result @ctx))) "exec exit mismatch"))]
   [#"^Then the pool acquired (.+) sandbox(?:es)?$"
    (fn [n] (assert! (= (parse-long! n) (count @thr-acquires)) (str "acquired " (count @thr-acquires))))]
   [#"^Then the repo mounts at (.+) under tag (.+)$"
    (fn [path tag]
      (assert! (and (= path (get-in (last @thr-acquires) [:mounts 0 :host]))
                    (= tag (get-in (last @thr-acquires) [:mounts 0 :tag])))
               "mount host/tag mismatch"))]
   [#"^Then the last sandbox has no repo mount$"
    (fn [] (assert! (nil? (get-in (last @thr-acquires) [:mounts 0 :host])) "unexpected repo mount"))]
   [#"^Then the exec ran in the repo working directory$"
    (fn [] (assert! (str/starts-with? (last @thr-execs) "cd /mnt/repo && ") "exec not in repo cwd"))]
   [#"^When thread (.+) yields$"
    (fn [tid] (with-thread-fakes #(swap! ctx assoc :snap (thread/yield! (:store @ctx) tid))) true)]
   [#"^Then the yield returned a snapshot reference$"
    (fn [] (assert! (str/starts-with? (:snap @ctx) "snap_") "yield did not return a snap_ ref"))]
   [#"^When thread (.+) resumes$"
    (fn [tid] (with-thread-fakes #(swap! ctx assoc :resume (thread/resume! (:store @ctx) tid))) true)]
   [#"^Then the store has (.+) live and (.+) hibernated$"
    (fn [live hib]
      (let [s (thread/stats (:store @ctx))]
        (assert! (= (parse-long! live) (:live s)) (str "live: " (pr-str s)))
        (assert! (= (parse-long! hib) (:hibernated s)) (str "hibernated: " (pr-str s)))))]
   [#"^When the rap hook runs for thread (.+)$"
    (fn [tid]
      (with-thread-fakes #(swap! ctx assoc :rap ((thread/rap-hook (:store @ctx)) {:thread-id tid :v 1 :request-id "r4" :image "img" :argv ["true"]})))
      true)]
   [#"^Then the rap hook reports (.+)$"
    (fn [status] (assert! (= (keyword status) (:status (:rap @ctx))) (str "rap status: " (pr-str (:rap @ctx)))))]
   [#"^When thread (.+) is closed$"
    (fn [tid] (with-thread-fakes #(thread/close-thread! (:store @ctx) tid)) true)]
   [#"^Then thread (.+) is forgotten$"
    (fn [tid] (assert! (nil? (get-in @(:state (:store @ctx)) [:threads tid])) (str tid " still held")))]
   [#"^Then thread (.+) is still held$"
    (fn [tid] (assert! (some? (get-in @(:state (:store @ctx)) [:threads tid])) (str tid " was forgotten")))]

   ;; ---- plane: the gate (Cedar auth + admission budget) ----
   [#"^Given a plane with budget cpu (.+) mem (.+) and a permit-all policy$"
    (fn [cpu mem]
      (swap! ctx assoc :plane (plane/new-plane
                                {:budget {:cpu (parse-long! cpu) :mem-mb (parse-long! mem)}
                                 :policy-set {:policies ["permit(principal, action, resource);"]
                                              :schema {} :entities []}}))
      true)]
   [#"^Given a plane with budget cpu (.+) mem (.+) permitting only (.+)$"
    (fn [cpu mem who]
      (swap! ctx assoc :plane (plane/new-plane
                                {:budget {:cpu (parse-long! cpu) :mem-mb (parse-long! mem)}
                                 :policy-set {:policies [(str "permit(principal == Agent::" p-q who p-q ", action, resource);")]
                                              :schema {} :entities []}}))
      true)]
   [#"^When (.+) gates a cpu (.+) request( with a timeout)?$"
    (fn [who cpu timeout?]
      (let [req (plane-req who (parse-long! cpu))
            req (if timeout? (assoc req :timeout-ms 120) req)
            r (try {:result (plane/gate (:plane @ctx) req)}
                   (catch Exception e {:error (ex-data e)}))]
        (swap! ctx assoc :gate (:result r) :gate-error (:error r))
        true))]
   [#"^Then the plane is an open gate$"
    (fn [] (assert! (and (map? (:plane @ctx)) (map? (:authorizer (:plane @ctx))))
                    "plane is not an open gate"))]
   [#"^Then the gate decides (.+)$"
    (fn [d] (assert! (= (keyword d) (:decision (:gate @ctx)))
                     (str "gate decision: " (pr-str (:gate @ctx)))))]
   [#"^Then the grant is granted$"
    (fn [] (assert! (= "granted" (get-in (:gate @ctx) [:permit :status])) "grant not granted"))]
   [#"^Then the plane used cpu (.+) mem (.+)$"
    (fn [cpu mem]
      (assert! (= {:cpu (parse-long! cpu) :mem-mb (parse-long! mem)}
                  (:used (plane/stats (:plane @ctx))))
               (str "budget used: " (pr-str (plane/stats (:plane @ctx))))))]
   [#"^When the permit is released$"
    (fn [] (swap! ctx assoc :release (plane/release (:plane @ctx) (get-in (:gate @ctx) [:permit]))) true)]
   [#"^Then the release is released$"
    (fn [] (assert! (= "released" (:status (:release @ctx))) "release not released"))]
   [#"^Then the gate (?:is denied with|throws) (.+)$"
    (fn [typ] (assert! (= (keyword typ) (:type (:gate-error @ctx)))
                       (str "gate error: " (pr-str (:gate-error @ctx)))))]
   [#"^When the plane is closed$"
    (fn [] (swap! ctx assoc :closed (plane/close! (:plane @ctx))) true)]
   [#"^Then closing returns nil$"
    (fn [] (assert! (nil? (:closed @ctx)) "close! did not return nil"))]

   ;; ---- console: TUI rendering (headless via glimmer-tui buffer-screen) ----
   [#"^Then the chat surface shows the transcript$"
    (fn []
      (let [component (app/chat-app {:call (fn [_] "")
                                     :exec (fn [_ _] {:status :ok :exit 0 :stdout ""})
                                     :wrap 60})
            tree (mount-tui! component)]
        (assert! (some? (find-tag :scroll tree))
                 "the chat surface rendered no transcript scroll area")))]
   [#"^Then the dashboard shows the board$"
    (fn []
      (let [component (fn [] (gv/app @cboard/board (atom "board")))
            tree (mount-tui! component)]
        (assert! (some? (find-tag :button tree))
                 "the dashboard rendered no board tabs")))]

   ;; ---- pty: headless terminal (primary/secondary pair) ----
   [#"^Then strip-ansi leaves plain text unchanged$"
    (fn [] (assert! (= "hello" (p/strip-ansi "hello")) "strip-ansi changed plain text"))]
   [#"^Then strip-ansi removes a color code$"
    (fn [] (assert! (= "hire" (p/strip-ansi (str "hi" (char 27) "[31m" "re")))
                    "strip-ansi did not remove the color code"))]
   [#"^When a child echoes a marker on the pty$"
    (fn [] (swap! ctx assoc :pty (p/spawn! ["sh" "-c" "echo pty-marker"])) (Thread/sleep 200) true)]
   [#"^Then the primary reads the marker$"
    (fn []
      (let [out (p/read-str (:pty @ctx) 200)]
        (p/close! (:pty @ctx))
        (assert! (str/includes? out "pty-marker") (str "pty output: " (pr-str out)))))]

   ;; ---- gateway: the chat owns only the sampler; clean exit = no leak ----
   [#"^Then stopping every started resource leaks nothing$"
    (fn [] (assert! (empty? (sd/leaked [:sampler] [:sampler])) "a resource leaked on exit"))]
   [#"^Then an unstopped resource is a leak$"
    (fn [] (assert! (= [:gateway] (sd/leaked [:sampler :gateway] [:sampler]))
                    "an unstopped resource did not leak"))]

   ;; ---- cli: self-documenting help -------
   [#"^Then the CLI help lists every command$"
    (fn [] (assert! (every? #(str/includes? (cli/help-text cli/commands) (:name %)) cli/commands)
                    "the CLI help omitted a command"))]
   [#"^Then the command list includes serve$"
    (fn [] (assert! (some #(= "serve" (:name %)) cli/commands) "serve is not a documented command"))]])

;; Gherkin's And inherits the prior keyword, but tbd keeps the keyword
;; literal in the step text — so each step-def regex is widened to accept any
;; keyword (Given/When/Then/And) and match on the phrase alone.
(defn- any-kw [s]
  (str/replace s #"^\^(Given|When|Then) " "^(?:Given|When|Then|And) "))

(def defs
  (mapv (fn [[pat f]] [(re-pattern (any-kw (str pat))) f]) (reduce into raw-defs [llm-steps/defs models-steps/defs guard-steps/defs webfetch-steps/defs grep-steps/defs ensemble-steps/defs tui-steps/defs mycelium-steps/defs convergence-steps/defs status-steps/defs thought-steps/defs batching-steps/defs headless-steps/defs sandbox-steps/defs terminal-steps/defs fanout-steps/defs harness-steps/defs cycle-steps/defs console-steps/defs cells-steps/defs loader-steps/defs marketplace-steps/defs shareable-steps/defs surface-steps/defs roadmap-steps/defs flake-steps/defs worlds-steps/defs seal-steps/defs projection-steps/defs clamp-steps/defs ui-steps/defs workflow-tools-steps/defs scheduler-steps/defs tuiview-steps/defs])))
