;; faraday.board.export - M6 (nc-C407): the portability leaf, the UI face of the
;; portability seams: a session bundle carries one session's durable identity -
;; id, title, transcript - in a versioned envelope, and re-import hands that
;; session back; a world checkpoint carries the durable board state - the chat
;; and composer stores - and restore hands the world back. This is the seam the
;; console's export endpoints (faraday.console.export) serve and the tests
;; re-import through.
;;
;; Pure data-and-functions only - no Ring request, no IO, no host interop, and
;; no faraday.harness require (M0 broke the board -> harness edge). The bundle
;; and the checkpoint are plain versioned maps, so an export action returns a
;; bundle the tests can re-import with nothing but clojure.edn.
;;
;; Every function is total on any input (writ's :total): a chat that is not a
;; map bundles with no session, a board that is not a map checkpoints an empty
;; world, and a bundle or checkpoint that is not one of ours re-imports to nil -
;; the same defensive posture as the chat, composer and control-plane leaves.
(ns faraday.board.export)

(def ^:private bundle-version 1)
(def ^:private session-format "faraday.session")
(def ^:private checkpoint-format "faraday.world-checkpoint")

(defn session-bundle
  "Bundle one session for export: the durable identity - :id :title :messages -
  in a versioned session envelope. A chat that is not a map bundles with no
  session, so the envelope stays well-formed on any input."
  [chat]
  {:format session-format
   :version bundle-version
   :session (when (map? chat) (select-keys chat [:id :title :messages]))})

(defn re-import
  "Re-import a session bundle: the session it carries, or nil when the bundle
  is not a session bundle (a stray value, a foreign format, or a version this
  reader does not know). Total."
  [bundle]
  (when (and (map? bundle)
             (= session-format (:format bundle))
             (= bundle-version (:version bundle)))
    (:session bundle)))

(defn world-checkpoint
  "Checkpoint the world: the durable board state - the :chats and :composer
  stores - in a versioned world envelope. A board that is not a map checkpoints
  an empty world, so the envelope stays well-formed on any input."
  [board]
  {:format checkpoint-format
   :version bundle-version
   :world (when (map? board) (select-keys board [:chats :composer]))})

(defn restore-checkpoint
  "Restore a world checkpoint: the world map it carries, or nil when the
  checkpoint is not a world checkpoint (a stray value, a foreign format, or a
  version this reader does not know). Total."
  [checkpoint]
  (when (and (map? checkpoint)
             (= checkpoint-format (:format checkpoint))
             (= bundle-version (:version checkpoint)))
    (:world checkpoint)))
