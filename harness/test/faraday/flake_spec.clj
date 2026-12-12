;; faraday.flake-spec — the writ spec for faraday.harness.flake: pointing a
;; relative flake ref at a flake that exists. The ref that already says where it
;; lives (path:/…, github:…, an absolute path) is never rewritten, and there is
;; nothing to resolve in an empty or absent ref. The filesystem half — the walk
;; up from the cwd for a flake.nix, and the fall back to faraday's repo — is
;; proved by the tagged deftests and the BDD steps in
;; spec/sandbox_flake_ref.feature, which build temp folders by hand.
(ns faraday.flake-spec
  (:require [faraday.harness.flake :as flake]
            [writ.spec :refer [spec ann law]]))

(spec faraday.harness.flake {:require :tested})

(ann absolute-flake-ref [Any Any Any -> Any])
(ann nearest-flake-dir [Any -> Any])
(ann repo-root [-> Any])

;; ---- a ref that already says where it lives ------------------------------------

;; a path: ref names its own flake, so no cwd or root can rewrite it
(law path-ref-is-untouched
  (forall [c Any r Any]
    (= "path:/somewhere#default"
       (flake/absolute-flake-ref "path:/somewhere#default" c r))))

;; a remote ref is unambiguous too
(law remote-ref-is-untouched
  (forall [c Any r Any]
    (= "github:o/r#d" (flake/absolute-flake-ref "github:o/r#d" c r))))

;; an absolute path ref
(law absolute-path-ref-is-untouched
  (forall [c Any r Any]
    (= "/srv/proj#default" (flake/absolute-flake-ref "/srv/proj#default" c r))))

;; ---- nothing to resolve --------------------------------------------------------

;; an empty ref stays empty, whichever directory it is resolved from
(law empty-ref-is-empty
  (forall [c Any r Any]
    (= "" (flake/absolute-flake-ref "" c r))))

;; so does an absent one
(law nil-ref-is-empty
  (forall [c Any r Any]
    (= "" (flake/absolute-flake-ref nil c r))))

;; ---- the walk ------------------------------------------------------------------

;; a directory that is not there has no flake above it but the walk still ends
;; (the root holds none on any machine this runs on), so it answers nil rather
;; than throwing
(law missing-dir-answers-nil
  (= nil (flake/nearest-flake-dir "/nonexistent/dir/for/writ")))
