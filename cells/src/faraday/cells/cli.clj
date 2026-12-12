(ns faraday.cells.cli
  "The cells command line, run with jolt from the module dir:
jolt run -m faraday.cells.cli <verb> [--key value ...].
Verbs: list | install | remove | enable | disable | export | import |
add-source | sources | browse | check-update."
  {:author "racklr"}
  (:require [clojure.string :as str]
            [faraday.cells :as cells]
            [faraday.cells.bundle :as bundle]
            [faraday.cells.hub :as hub]
            [faraday.cells.install :as install]))

(defn- parse-opts
  "Turn [--key value ...] into a map with keyword keys."
  [args]
  (loop [a args acc {}]
    (if (seq a)
      (let [[k v & rest] a]
        (if (and (str/starts-with? k "--") (not (str/blank? (str v))))
          (recur rest (assoc acc (keyword (subs k 2)) v))
          (recur rest acc)))
      acc)))

(defn -main
  [& args]
  (let [[verb & rest] args
        o (parse-opts rest)
        store (or (:store-root o) cells/default-store-root)]
    (case verb
      "list" (doseq [c (cells/list-cells store)] (println (pr-str c)))
      "install" (println (pr-str (install/install! (assoc o :store-root store))))
      "remove" (do (install/remove! store (:name o)) (println "removed" (:name o)))
      "enable" (do (cells/enable! store (:name o)) (println "enabled" (:name o)))
      "disable" (do (cells/disable! store (:name o)) (println "disabled" (:name o)))
      "export" (println (pr-str (bundle/export! (assoc o :store-root store))))
      "import" (println (pr-str (bundle/import! (assoc o :store-root store))))
      "add-source" (do (hub/add-source! (:url o)) (println "source added" (:url o)))
      "sources" (doseq [s (hub/read-sources)] (println s))
      "browse" (doseq [e (hub/browse)] (println (pr-str e)))
      "check-update" (doseq [u (hub/check-update)] (println (pr-str u)))
      (do (println (str "usage: faraday.cells.cli <list|install|remove|enable|"
                        "disable|export|import|add-source|sources|browse|"
                        "check-update> [--key value ...] [--store-root dir]")
                    (System/exit 2)))))
)
