;; faraday.flake-spec — the writ spec for faraday.harness.flake-plan, the pure
;; half of pointing a relative flake ref at a flake that exists: what makes a ref
;; relative, how it splits at its #, and how it is rewritten once the directory
;; to point at is known. A ref that already says where it lives (path:/…,
;; github:…, an absolute path) is never rewritten, there is nothing to resolve in
;; an empty or absent ref, and a relative ref with no directory is left for nix
;; to refuse. The filesystem half — the walk up from the cwd for a flake.nix and
;; the fall back to faraday's repo — is proved by the tagged deftests and the BDD
;; steps in spec/sandbox_flake_ref.feature, which build temp folders by hand.
(ns faraday.flake-spec
  (:require [faraday.harness.flake-plan :as p]
            [clojure.string :as str]
            [writ.spec :refer [spec ann law]]))

(spec faraday.harness.flake-plan {:require :tested})

;; relative? and split-output are string rules: a ref is text, and writ checking
;; them over Any would only ever prove they throw on a non-string
(ann relative? [String -> Bool])
(ann split-output [String -> Any])
(ann rewrite-ref [Any Any -> Any])

;; ---- relative? ---------------------------------------------------------------

;; a path-shaped ref is the one that breaks outside a project
(law path-shaped-refs-are-relative
  (and (true? (p/relative? ".#default"))
       (true? (p/relative? ".#"))
       (true? (p/relative? "./sub#out"))))

;; anything that names its own home is not
(law located-refs-are-not-relative
  (and (false? (p/relative? "path:/srv/proj#default"))
       (false? (p/relative? "/srv/proj#default"))
       (false? (p/relative? "github:o/r#d"))
       (false? (p/relative? ""))))

;; ---- split-output ------------------------------------------------------------

;; the # separates the flake from its output
(law hash-splits-the-output
  (= ["." "default"] (p/split-output ".#default")))

;; a ref with no # has no output of its own
(law no-hash-has-no-output
  (= ["./sub" nil] (p/split-output "./sub")))

;; ---- rewrite-ref -------------------------------------------------------------

;; a path: ref names its own flake, so no directory can rewrite it
(law path-ref-is-untouched
  (forall [d Any]
    (= "path:/somewhere#default" (p/rewrite-ref "path:/somewhere#default" d))))

;; a remote ref is unambiguous too
(law remote-ref-is-untouched
  (forall [d Any]
    (= "github:o/r#d" (p/rewrite-ref "github:o/r#d" d))))

;; an absolute path ref
(law absolute-path-ref-is-untouched
  (forall [d Any]
    (= "/srv/proj#default" (p/rewrite-ref "/srv/proj#default" d))))

;; nothing to resolve: an empty ref stays empty, an absent one comes back empty
(law empty-ref-is-empty
  (forall [d Any]
    (= "" (p/rewrite-ref "" d))))

(law nil-ref-is-empty
  (forall [d Any]
    (= "" (p/rewrite-ref nil d))))

;; a relative ref pointed at a directory keeps its output
(law relative-ref-names-the-directory
  (= "path:/home/jm/proj#default" (p/rewrite-ref ".#default" "/home/jm/proj")))

;; with no output of its own, the ref names just the directory
(law bare-relative-ref-names-just-the-directory
  (= "path:/home/jm/proj" (p/rewrite-ref ".#" "/home/jm/proj")))

;; a relative ref with no directory is left alone, so nix's refusal is honest
(law relative-ref-without-a-directory-is-left
  (forall [r Any]
    (= (str/trim (str (or r "")))
       (p/rewrite-ref r nil))))
