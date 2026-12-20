;; faraday.agent.projection — a paginated mdmin view over an untouched ledger.
;;
;; The invariant: the ledger is canonical and append-only; everything the model
;; sees is a projection recomputable from it. project is a pure read over the
;; ledger transcript: compress (faraday.calculus.mdmin) -> chunk on headings ->
;; page 0 (TOC + intro) + two tool closures over the ephemeral pages —
;; read_page (walk) and context_edit (drop/keep/recall) — sharing one dropped
;; set, the working set the model edits as it goes. Nothing here mutates a
;; ledger entry. The only durable write the pipeline makes is memo/put! of the
;; raw doc (index-doc!) — the recovery index, so any compressed-away span stays
;; addressable through faraday.memo. If a projection is wrong, delete it
;; (deactivate!) and rebuild from the ledger.
(ns faraday.agent.projection
  (:require [clojure.string :as str]
            [faraday.bus :as bus]
            [faraday.calculus.mdmin :as mdmin]
            [faraday.memo :as memo]))

(defn- unwrap
  "A loop ctx map carries the transcript under :transcript (the loop's shape),
  :doc or :history; a bare transcript or string passes through."
  [t]
  (cond
    (or (string? t) (sequential? t)) t
    (map? t) (or (:transcript t) (:doc t) (:history t))
    :else nil))

(defn page-doc
  "Read-only extraction of the current large doc: a bare string passes
  through; a loop ctx map yields its :transcript/:doc/:history; a transcript
  (sequential collection of maps) yields its longest string :content. nil
  when nothing carries text — then there is nothing to project and the
  caller passes the request through unchanged."
  [{:keys [transcript doc]}]
  (let [t (unwrap transcript)]
    (or (when (string? doc) doc)
        (when (string? t) t)
        (when (sequential? t)
          (let [texts (keep (fn [m] (when (string? (:content m)) (:content m))) t)]
            (when (seq texts)
              (apply max-key count texts)))))))

(defn memo-handle
  "The recovery handle a breadcrumb carries: memo:sha256:<first-4>@<bytes> —
  the content hash's prefix plus the raw doc's byte length, so the whole span
  is addressable through faraday.memo (read_page's {:memo ..} form)."
  [{:keys [memo-key bytes]}]
  (str "memo:sha256:" (subs memo-key 0 4) "@" bytes))

(defn breadcrumb
  "The stable per-page footer, e.g.
  [faraday page 3/8 | memo:sha256:9f2a@1840 | prev: read_page(2) | next: read_page(4) | toc: read_page(0) | section: \"Architecture\"]
  Page indices are 0-based (0 = TOC). prev/next omit at the edges; toc omits
  on page 0; section omits without a heading."
  [{:keys [page pages memo-key bytes section]}]
  (str "["
       (str/join " | "
                 (remove nil?
                         [(str "faraday page " page "/" pages)
                          (memo-handle {:memo-key memo-key :bytes bytes})
                          (when (pos? page) (str "prev: read_page(" (dec page) ")"))
                          (when (< page (dec pages)) (str "next: read_page(" (inc page) ")"))
                          (when (pos? page) "toc: read_page(0)")
                          (when (seq section)
                            (str "section: " (pr-str (str/replace section #"^#+\s*" ""))))]))
       "]"))

(defn attach-breadcrumbs
  "Append the breadcrumb footer to every page (pure: returns new maps).
  opts {:pages [{:heading ..}] :memo-key k :bytes n}."
  [{:keys [pages memo-key bytes]}]
  (let [n (count pages)]
    (mapv (fn [pg i]
            (assoc pg :breadcrumb
                   (breadcrumb {:page i :pages n :memo-key memo-key
                                :bytes bytes :section (:heading pg)})))
          pages
          (range))))

(defn page-text
  "A page's text with its breadcrumb footer appended."
  [pages i]
  (let [pg (nth pages i)]
    (str (:text pg) "\n\n" (:breadcrumb pg))))

(defn toc-body
  "Page 0's text: label header + intro + section list. The intro is the first
  content page's text capped at :intro-cap chars; the TOC lists every sectioned
  page at its projected position (content page i appears at position i+1,
  because page 0 is the TOC itself)."
  [{:keys [pages label intro-cap]}]
  (let [cap (or intro-cap 400)
        first-text (str (:text (first pages)))
        intro (if (> (count first-text) cap)
                (str (subs first-text 0 cap) "…")
                first-text)
        toc (keep-indexed (fn [i pg]
                            (when-let [h (:heading pg)]
                              (str "- page " (inc i) ": "
                                   (str/replace h #"^#+\s*" ""))))
                          pages)]
    (str "# " label " — contents (" (count pages) " sections)\n\n"
         intro "\n\n## Contents\n"
         (if (seq toc) (str/join "\n" toc) "- (no sections)"))))

(def read-page-tool-spec
  "The read_page tool def that rides a paginated projection: page, batch,
  section jump, or a raw ledger span via the memo."
  {:name "read_page"
   :desc "read one page of the active context projection (page 0 = TOC): {:page n}, {:page n :batch k}, {:section \"Title\"}, or {:memo key :offset 0 :len 512} for a raw ledger span"
   :args "{:page 3} | {:page 3 :batch 3} | {:section \"Security\"} | {:memo \"<key>\" :offset 0 :len 512}"
   :parameters {:type "object"
                :properties {:page {:type "integer"}
                             :batch {:type "integer"}
                             :section {:type "string"}
                             :memo {:type "string"}
                             :offset {:type "integer"}
                             :len {:type "integer"}}}})

(def context-edit-tool-spec
  "The context_edit tool def that rides a paginated projection: drop/keep/
  recall/list over the projection's pages. The ledger is never touched:
  drops are lossless (recall is verbatim)."
  {:name "context_edit"
   :desc "edit the active context projection's working set: drop removes settled pages, keep keeps only the listed pages, recall returns dropped pages verbatim, list shows active vs dropped"
   :args "{\"op\": \"drop\", \"pages\": [2,3]} | {:op \"keep\" :pages [0 1]} | {:op \"recall\" :pages [2]} | {:op \"list\"}"
   :parameters {:type "object"
                :properties {:op {:type "string"}
                             :page {:type "integer"}
                             :pages {:type "array" :items {:type "integer"}}}
                :required ["op"]}})

(defn wire-tools
  "The projection's tool defs in the provider's native function-calling shape
  ({:type \"function\" :function {:name :description :parameters}}) — the same
  wire shape faraday.harness.tools/openai-tools emits for the registry. The
  provider request rides :tools in this shape; the registry keeps the faraday
  shape."
  [specs]
  (mapv (fn [{:keys [name desc parameters]}]
          {:type "function"
           :function {:name name :description desc :parameters parameters}})
        specs))

(defn- memo-span
  "The {:memo k :offset n :len m} form: a raw span of the ledger doc stored
  under its content hash — the recovery path that makes compression safe."
  [memo args]
  (let [k (str (:memo args))
        v (memo/get memo k)]
    (when-not (string? v)
      (throw (ex-info (str "read_page: no memoized doc under " (pr-str k))
                      {:memo k})))
    (let [off (max 0 (long (or (:offset args) 0)))
          len (max 1 (long (or (:len args) 512)))
          end (min (count v) (+ off len))]
      (when (> off (count v))
        (throw (ex-info (str "read_page: offset " off " beyond the doc (" (count v) " chars)")
                        {:memo k :offset off})))
      {:content (subs v off end)
       :next-page nil
       :memo-key k})))

(defn read-page-handler
  "Build the read_page handler: a closure over the ephemeral pages, the memo
  (the recovery index), and the shared dropped set (an atom index -> retained
  page text; a dropped page reads as a structured error pointing at recall,
  and a batch skips dropped pages).
  Forms (an args map):
    {:page n}                      one page (0-based; 0 = TOC)
    {:page n :batch k}             pages n..n+k-1 (batch clamped to 1..3,
                                   default the handler's :batch — config's),
                                   breadcrumbs between, :next-page explicit
    {:section \"Title\"}            jump to the first page with that heading
    {:memo key :offset n :len k}   a raw span from the memo (the ledger doc)
  Returns {:content s :next-page n-or-nil}; an unusable form throws, which the
  dispatch turns into a structured tool error. The handler never touches the
  ledger — pages are ephemeral, the memo is the recovery index."
  [{:keys [pages dropped memo batch] :or {dropped nil}}]
  (let [n (count pages)]
    (fn [args]
      (cond
        (:memo args)
        (memo-span memo args)

        (:section args)
        (let [want (str/lower-case (str (:section args)))
              i (first (keep-indexed
                        (fn [i pg]
                          (when (= want (str/lower-case (str/replace (str (:heading pg)) #"^#+\s*" "")))
                            i))
                        pages))]
          (when-not i
            (throw (ex-info (str "read_page: no section " (pr-str (:section args)))
                            {:section (:section args)})))
          {:content (page-text pages i)
           :next-page (when (< i (dec n)) (inc i))})

        :else
        (let [page (max 0 (long (or (:page args) 0)))
              batch (max 1 (min 3 (long (or (:batch args) batch 1))))]
          (when (>= page n)
            (throw (ex-info (str "read_page: page " page " out of range (0.." (dec n) ")")
                            {:page page :pages n})))
          (when (and dropped (get @dropped page))
            (throw (ex-info (str "read_page: page " page " is dropped -- recall it with context_edit")
                            {:page page :dropped true})))
          (let [last-i (min (dec n) (+ page batch -1))
                live (if dropped
                       (remove (fn [i] (get @dropped i)) (range page (inc last-i)))
                       (range page (inc last-i)))]
            {:content (str/join "\n\n"
                                (map (fn [i] (page-text pages i))
                                     live))
             :next-page (when (< last-i (dec n)) (inc last-i))
             :page page
             :pages-batched (inc (- last-i page))}))))))

(defn context-edit-handler
  "Build the context_edit handler: closure over the projection's pages + the
  mutable dropped set (an atom, index -> {:index :heading :text}). Forms:
    {:op \"drop\" :pages [i j]} or {:op \"drop\" :page i}  remove pages
    {:op \"keep\" :pages [i j]}  keep only the listed pages, drop the rest
    {:op \"recall\" :pages [i j]}  the dropped pages' text, verbatim
    {:op \"list\"}  active vs dropped indices
  Drops never touch the ledger: each dropped page's rendered text is retained
  for verbatim recall, and the raw doc stays addressable through the memo.
  Out-of-range indices, an empty page list, an unknown op, and recalling a
  still-active page all throw -- dispatch turns them into tool errors."
  [{:keys [pages dropped]}]
  (fn [args]
    (let [n (count pages)
          op (str (:op args))
          idxs (mapv long (or (seq (:pages args))
                              (when-let [i (:page args)] [i])))]
      (when (not= op "list")
        (when (empty? idxs)
          (throw (ex-info "context_edit: :pages (or :page) required" {:op op})))
        (doseq [i idxs]
          (when (or (< i 0) (>= i n))
            (throw (ex-info (str "context_edit: page " i " out of range (0.." (dec n) ")")
                            {:page i :pages n})))))
      (case op
        "drop"
        (let [fresh (distinct (remove (fn [i] (get @dropped i)) idxs))
              dupes (remove (set fresh) idxs)
              entries (keep (fn [i]
                              (when (contains? (set fresh) i)
                                {:index i
                                 :heading (:heading (nth pages i))
                                 :text (page-text pages i)}))
                            idxs)]
          (when (seq entries)
            (swap! dropped merge (into {} (map (fn [e] [(:index e) e]) entries))))
          {:content (if (seq fresh)
                      (str "dropped " (count fresh) " page(s): " (str/join ", " fresh)
                           (when (seq dupes)
                             (str " -- already dropped: " (str/join ", " dupes)))
                           "\nrecall verbatim with context_edit({:op \"recall\" :pages ["
                           (str/join ", " fresh) "]}); the ledger is untouched.")
                      (str "nothing new to drop -- every listed page is already dropped"
                           (when (seq dupes) (str ": " (str/join ", " dupes)))))})

        "keep"
        (let [keep-set (set (distinct idxs))
              gone (remove keep-set (range n))
              entries (map (fn [i]
                              {:index i
                               :heading (:heading (nth pages i))
                               :text (page-text pages i)})
                            gone)]
          (swap! dropped merge (into {} (map (fn [e] [(:index e) e]) entries)))
          {:content (str "kept page(s): " (str/join ", " (sort keep-set))
                         "\ndropped " (count gone) " page(s)"
                         (when (seq gone) (str ": " (str/join ", " gone)))
                         "\nrecall any of them verbatim with context_edit({:op \"recall\" :pages [...]})")})

        "recall"
        (let [active-ones (remove (fn [i] (get @dropped i)) idxs)
              dropped-ones (filter (fn [i] (get @dropped i)) idxs)]
          (when (seq active-ones)
            (throw (ex-info (str "context_edit: page(s) " (str/join ", " active-ones)
                                 " still active -- read them with read_page, not recall")
                            {:pages active-ones})))
          {:content (str/join "\n\n"
                              (map (fn [i] (:text (get @dropped i)))
                                   (sort dropped-ones)))})

        "list"
        (let [active-idxs (remove (fn [i] (get @dropped i)) (range n))]
          {:content (str "active pages: " (if (seq active-idxs)
                                            (str/join ", " active-idxs)
                                            "(none)")
                         "\ndropped pages: " (if (seq @dropped)
                                               (str/join ", " (sort (keys @dropped)))
                                               "(none)")
                         "\nrecall dropped pages verbatim with context_edit({:op \"recall\" :pages [...]})")})

        (throw (ex-info (str "context_edit: unknown op " (pr-str (:op args))
                             " -- drop | keep | recall | list")
                        {:op op}))))))

(defn project
  "Pure projection: transcript + memo + task -> model-facing messages + tools.
  Never writes to the ledger; the memo is only read (key-of). The durable
  put! is index-doc!'s job, by the caller.

  opts: {:transcript msgs | :doc s   the canonical ledger view
         :memo memo-handle
         :task {:label s :text s}
         :strategy :none|:mild|:aggressive (default :aggressive)
         :max-tokens n (default 600)}

  Returns {:messages [{:role :content} ..]   system + task + page 0 (TOC)
           :tools [read-page-tool-spec context-edit-tool-spec]
           :provenance {:memo-key :pages :page-shown :label :bytes}
           :handler (read_page closure) and :edit-handler (context_edit closure),
           both nil when there is no doc — the shared dropped atom lets the two
           handlers agree on what the working set currently holds}."
  [{:keys [transcript doc memo task strategy max-tokens batch]
    :or {strategy :aggressive max-tokens 600}}]
  (let [d (page-doc {:transcript transcript :doc doc})
        label (or (:label task) "document")
        key (when d (memo/key-of memo d))
        bytes (count (str d))
        ;; the working set's drop state (index -> retained page text): the
        ;; ledger stays canonical; context_edit moves pages in and out of here
        dropped (atom {})
        ;; page 0 is the TOC; the content pages follow it, renumbered so every
        ;; breadcrumb and read_page index agrees on one numbering.
        pages (when (seq d)
                (let [compressed (mdmin/compress {:text d :strategy strategy})
                      content-pages (mdmin/chunk {:text compressed
                                                  :max-tokens max-tokens})]
                  (when (seq content-pages)
                    (let [toc {:heading nil
                               :text (toc-body {:pages content-pages
                                                :label label})}]
                      (let [all (map-indexed (fn [i pg] (assoc pg :index i))
                                             (cons toc content-pages))]
                        (attach-breadcrumbs {:pages all :memo-key key :bytes bytes}))))))
        task-text (or (:text task)
                      (str "Work from the projected document \"" label
                           "\". Page 0 is the table of contents."))
        sys (str "You are working from a paginated projection of a document "
                 "(the canonical copy lives in the ledger, untouched). "
                 "Page 0 is the table of contents; read any other page with "
                 "read_page(...). Every page footer carries a memo: handle, "
                 "so text compressed away stays recoverable from the ledger.")
        messages (if (seq pages)
                   [{:role "system" :content sys}
                    {:role "user" :content task-text}
                    {:role "user" :content (page-text pages 0)}]
                   [{:role "system" :content sys}
                    {:role "user" :content task-text}])]
    {:messages messages
     :tools [read-page-tool-spec context-edit-tool-spec]
     :provenance {:memo-key key :pages (count pages) :page-shown 0
                  :label label :bytes bytes}
     :handler (when (seq pages)
                (read-page-handler {:pages pages :dropped dropped
                                    :memo memo :batch batch}))
     :edit-handler (when (seq pages)
                     (context-edit-handler {:pages pages :dropped dropped}))}))

(defn index-doc!
  "The recovery index: store the raw doc under its content hash (memo only —
  never the ledger). Returns the key. Idempotent, so re-projecting is free."
  [{:keys [memo doc]}]
  (memo/put! memo doc))

(def active
  "The one active projection per image (the task scope): {:id :handler
  :provenance}. In-image only, like faraday.calculus.budget's atoms — a
  restarted session re-projects from the ledger, which is canonical."
  (atom nil))

(defn activate!
  "Make proj the task-scope projection and record it on the bus
  (:projection/activated — the audit trail: provenance answers 'what did the
  model actually see' from the trace alone). Returns the record."
  [proj]
  (let [rec {:id (:id proj)
             :handler (:handler proj)
             :edit-handler (:edit-handler proj)
             :provenance (:provenance proj)}]
    (reset! active rec)
    (bus/publish! :projection/activated rec)
    rec))

(defn current
  "The active projection record, or nil."
  []
  @active)

(defn deactivate!
  "Drop the active projection (rollback: re-run with :strategy :none and the
  ledger transcript rides verbatim; the ledger was never touched)."
  []
  (reset! active nil)
  nil)

(defn project-request!
  "The pre-call wiring seam (faraday.agent.model's :project opt): index the
  doc into the memo, build the projection, activate it, and return the request
  with projected :messages + :tools. Returns the request unchanged when there
  is no large doc or no memo — the ledger transcript is never rewritten."
  [{:keys [memo request label strategy max-tokens]}]
  (let [doc (page-doc {:transcript (or (:context request) (:messages request))})]
    (if (or (nil? memo) (nil? doc))
      request
      (let [key (index-doc! {:memo memo :doc doc})
            proj (project {:doc doc :memo memo
                           :task {:label (or label "task")}
                           :strategy (or strategy :aggressive)
                           :max-tokens (or max-tokens 600)})]
        (when (:handler proj)
          (activate! (assoc proj :id (str (or label "task") ":" key))))
        (cond-> request
          (:messages proj) (assoc :messages (:messages proj))
          (:tools proj) (assoc :tools (wire-tools (:tools proj)))
          true (assoc :projection-provenance (:provenance proj)))))))
