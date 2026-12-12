;; faraday.harness.flake-plan — the PURE half of faraday.harness.flake: what makes
;; a flake ref relative, how a ref splits at its #, and how a relative ref becomes
;; path:<dir>#<output> once the directory to point at is known. Split out so writ
;; can check the rules — no filesystem, no interop. The walking half (nearest
;; flake.nix, faraday's own repo root) stays in faraday.harness.flake, which is
;; where the machine is.
(ns faraday.harness.flake-plan
  (:require [clojure.string :as str]))

(defn relative?
  "True for a ref that names its flake by path — it starts with `.` (.#default,
  .#foo, ./sub, ./sub#out). Nix resolves those against its cwd, which is why they
  are the ones that break outside a project."
  [ref]
  (str/starts-with? ref "."))

(defn split-output
  "Split a ref at its first #: [flake-part output]. `.#default` is [\".\"
  \"default\"]; a ref with no # has no output of its own."
  [ref]
  (let [i (str/index-of ref "#")]
    (if i [(subs ref 0 i) (subs ref (inc i))] [ref nil])))

(defn rewrite-ref
  "A relative ref as `path:<dir>#<output>` pointed at `dir`. A ref that already
  says where it lives comes back untouched, as does an empty or absent one, and
  so does a relative ref with no directory to point at — then nix's own refusal
  stays the honest one."
  [ref dir]
  (let [r (str/trim (str (or ref "")))]
    (if (or (not (relative? r)) (not dir))
      r
      (let [out (second (split-output r))]
        (str "path:" dir (when (not-empty out) (str "#" out)))))))
