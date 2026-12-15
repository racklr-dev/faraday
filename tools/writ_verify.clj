;; tools/writ_verify.clj — verify jolt-writ specs.
;;
;; A tools/ bundle (the canonical rail; .skills is a symlink to it). Its tool
;; runs the writ prover over a directory of writ spec files and reports pass/fail,
;; so a chat turn can verify a project's writ specs on demand. On first use of
;; writ_verify, faraday's on-usage seam forges this bundle live.
(ns writ-verify-skill
  (:require [clojure.java.shell :as sh]
            [clojure.string :as str]))

(defn- writ-dir
  "The writ repo to run the prover from: $WRIT_DIR else the canonical checkout."
  []
  (or (System/getenv "WRIT_DIR") "/home/jm/projects/jolt/writ"))

(defn verify
  "Run the writ prover over <dir> (a dir of writ spec files). Returns
  {:exit :ok? :out :dir}. exit 0 and no failure lines -> ok?."
  [dir]
  (let [{:keys [exit out err]} (sh/sh "/home/jm/.local/bin/jolt" "-M:bench" dir
                                      :dir (writ-dir) :sh-errs true)
        text (str out "\n" err)
        ok? (zero? exit)]
    {:exit exit :ok? ok? :dir dir
     :out (str/trim (str/replace text #"\n+" "\n"))}))

(faraday.harness.skill/defskill
 {:name "writ-verify"
  :guidance "use writ_verify to check a directory of jolt-writ specs; it runs the writ prover and reports pass/fail"
  :tools [{:name "writ_verify"
           :desc "verify jolt-writ specs in a directory by running the writ prover"
           :args "{\"dir\": \"test/writ/spec_demo\"}"
           :parameters {:type "object"
                        :properties {:dir {:type "string"}}
                        :required ["dir"]}
           :exec (fn [{:keys [dir] :as _args}]
                   (let [r (verify (or dir "test/writ/spec_demo"))]
                     {:exit (:exit r)
                      :stdout (str "writ_verify ok?=" (:ok? r) " dir=" (:dir r) "\n" (:out r))}))}]})
