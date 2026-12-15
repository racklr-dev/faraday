;; faraday.skill-test — the scoped skill system: walk-up resolution, load, and
;; the toolbelt integration (a loaded skill's tools join specs + exec).
(ns faraday.skill-test
  (:require [faraday.harness.skill :as skill]
            [faraday.harness.tools :as tools]
            [faraday.harness :as h]
            [clojure.test :refer [deftest is]]
            [clojure.java.io :as io]
            [clojure.string :as str]))

(defn tmp-root []
  (str (System/getProperty "java.io.tmpdir") "/faraday-skill-" (System/nanoTime)))

(deftest resolve-skills-walks-up-nearest-first
  (let [root (tmp-root)
        mod  (str root "/a/b")]
    (.mkdirs (io/file (str mod "/tools")))
    (.mkdirs (io/file (str root "/tools")))
    (spit (str root "/tools/root.clj") "x")
    (spit (str mod "/tools/mod.clj") "y")
    (is (= [(str mod "/tools/mod.clj") (str root "/tools/root.clj")]
           (skill/resolve-skills mod)))
    (is (= [(str root "/tools/root.clj")] (skill/resolve-skills root)))
    ;; /a has no tools, but walks up to root which does
    (is (= [(str root "/tools/root.clj")] (skill/resolve-skills (str root "/a"))))))

(deftest load-skill-registers-into-the-toolbelt
  (let [root (tmp-root)
        _ (.mkdirs (io/file (str root "/tools")))
        _ (spit (str root "/tools/hello.clj")
                "(faraday.harness.skill/defskill {:name \"hello\" :guidance \"g\" :tools [{:name \"hi\" :desc \"d\" :exec (fn [a] {:status :ok :stdout \"hi\" :stderr \"\"})}]})")]
    (is (= ["hello"] (skill/load-skill (str root "/tools/hello.clj"))))
    (is (= "g" (first (skill/skill-guidance))))
    (is (= {:status :ok :stdout "hi" :stderr "" :progress? true}
           (tools/skill-exec "hi" {})))
    (is (some #(= "hi" (:name %)) (tools/all-tool-specs)))
    (is (str/includes? (tools/tool-prompt) "hi"))))

(deftest nearest-skill-overrides-on-name-collision
  (let [root (tmp-root)
        mod  (str root "/a")
        _ (.mkdirs (io/file (str mod "/tools")))
        _ (.mkdirs (io/file (str root "/tools")))
        _ (spit (str root "/tools/x.clj")
                "(faraday.harness.skill/defskill {:name \"x\" :guidance \"root\" :tools [{:name \"x\" :desc \"d\" :exec (fn [a] {:status :ok :stdout \"root\" :stderr \"\"})}]})")
        _ (spit (str mod "/tools/x.clj")
                "(faraday.harness.skill/defskill {:name \"x\" :guidance \"module\" :tools [{:name \"x\" :desc \"d\" :exec (fn [a] {:status :ok :stdout \"module\" :stderr \"\"})}]})")]
    (skill/load-skill (str root "/tools/x.clj"))
    (skill/load-skill (str mod "/tools/x.clj"))
    (is (= "module" (:stdout ((:exec (skill/skill-tool "x")) {}))))))

(deftest skill-hooks-register-into-the-gate-seam
  (let [root (tmp-root)
        _ (.mkdirs (java.io.File. (str root "/.faraday")))
        hd (h/new-harness {:path (str root "/.faraday/harness.db")})
        p  (h/project-add! hd {:root-path root :name "t" :default-manifest "default"})
        _ (h/scope-add! hd {:project-id (:id p) :rel-path "" :is-root true})
        _ (.mkdirs (java.io.File. (str root "/tools")))
        _ (spit (str root "/tools/s.clj")
                "(faraday.harness.skill/defskill {:name \"s\" :hooks [{:cell :finalize :position :pre :kind :gate :gate :advisory :how {:command [\"echo\" \"hi\"]} :why \"t\"}]})")
        _ (skill/load-skill (str root "/tools/s.clj"))
        _ (skill/register-skill-hooks! hd (:id p))
        hk (h/resolve-hooks hd (:id p) "")]
    (is (= 1 (count (:hooks-vector hk))))
    (is (= "t" (:why (first (:hooks-vector hk)))))))

(def summary (clojure.test/run-tests 'faraday.skill-test))
(println "skill_test:" (if (zero? (+ (:fail summary) (:error summary))) "OK" "FAIL"))
(when-not (zero? (+ (:fail summary) (:error summary)))
  (System/exit 1))
