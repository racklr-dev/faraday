;; faraday.harness.llm streaming suite (BDD layer, Scenari).
;; Executable specification: the scenarios live in llm_stream.feature (Gherkin
;; Given/When/Then) and these step definitions bind them to the REAL
;; stream-http transport against the deterministic local SSE fixture in
;; sse_server.py. This is the layer that catches the class of regression the
;; unit + property suites cannot: the actual curl subprocess + reader thread.
;;
;; Run: cd harness && jolt run test/faraday/llm_stream_scenari_test.clj
(ns faraday.llm-stream-scenari-test
  (:require [clojure.test :refer [is run-tests]]
            [clojure.string :as str]
            [clojure.data.json :as json]
            [scenari.v2.core :refer [defgiven defwhen defthen deffeature]]
            [faraday.harness.llm :as llm]))

(def ^:private py-server "test/faraday/sse_server.py")
(def ^:private spawned (atom []))

(defn- fresh-port [] (+ 19000 (rand-int 500)))

(defn- spawn-spec! [spec]
  (let [port (fresh-port)
        spec-file (str (System/getProperty "java.io.tmpdir") "/faraday-scenari-spec-" port ".json")]
    (spit spec-file (json/write-str spec))
    (let [proc (-> (ProcessBuilder. ["python3" py-server (str port) spec-file])
                   (.redirectErrorStream true)
                   (.start))]
      (swap! spawned conj {:proc proc :file spec-file})
      (Thread/sleep 350)
      {:port port :proc proc})))

(defn- cleanup! []
  (doseq [{:keys [proc file]} @spawned]
    (try (.destroyForcibly proc) (catch Throwable _ nil))
    (try (.delete (java.io.File. ^String file)) (catch Throwable _ nil)))
  (reset! spawned []))

(defn- base-state [port]
  {:port port
   :cfg {:base-url (str "http://127.0.0.1:" port)
         :api-key "test" :model "test" :stream true :temperature 0}
   :messages [{:role "user" :content "hi"}]
   :on-delta (fn [_] nil)})

(defn- plain-frames [tok1 tok2 fin]
  [{:choices [{:index 0 :delta {:role "assistant" :content ""} :finish_reason nil}]}
   {:choices [{:index 0 :delta {:content tok1} :finish_reason nil}]}
   {:choices [{:index 0 :delta {:content tok2} :finish_reason nil}]}
   {:choices [{:index 0 :delta {} :finish_reason fin}]
    :usage {:prompt_tokens 9 :completion_tokens 3 :total_tokens 12}}
   "__DONE__"])

(defn- tool-call-frames [name]
  [{:choices [{:index 0 :delta {:tool_calls [{:index 0 :function {:name name :arguments ""}}]}
               :finish_reason nil}]}
   {:choices [{:index 0 :delta {:tool_calls [{:index 0 :function {:arguments "{}"}}]}
               :finish_reason nil}]}
   {:choices [{:index 0 :delta {:content ""} :finish_reason "tool_calls"}]
    :usage {:prompt_tokens 9 :completion_tokens 3 :total_tokens 12}}
   "__DONE__"])

;; -- step definitions ---------------------------------------------------------

(defgiven "an SSE server streaming tokens {string} then {string} with finish {string}"
  [state tok1 tok2 fin]
  (let [{:keys [port]} (spawn-spec! {:frames (plain-frames tok1 tok2 fin)})]
    (merge state (base-state port))))

(defgiven "an SSE server streaming a tool-call named {string}"
  [state name]
  (let [{:keys [port]} (spawn-spec! {:frames (tool-call-frames name)})]
    (merge state (base-state port))))

(defgiven "an SSE server returning HTTP {number} with body {string}"
  [state code body]
  (let [{:keys [port]} (spawn-spec! {:status code :body {"error" {"message" body}}})]
    (merge state (base-state port))))

(defgiven "an on-delta hook that throws"
  [state]
  (assoc state :on-delta (fn [_] (throw (Exception. "render boom")))))

(defwhen "the harness completes the stream"
  [state]
  (try
    (assoc state :result (llm/completion->result (:cfg state) (:messages state) (:on-delta state)))
    (catch Throwable e
      (assoc state :thrown e))))

(defthen "the action is {string}"
  [state expected]
  (is (= expected (:action (:result state))))
  state)

(defthen "the usage has total_tokens {number}"
  [state n]
  (is (= n (get-in state [:result :usage :total_tokens])))
  state)

(defthen "the action is a tool-call named {string}"
  [state name]
  (is (= name (get-in state [:result :action :tool-call :name])))
  state)

(defthen "it throws with message including {string}"
  [state needle]
  (is (instance? clojure.lang.ExceptionInfo (:thrown state)))
  (is (str/includes? (str (ex-message (:thrown state))) needle))
  state)

;; -- specification ------------------------------------------------------------

(deffeature llm-stream-spec "test/faraday/llm_stream.feature"
  {:post-scenario-run [#'cleanup!]})

;; -- runner ------------------------------------------------------------------

(defn -main [& _]
  (let [r (run-tests 'faraday.llm-stream-scenari-test)]
    (System/exit (if (and (zero? (:fail r)) (zero? (:error r))) 0 1))))

(-main)
