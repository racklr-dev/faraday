;; faraday.forge.main — the forge CLI: `jolt -M:forge -- <sub> [args]`.
;;
;; Subcommands mirror toolsmith-repo: locate, init, catalog, stage, install,
;; move, and tend (stand up X agents over the board). Output is key=value
;; lines on stdout, like the script it replaces.
(ns faraday.forge.main
  (:require [faraday.forge.grow :as grow]
            [faraday.forge.repo :as repo]
            [faraday.forge.tender :as tender]))

(defn- kv
  [m]
  (doseq [[k v] m]
    (println (str (name k) "=" v))))

(defn- flag-after
  [flags k]
  (when-let [i (.indexOf (vec flags) k)]
    (nth flags (inc i))))

(defn -main
  [& args]
  (let [[sub & rest] args]
    (case sub
      "locate" (kv (repo/locate))
      "init" (let [r (repo/ensure-repo!)]
               (kv {:repo (:repo r) :created (:created? r)}))
      "catalog" (do (repo/catalog! (repo/default-repo)) (println "ok"))
      "stage" (kv (repo/stage (first rest)))
      "install" (let [[staged name & flags] rest
                        base (flag-after flags "--base")
                        message (flag-after flags "-m")]
                  (when (or (nil? staged) (nil? name) (nil? base) (nil? message))
                    (println "usage: forge install <staged> <name> --base <rev> -m <msg>")
                    (System/exit 1))
                  (kv (repo/install! (repo/default-repo) staged name base message)))
      "move" (let [[name to] rest]
               (kv (repo/move! (repo/default-repo) name (keyword to) nil)))
      "tend" (let [[root & flags] rest
                   agents (or (flag-after flags "--agents") "1")
                   once? (boolean (some #{"--once"} flags))]
               (kv (tender/tend! root :agents (Integer/parseInt (str agents)) :once? once?)))
      "grow-bundle" (let [[src & flags] rest
                          version (flag-after flags "--version")
                          license (flag-after flags "--license")
                          cell-name (flag-after flags "--cell")
                          index (flag-after flags "--index")]
                      (when (nil? src)
                        (println "usage: forge grow-bundle <tools/src.clj> [--version V] [--license L] [--cell NAME] [--index cells.edn]")
                        (System/exit 1))
                      (kv (grow/grow-bundle! src :version version :license license :cell-name cell-name :index index)))
      "grow" (let [[name & flags] rest
                   version (flag-after flags "--version")
                   license (flag-after flags "--license")
                   cell-name (flag-after flags "--cell")
                   index (flag-after flags "--index")]
               (when (nil? name)
                 (println "usage: forge grow <name> [--version V] [--license L] [--cell NAME] [--index cells.edn]")
                 (System/exit 1))
               (kv (grow/grow! name :version version :license license :cell-name cell-name :index index)))
      (do (println "usage: forge locate|init|catalog|stage <name>|install <staged> <name> --base <rev> -m <msg>|move <name> global|project|grow <name>|tend <root> [--agents N] [--once]")
          (System/exit 1)))))
