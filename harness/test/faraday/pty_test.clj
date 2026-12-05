;; faraday.pty-test — the PTY seam's implementation proof: strip-ansi
;; removes CSI escapes, and a child spawned on the primary/secondary pair
;; round-trips its stdout through the primary. Vars named by spec/pty.feature.
(ns faraday.pty-test
  (:require [faraday.harness.pty :as p]
            [clojure.string :as str]
            [clojure.test :refer [deftest is use-fixtures]]))

(deftest strip-ansi-removes-csi
  (is (= "hello" (p/strip-ansi "hello")))
  (is (= "hire" (p/strip-ansi (str "hi" (char 27) "[31m" "re"))))
  (is (= "" (p/strip-ansi (str (char 27) "[?1049h")))))

(deftest spawn-echo-round-trips-through-the-primary
  (let [h (p/spawn! ["sh" "-c" "echo hello-from-pty"])]
    (try
      (Thread/sleep 200)
      (is (str/includes? (p/read-str h 200) "hello-from-pty"))
      (finally (p/close! h)))))
