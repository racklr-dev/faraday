;; faraday.mycelium-sandbox-test — UC1: tool calls as cells.
;; Proves the pure arg->request shaper cell-input->sandbox-request shapes a
;; sandbox-bound tool cell's raw :args into a canonical request (with :v pinned
;; to 1 and :argv normalized to a non-empty vector of strings) and refuses a
;; malformed input with a structured error instead of the ad-hoc arg checks the
;; exec dispatch used to inline. This is the compile-time input validation that
;; replaces faraday.harness.exec/host-exec's inline (:argv args) check.
(ns faraday.mycelium-sandbox-test
  (:require [faraday.mycelium :as myc]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

;; -- the pure arg->request shaping -------------------------------------------
(check "shapes a shell argv into a request with :v pinned"
       {:ok true :request {:v 1 :argv ["echo" "hi"]}}
       (myc/cell-input->sandbox-request {:argv ["echo" "hi"]}))

(check "normalizes argv to the vector the exec layer runs"
       {:ok true :request {:v 1 :argv ["sh" "-c" "true"]}}
       (myc/cell-input->sandbox-request {:argv ["sh" "-c" "true"]}))

(check "carries image/cpu/mem-mb through to the request"
       {:ok true :request {:v 1 :argv ["true"] :image "alpine:3.20" :cpu 2 :mem-mb 512}}
       (myc/cell-input->sandbox-request {:argv ["true"] :image "alpine:3.20" :cpu 2 :mem-mb 512}))

;; -- the refusal cases (compile-time input validation) -----------------------
(check "missing argv is refused"
       {:ok false :error {:type :missing-argv}}
       (myc/cell-input->sandbox-request {}))

(check "empty argv is refused"
       {:ok false :error {:type :empty-argv}}
       (myc/cell-input->sandbox-request {:argv []}))

(check "a non-vector argv is refused"
       {:ok false :error {:type :non-vector-argv :got "echo hi"}}
       (myc/cell-input->sandbox-request {:argv "echo hi"}))

(check "a non-string argv element is refused"
       {:ok false :error {:type :non-string-argv :got ["echo" 42]}}
       (myc/cell-input->sandbox-request {:argv ["echo" 42]}))

(check "a present-but-blank image is refused"
       {:ok false :error {:type :bad-image :got ""}}
       (myc/cell-input->sandbox-request {:argv ["true"] :image ""}))

;; -- totality ---------------------------------------------------------------
(check "nil args is a structured error, not a throw"
       {:ok false :error {:type :non-map-args}}
       (myc/cell-input->sandbox-request nil))

(check "non-map args is a structured error, not a throw"
       {:ok false :error {:type :non-map-args}}
       (myc/cell-input->sandbox-request "argv"))

;; -- the general compile-time input validation (validate-cell-input) ----------
(check "a valid call against a matching schema passes"
       {:ok true}
       (myc/validate-cell-input
        {:type "object" :properties {:title {:type "string"}} :required ["title"]}
        {:title "fix the leak"}))

(check "a nil schema accepts anything"
       {:ok true}
       (myc/validate-cell-input nil {:anything 1}))

(check "a non-map args against an object schema is refused"
       {:ok false :error {:type :non-map-args :got "title"}}
       (myc/validate-cell-input {:type "object" :properties {}} "title"))

(check "a missing required field is refused"
       {:ok false :error {:type :missing-required :field "title"}}
       (myc/validate-cell-input
        {:type "object" :properties {:title {:type "string"}} :required ["title"]}
        {}))

(check "a present field with the wrong type is refused"
       {:ok false :error {:type :type-mismatch :field "start" :got "10" :expected "integer"}}
       (myc/validate-cell-input
        {:type "object" :properties {:start {:type "integer"}} :required ["start"]}
        {:start "10"}))

(check "an array element failing its items type is refused"
       {:ok false :error {:type :bad-item :field "argv" :index 1 :got 7 :expected "string"}}
       (myc/validate-cell-input
        {:type "object" :properties {:argv {:type "array" :items {:type "string"}}}
         :required ["argv"]}
        {:argv ["ls" 7]}))

(check "extra fields beyond the schema are tolerated"
       {:ok true}
       (myc/validate-cell-input
        {:type "object" :properties {:title {:type "string"}} :required ["title"]}
        {:title "x" :unexpected 42}))

;; -- UC5: sandbox exec as a cell (request -> boot-opts shaping) -------------
(check "cpu/mem-mb rename to the pool's :cpus/:memory-mib"
       {:ok true :boot-opts {:cpus 2 :memory-mib 512}}
       (myc/cell-input->boot-opts {:cpu 2 :mem-mb 512}))

(check "a non-blank image passes through to boot opts"
       {:ok true :boot-opts {:image "alpine:3.20"}}
       (myc/cell-input->boot-opts {:image "alpine:3.20"}))

(check "a blank image is dropped (the pool default applies)"
       {:ok true :boot-opts {}}
       (myc/cell-input->boot-opts {:image ""}))

(check "mounts validate into {:host :guest :tag :readonly?}"
       {:ok true :boot-opts {:mounts [{:host "/data" :guest "/mnt/data"
                                       :tag "data" :readonly? false}
                                      {:host "/code" :guest "/mnt/code"
                                       :tag "code" :readonly? true}]}}
       (myc/cell-input->boot-opts
        {:mounts [{:host-path "/data" :tag "data"}
                  {:host-path "/code" :tag "code" :readonly true}]}))

(check "a mount without a tag is refused with its index"
       {:ok false :error {:type :bad-mount :index 1 :got {:host-path "/x" :tag ""}}}
       (myc/cell-input->boot-opts
        {:mounts [{:host-path "/ok" :tag "ok"}
                  {:host-path "/x" :tag ""}]}))

(check "a non-map request is a structured error, not a throw"
       {:ok false :error {:type :non-map-request}}
       (myc/cell-input->boot-opts nil))

(check "a non-vector mounts value is refused"
       {:ok false :error {:type :non-vector-mounts :got {:tag "x"}}}
       (myc/cell-input->boot-opts {:mounts {:tag "x"}}))

(println "ALL MYCELIUM SANDBOX TESTS PASSED")
