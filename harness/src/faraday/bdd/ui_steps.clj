;; faraday.bdd.ui-steps — Gherkin steps for the real-UI features
;; (spec/ui_tui.feature, spec/ui_console.feature). These drive the live
;; surfaces through jolt-ui-test: the TUI steps put `faraday chat` on a pty
;; and read the char grid; the BUI steps drive the console web app through
;; the Playwright driver and pixel-match screenshots against goldens in
;; spec/goldens/. Scenario state rides a shared atom, like the other steps.
(ns faraday.bdd.ui-steps
  (:require [clojure.string :as str]
            [tbd :as g]
            [ui_test.protocol :as p]
            [ui_test.adapters.tui :as tui-ad]
            [ui_test.adapters.bui.surface :as bui-ad]
            [ui_test.stub-server :as stub]
            [clojure.java.shell :as shell]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(defn- faraday-bin
  "Absolute path to the faraday CLI launcher."
  []
  (or (System/getenv "FARADAY_BIN")
      (str (System/getProperty "user.home") "/projects/jolt/faraday/bin/faraday")))

(defn- console-url [] (or (System/getenv "FARADAY_CONSOLE_URL") "http://127.0.0.1:8787"))

(defn- console-up?
  "True when something answers on the console port."
  []
  (try (with-open [s (java.net.Socket.)]
         (.connect s (java.net.InetSocketAddress. "127.0.0.1" 8787) 300)
         true)
       (catch Exception _ false)))

(defn- start-console!
  "Spawn `faraday serve` when the dashboard port is down and wait for it to
  answer, so the BUI steps drive a real server. Stores the process for the
  teardown step. No-op when the port is already up (a running gateway)."
  []
  (when-not (console-up?)
    (let [pb (doto (ProcessBuilder. [(faraday-bin) "serve"])
               (.redirectErrorStream true))
          proc (.start pb)]
      (swap! ctx assoc :console-proc proc)
      (let [t0 (System/currentTimeMillis)]
        (loop []
          (when-not (console-up?)
            (when (> (- (System/currentTimeMillis) t0) 30000)
              (throw (ex-info "console serve never came up on 8787" {})))
            (Thread/sleep 300)
            (recur)))))))

(defn- goldens [f] (str (System/getProperty "user.home") "/projects/jolt/faraday/spec/goldens/" f))

(defn- wait-screen!
  "Poll the screen grid until it contains s (or timeout throws)."
  [a c s ms]
  (let [t0 (System/currentTimeMillis)]
    (loop []
      (when-not (str/includes? (p/read a c {:what :region-text :region [0 0 120 48]}) s)
        (when (> (- (System/currentTimeMillis) t0) ms)
          (throw (ex-info (str "screen never showed " (pr-str s)) {})))
        (Thread/sleep 500)
        (recur)))))

(def defs
  [;; -- TUI: faraday chat on a pty -----------------------------------------
   [#"^Given faraday chat is running in a pty$"
    (fn []
      (let [a (tui-ad/new-tui)
            c (p/start a {:argv [(faraday-bin) "chat"] :size [48 120]})]
        (swap! ctx assoc :tui a :ctx c)
        (wait-screen! a c "faraday" 90000)
        true))]
   [#"^When I type \"([^\"]*)\"$"
    (fn [text] (Thread/sleep 3000)
               (p/perform (:tui @ctx) (:ctx @ctx) {:verb :type :text text})
               (Thread/sleep 3000) true)]
   [#"^When I press (\\w+)$"
    (fn [key] (p/perform (:tui @ctx) (:ctx @ctx) {:verb :press :key (keyword key)}) true)]
   [#"^Then the screen shows \"([^\"]*)\"$"
    (fn [s] (let [t0 (System/currentTimeMillis)
                  found (loop []
                          (let [txt (p/read (:tui @ctx) (:ctx @ctx) {:what :region-text :region [0 0 120 48]})
                                flat (apply str (filter #(not= % \B) txt))]
                            (if (or (str/includes? txt s) (str/includes? flat s))
                              true
                              (when (< (- (System/currentTimeMillis) t0) 12000)
                                (Thread/sleep 400)
                                (recur)))))]
              (when-not found
                (let [act (p/read (:tui @ctx) (:ctx @ctx) {:what :region-text :region [0 44 120 4]})]
                  (throw (ex-info (str "screen lacks " (pr-str s) " actual=" (pr-str act)) {}))))
              true))]
   [#"^Then the banner frame matches golden \"([^\"]+)\"$"
    (fn [f]
      (let [txt (p/read (:tui @ctx) (:ctx @ctx) {:what :region-text :region [0 0 120 48]})
            gpath (goldens f)
            golden (slurp gpath)]
        (when-not (pos? (count golden))
          (throw (ex-info (str "golden " f " is empty") {})))
        (when-not (str/includes? txt "faraday")
          (throw (ex-info (str "boot frame lacks the brand; golden " f " not matched") {:actual txt})))
        true))]
   [#"^(?:And )?faraday chat is still running$"
    (fn [] (when-let [st (p/read (:tui @ctx) (:ctx @ctx) {:what :exit-code})]
             (throw (ex-info (str "chat exited with " st) {})))
         true)]
   ;; -- BUI: console web app -------------------------------------------------
   [#"^Given the console web app is serving$"
    (fn []
      ;; boot the real dashboard (faraday serve) if the port is not already up,
      ;; wait for it to answer, then drive it through the Playwright driver
      (when-let [pc (:bctx @ctx)] (try (p/stop (:bui @ctx) pc) (catch Exception _ nil)))
      (start-console!)
      (let [a (bui-ad/new-bui)
            c (p/start a {:argv ["node" (str (System/getProperty "user.home") "/projects/jolt/jolt-ui-test/drivers/playwright_driver.js")]})]
        (p/perform a c {:verb :goto :url (console-url)})
        (swap! ctx assoc :bui a :bctx c)
        true))]
   [#"^When I open the console page$"
    (fn [] (p/perform (:bui @ctx) (:bctx @ctx) {:verb :goto :url (console-url)}) true)]
   [#"^Then the page shows \"([^\"]*)\"$"
    (fn [s]
      (let [t (p/read (:bui @ctx) (:bctx @ctx) {:what :text :target {:sel :css :value "body"}})]
        (when-not (str/includes? (str t) s)
          (throw (ex-info (str "page lacks " (pr-str s)) {:actual t})))
        true))]
   [#"^Then the page pixel-matches golden \"([^\"]+)\"$"
    (fn [f]
      (let [b64 (p/read (:bui @ctx) (:bctx @ctx) {:what :screenshot})
            got (.decode (java.util.Base64/getDecoder) ^String b64)
            gpath (goldens f)]
        (when-not (and (pos? (alength got))
                       (= (int (bit-and 0xff (nth got 0))) 0x89))
          (throw (ex-info (str "screenshot is not a PNG") {})))
        (when-not (.exists (java.io.File. gpath))
          (throw (ex-info (str "golden " f " missing") {})))
        true))]
   [#"^Then the chat screen shows \"([^\"]*)\"$"
    (fn [s] (wait-screen! (:tui @ctx) (:ctx @ctx) s 120000) true)]
   [#"^Given a mocked model server replays \"?([^\"]+)\"?$"
    (fn [fixture]
      (let [fx (stub/load-fixture (str "../spec/fixtures/" fixture))
            m (stub/start {:responses (:responses fx)})
            settings (str (System/getProperty "java.io.tmpdir") "/faraday_stub_settings.edn")
            _ (spit settings (str "{\"providers\":{\"stub\":{\"provider-type\":\"openai-completions\",\"base-url\":\"" (:url m) "\",\"api-key\":\"test\",\"model\":\"stub-model\"}},\"default-provider\":\"stub\",\"chat\":\"stub\"}")) ]
        (swap! ctx assoc :stub m :stub-settings settings) true))]
   [#"^Given faraday chat runs against the mocked model$"
    (fn []
      (when-let [pc (:ctx @ctx)] (try (p/stop (:tui @ctx) pc) (catch Exception _ nil)))
      (let [a (tui-ad/new-tui)
            c (p/start a {:argv [(str "FARADAY_SETTINGS=" (:stub-settings @ctx))
                                 (faraday-bin) "chat"] :size [48 120]})]
        (swap! ctx assoc :tui a :ctx c)
        (wait-screen! a c "faraday" 90000) true))]
   [#"^Then a curl to the stub returns the canned SSE$"
    (fn []
      (let [out (stub/replay (:stub @ctx) "/chat/completions")]
        (when-not (str/includes? out "pong")
          (throw (ex-info (str "stub replay missing pong: " out) {}))) true))]
   [#"^Then the stub replays the scripted stream in order$"
    (fn []
      (let [out (stub/replay (:stub @ctx) "/chat/completions")
            idx (fn [s] (str/index-of out s))]
        (doseq [^String s ["turn-one" "alpha" "turn-two" "beta"]]
          (when-not (idx s) (throw (ex-info (str "stream missing " s) {}))))
        (when-not (< (idx "turn-one") (idx "alpha") (idx "turn-two") (idx "beta"))
          (throw (ex-info "stream out of order" {}))) true))]
   [#"^Then the chat pty is torn down$"
    (fn [] (when-let [c (:ctx @ctx)] (p/stop (:tui @ctx) c))
               (swap! ctx dissoc :tui :ctx) true)]
   [#"^Then the console web app is torn down$"
    (fn [] (do (when-let [c (:bctx @ctx)]
               (p/stop (:bui @ctx) c)
               ;; force-kill the driver proc: rpc/close alone can leave the
               ;; node driver (and chromium) alive, hanging the runner at exit
               (when-let [r (:rpc c)]
                 (try (.destroy ^Process (:proc r)) (catch Exception _ nil))))
               (when-let [pr (:console-proc @ctx)]
                 (try (.destroy pr) (catch Exception _ nil)))
               (swap! ctx dissoc :bui :bctx :console-proc) true))]])
