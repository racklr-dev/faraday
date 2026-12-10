;; faraday.bdd.sandbox-steps - Gherkin steps for the sandbox memory feature
;; (spec/sandbox_memory.feature). Drives the pure halves only: config's
;; resolve-sandbox (the knob and its bounds) and sandbox-memory/set! against a
;; fake factory, so no scenario boots a VM or needs KVM. Joins steps.clj raw-defs
;; before any-kw widening.
(ns faraday.bdd.sandbox-steps
  (:require [clojure.data.json :as json]
            [clojure.string :as str]
            [faraday.harness.config :as config]
            [faraday.harness.sandbox-memory :as sm]
            [jolt.gherkin :as g]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(defn- write-settings [m]
  (let [f (str (System/getProperty "java.io.tmpdir") "/sb-bdd-" (System/nanoTime) ".json")]
    (spit f (json/write-str m))
    f))

(defn- resolve-from
  "Resolve the sandbox surface from a settings map, the way the chat does."
  [settings]
  (let [f (write-settings settings)
        cfg (config/load-config {:settings-file f :auth-file "/nonexistent"})]
    [cfg (config/resolve-sandbox cfg)]))

(defn- fake-factory
  "A factory whose :reconfigure! records what it was asked for instead of
  booting a VM. {:asked atom, :factory map}."
  []
  (let [asked (atom [])]
    {:asked asked
     :factory {:reconfigure! (fn [opts]
                               (swap! asked conj opts)
                               {:ok true :memory-mib (:memory-mib opts)
                                :status {:warm? true}})}}))

(def defs
  [;; -- the knob ------------------------------------------------------------
   [#"^Given a settings sandbox with memory_mib (\d+) and max_memory_mib (\d+)$"
    (fn [m ceiling]
      (swap! ctx assoc :settings {:sandbox {:memory_mib (Integer/parseInt m)
                                            :max_memory_mib (Integer/parseInt ceiling)}})
      true)]
   [#"^Given a settings sandbox with memory_mib (\d+)$"
    (fn [m] (swap! ctx assoc :settings {:sandbox {:memory_mib (Integer/parseInt m)}}) true)]
   [#"^Given a settings sandbox with no memory$"
    (fn [] (swap! ctx assoc :settings {:sandbox {}}) true)]
   [#"^When I resolve the sandbox surface$"
    (fn [] (let [f (write-settings (:settings @ctx))
                 cfg (config/load-config {:settings-file f :auth-file "/nonexistent"})
                 s (try {:sandbox (config/resolve-sandbox cfg)}
                        (catch Exception e {:refused (ex-message e)}))]
             (swap! ctx assoc :cfg cfg :sandbox (:sandbox s) :refused (:refused s))
             true))]
   [#"^Then the guest memory is (\d+)$"
    (fn [n] (assert! (= (Integer/parseInt n) (:memory-mib (:sandbox @ctx)))
                     (str "guest memory: " (pr-str (:memory-mib (:sandbox @ctx)))))
           true)]
   [#"^Then the guest memory is unset$"
    (fn [] (assert! (nil? (:memory-mib (:sandbox @ctx)))
                    (str "expected no memory, got " (pr-str (:memory-mib (:sandbox @ctx)))))
           true)]
   [#"^Then resolving the sandbox refuses, naming \"([^\"]+)\"$"
    (fn [needle]
      (assert! (and (:refused @ctx) (str/includes? (:refused @ctx) needle))
               (str "no refusal naming " needle "; got " (pr-str (:refused @ctx))))
      true)]
   ;; -- the tool ------------------------------------------------------------
   [#"^Given a fake sandbox factory$"
    (fn [] (swap! ctx assoc :ff (fake-factory)) true)]
   [#"^When the agent asks for the guest memory$"
    (fn [] (swap! ctx assoc :reply (sm/set! {} (:factory (:ff @ctx)) {})) true)]
   [#"^When the agent asks for (\d+) MiB$"
    (fn [n] (swap! ctx assoc :reply
                            (sm/set! {} (:factory (:ff @ctx)) {:memory-mib (Integer/parseInt n)}))
           true)]
   [#"^Then the reply reports the current allocation$"
    (fn [] (assert! (and (= :ok (:status (:reply @ctx)))
                         (str/includes? (:stdout (:reply @ctx)) "sandbox_memory"))
                    (str "reply: " (pr-str (:reply @ctx))))
           true)]
   [#"^Then the pool was never asked$"
    (fn [] (assert! (empty? @(:asked (:ff @ctx)))
                    (str "the pool was asked: " (pr-str @(:asked (:ff @ctx)))))
           true)]
   [#"^Then the factory was asked for (\d+) MiB$"
    (fn [n] (assert! (= [{:memory-mib (Integer/parseInt n)}] @(:asked (:ff @ctx)))
                     (str "asked: " (pr-str @(:asked (:ff @ctx)))))
           true)]
   [#"^Then the reply names the new size$"
    (fn [] (assert! (str/includes? (:stdout (:reply @ctx)) "2048")
                    (str "reply: " (pr-str (:reply @ctx))))
           true)]])
