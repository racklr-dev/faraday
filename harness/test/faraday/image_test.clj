;; faraday.harness.image test: the jolt.image wiring (post-mortem crash
;; dumps, snapshot/restore, world migration). Hermetic: temp dir, no network,
;; no KVM. Run: cd faraday-harness && jolt run test/faraday/image_test.clj
(ns faraday.image-test
  (:require [faraday.harness.image :as im]
            [clojure.string :as str]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(defn check-true [label got] (check label true got))

(def dir (str (System/getProperty "java.io.tmpdir") "/faraday-image-" (System/nanoTime)))

;; -- secrets -----------------------------------------------------------------
(check "redact-cfg strips :api-key"
        {:api-key "<set>" :keep "x"}
        (im/redact-cfg {:api-key "secret" :keep "x"}))
(check "redact-cfg recurses into nested maps"
        {:nested {:token "<set>" :ok 1}}
        (im/redact-cfg {:nested {:token "t" :ok 1}}))
(check "redact-cfg leaves non-maps alone" 42 (im/redact-cfg 42))

;; -- paths -------------------------------------------------------------------
(check-true "crash-path carries the thread id"
            (str/includes? (im/crash-path dir "chat-abc") "chat-abc"))
(check "snapshot-path is the single snapshot file"
        (str dir "/snapshot.jimg")
        (im/snapshot-path dir))
(check "world-path is the world file"
        (str dir "/world.jimg")
        (im/world-path dir))

;; -- Tier 1: post-mortem crash -----------------------------------------------
(check "dump-crash! returns nil on an empty dir"
        nil
        (im/dump-crash! nil "t" {}))

(let [p (im/dump-crash! dir "chat-abc"
                        {:error {:cause "boom"}
                         :messages [{:role :user :content "hi"}]
                         :entries []})]
  (check-true "dump-crash! writes the image" (and p (.isFile (java.io.File. p))))
  (let [v (im/restore! p)]
    (check "crash image round-trips the error" {:cause "boom"} (:error v))
    (check "crash image round-trips the messages" 1 (count (:messages v)))))

;; -- Tier 2: snapshot / restore ----------------------------------------------
(let [payload {:thread-id "chat-1"
               :messages [{:role :user :content "hello"}
                          {:role :assistant :content "hi there"}]
               :redo []}
      p (im/snapshot! dir payload)
      v (im/restore! p)]
  (check-true "snapshot! writes the image" (and p (.isFile (java.io.File. p))))
  (check "snapshot round-trips thread-id" "chat-1" (:thread-id v))
  (check "snapshot round-trips the transcript"
          "hi there"
          (get-in v [:messages 1 :content])))

;; -- Tier 3: world migration -------------------------------------------------
(check-true "faraday-namespaces are all faraday.*"
            (and (seq (im/faraday-namespaces))
                 (every? #(str/starts-with? % "faraday.") (im/faraday-namespaces))))
(check-true "world-scan returns a vector" (vector? (im/world-scan)))

(let [{:keys [path stubbed]} (im/world-dump! dir)
      n (im/world-restore! path)]
  (check-true "world-dump! writes the image" (.isFile (java.io.File. path)))
  (check-true "world stubs are a collection" (or (nil? stubbed) (coll? stubbed)))
  (check-true "world-restore! rebinds some vars" (and (integer? n) (pos? n))))

(println "ALL IMAGE TESTS PASSED")
