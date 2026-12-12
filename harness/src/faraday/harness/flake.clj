;; faraday.harness.flake — point a relative flake ref at a flake that exists.
;;
;; settings.json names the sandbox devShell by ref, and `.#default` is the usual
;; spelling: nix reads it as "the flake in the directory this is resolved
;; against". jolt-microvm resolves it against the sandbox workspace, and faraday
;; sets that workspace to the directory the operator ran faraday from. So run
;; from a folder holding no flake.nix, `nix print-dev-env` fails before the VM
;; ever boots — the warm dies and chat exits at it.
;;
;; A relative ref therefore gets rewritten to name the flake it meant: the
;; nearest flake.nix at or above that directory, else faraday's own repo root,
;; because a relative ref in faraday's settings is faraday's devShell. An
;; absolute or remote ref (path:/…, github:…, /abs) already says where it lives
;; and passes through untouched, and when no flake.nix is reachable the ref is
;; left alone so the resolver's own error stays the honest one.
;;
;; The rules a ref follows live in faraday.harness.flake-plan, which is pure and
;; writ checked; this namespace is the walking half — the filesystem.
(ns faraday.harness.flake
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [faraday.harness.flake-plan :as plan]))

(defn nearest-flake-dir
  "The nearest directory at or above `dir` holding a flake.nix, else nil. Nix
  itself searches up and stops at a filesystem boundary; this is the same walk,
  so a ref resolved here lands where nix would have looked."
  [dir]
  (some (fn [d]
          (when (.isFile (io/file d "flake.nix"))
            (.getAbsolutePath d)))
        (take-while identity
                    (iterate #(.getParentFile ^java.io.File %) (io/file (str dir))))))

(defn repo-root
  "faraday's own repo root: the parent of FARADAY_HARNESS_DIR, which bin/faraday
  exports. Nil when faraday was started some other way, so the caller has
  nowhere to fall back to."
  []
  (when-let [d (not-empty (System/getenv "FARADAY_HARNESS_DIR"))]
    (str/replace-first d #"/harness/?$" "")))

(defn absolute-flake-ref
  "The ref to hand the sandbox. A relative one becomes `path:<dir>#<output>`
  pointed at the nearest flake.nix at or above `cwd`, or at `root` (faraday's
  repo) when there is none. Anything else — absolute, remote, empty — comes back
  exactly as it went in."
  [ref cwd root]
  (let [r (str/trim (str (or ref "")))]
    (if-not (plan/relative? r)
      r
      (let [[head _] (plan/split-output r)
            base (.getCanonicalPath (io/file (str cwd) head))
            dir (or (nearest-flake-dir base)
                    (when (and (not-empty root)
                               (.isFile (io/file (str root) "flake.nix")))
                      root))]
        (plan/rewrite-ref r dir)))))
