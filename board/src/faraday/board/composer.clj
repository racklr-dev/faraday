;; faraday.board.composer - M4 (nc-BD41): the composer leaf, the console's
;; per-chat composer state - the draft being typed, the attachments riding the
;; next prompt, and the tool approval the composer surfaces while a turn waits
;; on the operator.
;;
;; Pure data-and-functions only - no Ring request, no IO, no host interop, and
;; no faraday.harness require (M0 broke the board -> harness edge). The console
;; adapter (faraday.console.composer) lifts Ring requests onto this, and the
;; board ratom carries the store (:composer) so wrap-datastar streams every
;; change to the open tabs.
;;
;; A composer is {:draft :attachments :approval}: :draft is the text being
;; typed ("" when empty), :attachments is the list of {:kind :path} pairs
;; riding the next prompt (files, images, context), and :approval is nil or
;; {:tool :args :status} - the tool approval request, :status :pending until
;; resolve-approval settles it to :approved or :denied.
;;
;; Every store operation is total on any input (writ's :total): a value that is
;; not a usable store is normalised to a fresh one, so a stray value never
;; crashes the console - the same defensive posture as the session and chat
;; leaves.
(ns faraday.board.composer)

;; ---- the store ---------------------------------------------------------------

(defn new-store
  "The empty store: no composers yet."
  []
  {:composers {}})

(defn- new-composer
  "A fresh composer: empty draft, no attachments, no approval."
  []
  {:draft "" :attachments [] :approval nil})

(defn- normalize
  "Any input as a usable store: a map whose :composers is a map. Anything else
  becomes a fresh empty store, so every store operation is total (writ's
  :total) and a stray value never crashes the console."
  [store]
  (if (and (map? store) (map? (:composers store)))
    store
    (new-store)))

(defn composer
  "The composer `chat-id` names, or nil."
  [store chat-id]
  (get-in (normalize store) [:composers chat-id]))

(defn- ensure-composer
  "The store with `chat-id` present (creating an empty composer when absent),
  so a stray draft or approval can never crash the store."
  [store chat-id]
  (let [store (normalize store)]
    (update store :composers
            (fn [cs] (assoc cs chat-id (or (get cs chat-id) (new-composer)))))))

;; ---- the draft ----------------------------------------------------------------

(defn set-draft
  "Set `chat-id`'s draft to `text` (anything non-nil renders as text, nil as
  the empty string): the text being typed, replaced wholesale - a new draft
  replaces the old one."
  [store chat-id text]
  (let [store (ensure-composer store chat-id)]
    (assoc-in store [:composers chat-id :draft] (str text))))

;; ---- the attachments ----------------------------------------------------------

(defn attach
  "Attach `path` as `kind` (:file when none is given) to `chat-id`'s composer:
  the attachment rides the next prompt as a {:kind :path} pair, joining the
  ones already attached."
  [store chat-id kind path]
  (let [store (ensure-composer store chat-id)]
    (update-in store [:composers chat-id :attachments]
               conj {:kind (or kind :file) :path (str path)})))

;; ---- the tool approval --------------------------------------------------------

(defn request-approval
  "Surface the tool approval for `chat-id`: :approval becomes the request with
  :status :pending, and the draft and the attachments ride through untouched -
  the composer keeps what the operator typed while the turn waits on the
  approval. A request that is not a map surfaces nothing (a stray value never
  crashes the composer)."
  [store chat-id approval]
  (let [store (ensure-composer store chat-id)
        a (when (map? approval) (assoc approval :status :pending))]
    (assoc-in store [:composers chat-id :approval] a)))

(defn- verdict-key
  "A verdict as a keyword: :approved/\"approved\" -> :approved. Anything else
  (nil, a number, an empty string) is no verdict at all."
  [verdict]
  (when (or (keyword? verdict) (string? verdict))
    (let [v (keyword (name verdict))]
      (when (seq (name v)) v))))

(defn resolve-approval
  "Settle `chat-id`'s approval with `verdict` (:approved / :denied, keyword or
  string): :approval's :status becomes the verdict. A chat with no approval is
  left untouched - resolving nothing is a no-op."
  [store chat-id verdict]
  (let [store (normalize store)
        v (verdict-key verdict)]
    (if (and v (get-in store [:composers chat-id :approval]))
      (assoc-in store [:composers chat-id :approval :status] v)
      store)))
