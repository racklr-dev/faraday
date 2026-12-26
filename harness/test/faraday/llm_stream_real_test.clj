;; llm_stream_real_test — exercise the REAL faraday.harness.llm/stream-http
;; (curl subprocess) against a local SSE server, so the read loop's reassembly
;; is actually covered. The other llm test stubs stream-http with with-redefs,
;; which is exactly why the missing (recur) bug was invisible.
;;
;; Run: cd harness && jolt run test/faraday/llm_stream_real_test.clj
(ns faraday.llm-stream-real-test
  (:require [faraday.harness.llm :as llm]
            [faraday.harness.app :as app]
            [clojure.java.io :as io]
            [clojure.string :as str]))

(require (quote [faraday.test-harness :as th]))
(def check th/check)

;; real-provider test: skip unless the operator opts in (no credit on CI)
(when-not (System/getenv "FARADAY_LLM_REAL")
  (println "SKIP llm_stream_real (set FARADAY_LLM_REAL to run)")
  (System/exit 0))

(def sse-server-py
  (str/join "\n"
            ["import http.server, time, json, sys"
             "class H(http.server.BaseHTTPRequestHandler):"
             "    def do_POST(self):"
             "        n = int(self.headers.get('Content-Length', 0))"
             "        self.rfile.read(n)"
             "        self.send_response(200)"
             "        self.send_header('Content-Type', 'text/event-stream')"
             "        self.end_headers()"
             "        def emit(p):"
             "            self.wfile.write(('data: ' + json.dumps(p) + '\\n\\n').encode())"
             "            self.wfile.flush()"
             "            time.sleep(0.01)"
             "        emit({'choices':[{'index':0,'delta':{'role':'assistant','content':''},'finish_reason':None}]})"
             "        emit({'choices':[{'index':0,'delta':{'content':'hel'},'finish_reason':None}]})"
             "        emit({'choices':[{'index':0,'delta':{'content':'lo'},'finish_reason':None}]})"
             "        emit({'choices':[{'index':0,'delta':{},'finish_reason':'stop'}]})"
             "        self.wfile.write(b'data: [DONE]\\n\\n')"
             "        self.wfile.flush()"
             "    def log_message(self, *a):"
             "        pass"
             "http.server.HTTPServer(('127.0.0.1', int(sys.argv[1])), H).serve_forever()"]))

(def port 18739)
(def py-file (java.io.File. (str (System/getProperty "java.io.tmpdir") "/faraday-sse-" port ".py")))
(spit py-file sse-server-py)
(def srv (-> (ProcessBuilder. ["python3" (.getPath py-file) (str port)])
             (.redirectErrorStream true)
             (.start)))

;; give the server a moment to bind
(Thread/sleep 500)

(def deltas (atom []))
(def cfg {:base-url (str "http://127.0.0.1:" port)
          :api-key "test"
          :model "test"
          :stream true
          :temperature 0})

(try
  (let [r (llm/completion->result
           cfg
           [{:role "user" :content "hi"}]
           (fn [t] (swap! deltas conj t)))]
    (check "real stream-http reassembles content into the plain-text action"
           "hello" (:action r))
    (check "real stream-http called on-delta per content delta (>= 4)"
           true (>= (count @deltas) 4)))
  (finally
    (.destroyForcibly srv)
    (.delete py-file)))

;; -- regression: the final frame carries BOTH the last content delta and
;; finish_reason (+ usage) in one SSE frame. The old reassembly delivered the
;; response before appending that frame's delta, so the answer arrived empty.
(def sse-server-py2
  (str/join (str (char 10))
            ["import http.server, time, json, sys"
             "class H(http.server.BaseHTTPRequestHandler):"
             "    def do_POST(self):"
             "        n = int(self.headers.get('Content-Length', 0))"
             "        self.rfile.read(n)"
             "        self.send_response(200)"
             "        self.send_header('Content-Type', 'text/event-stream')"
             "        self.end_headers()"
             "        def emit(p):"
             "            self.wfile.write(b'data: ' + json.dumps(p).encode() + bytes([10,10]))"
             "            self.wfile.flush()"
             "            time.sleep(0.01)"
             "        emit({'choices':[{'index':0,'delta':{'content':'hel'},'finish_reason':None}]})"
             "        emit({'choices':[{'index':0,'delta':{'content':'lo'},'finish_reason':'stop'}],'usage':{'prompt_tokens':9,'completion_tokens':3,'total_tokens':12}})"
             "        self.wfile.write(b'data: [DONE]' + bytes([10,10]))"
             "        self.wfile.flush()"
             "    def log_message(self, *a):"
             "        pass"
             "http.server.HTTPServer(('127.0.0.1', int(sys.argv[1])), H).serve_forever()"]))

(def port2 18740)
(def py-file2 (java.io.File. (str (System/getProperty "java.io.tmpdir") "/faraday-sse-" port2 ".py")))
(spit py-file2 sse-server-py2)
(def srv2 (-> (ProcessBuilder. ["python3" (.getPath py-file2) (str port2)])
              (.redirectErrorStream true)
              (.start)))
(Thread/sleep 500)

(def deltas2 (atom []))
(def cfg2 {:base-url (str "http://127.0.0.1:" port2)
           :api-key "test"
           :model "test"
           :stream true
           :temperature 0})

(try
  (let [r (llm/completion->result
           cfg2
           [{:role "user" :content "hi"}]
           (fn [t] (swap! deltas2 conj t)))]
    (check "real stream-http keeps the final frame's content when finish_reason co-arrives"
           "hello" (:action r))
    (check "real stream-http keeps the usage that co-arrives with finish_reason"
           {:prompt_tokens 9 :completion_tokens 3 :total_tokens 12}
           (:usage r)))
  (finally
    (.destroyForcibly srv2)
    (.delete py-file2)))

;; -- regression: a transport failure (curl -f sees HTTP >= 400) must surface
;; the server's error body, not be reported as "model returned an empty
;; response" by the layer above. The old stream reader discarded non-SSE lines,
;; so the thrown ex-info carried only the curl exit code.
(def sse-server-py3
  (str/join (str (char 10))
            ["import http.server, json, sys"
             "class H(http.server.BaseHTTPRequestHandler):"
             "    def do_POST(self):"
             "        n = int(self.headers.get('Content-Length', 0))"
             "        self.rfile.read(n)"
             "        self.send_response(401)"
             "        self.send_header('Content-Type', 'application/json')"
             "        self.end_headers()"
             "        self.wfile.write(b'{\"error\":{\"message\":\"Unauthorized\"}}')"
             "        self.wfile.flush()"
             "    def log_message(self, *a):"
             "        pass"
             "http.server.HTTPServer(('127.0.0.1', int(sys.argv[1])), H).serve_forever()"]))

(def port3 18741)
(def py-file3 (java.io.File. (str (System/getProperty "java.io.tmpdir") "/faraday-sse-" port3 ".py")))
(spit py-file3 sse-server-py3)
(def srv3 (-> (ProcessBuilder. ["python3" (.getPath py-file3) (str port3)])
              (.redirectErrorStream true)
              (.start)))
(Thread/sleep 500)

(def cfg3 {:base-url (str "http://127.0.0.1:" port3)
           :api-key "test"
           :model "test"
           :stream true
           :temperature 0})

(try
  (let [thrown (try
                 (llm/completion->result
                  cfg3
                  [{:role "user" :content "hi"}]
                  (fn [_]))
                 nil
                 (catch Exception e e))]
    (check "stream-http throws on a 401"
           true (instance? clojure.lang.ExceptionInfo thrown))
    (check "stream-http ex-data carries curl's exit"
           22 (:exit (ex-data thrown)))
    (check "stream-http ex-data carries the error body (not just the exit)"
           true (str/includes? (str (:out (ex-data thrown))) "401")))
  (finally nil))

;; -- regression: model-step must re-throw a total transport failure (so the
;; turn reports the real error) instead of swallowing it into a blank string
;; that normalize-chat-action calls "model returned an empty response".
(try
  (let [model-step #'faraday.harness.app/model-step
        thrown (try
                 (model-step
                  cfg3
                  cfg3
                  [{:role "user" :content "hi"}]
                  (atom {}))
                 nil
                 (catch Exception e e))]
    (check "model-step re-throws instead of returning a blank string"
           true (instance? clojure.lang.ExceptionInfo thrown))
    (check "model-step surfaces the transport error message"
           true (str/includes? (ex-message thrown) "chat/completions")))
  (finally
    (.destroyForcibly srv3)
    (.delete py-file3)))

(println "LLM STREAM REAL TEST PASSED")