;; faraday.harness.render - transcript and readout rendering for the chat TUI.
;; Pulled out of faraday.harness.chat (de-composition, Edit 4 chat half): pure
;; text shaping (word-wrap/hard-wrap, markdown-segments, entry-segments,
;; transcript-segments) and the glimmer-tui hiccup for one transcript plus its
;; footer readouts. Pure over its args except the private transcript-cache atoms
;; (a single-entry memo keyed by [messages thinking eval expanded wrap]) and
;; summarize-transcript (the summarizer network seam).
(ns faraday.harness.render
  (:require [clojure.data.json :as json]
            [clojure.string :as str]
            [faraday.tui :as tui]
            [faraday.harness.commands :as cmd]
            [faraday.harness.llm :as llm]
            [faraday.harness.session :as session]
            [faraday.harness.thought :as thought]
            [faraday.harness.turn :as turn]
            [faraday.themes :as themes]
            [glimmer-tui.terminal :as term]
            [jolt.markdown.core :as md]))

;; -- pure: word wrapping ------------------------------------------------------
;; Labels do not wrap (they are measured at their widest line and truncated to
;; their rect), so a chat message is pre-wrapped here into lines that fit, then
;; rendered as one multi-line label (a newline makes a label taller).

(defn word-wrap
  "Wrap `s` into a vector of lines no wider than `width` chars, preserving
  existing newlines and hard-breaking words longer than `width`."
  [s width]
  (let [w (max 1 (long width))]
    (vec
     (mapcat
      (fn [line]
        (if (<= (count line) w)
          [line]
          (loop [rem (str/triml line) acc []]
            (let [n (count rem)]
              (if (<= n w)
                (conj acc rem)
                (let [chunk (subs rem 0 w)
                      cut (str/last-index-of chunk " ")]
                  (if (and cut (pos? cut))
                    (recur (subs rem (inc cut)) (conj acc (subs rem 0 cut)))
                    (recur (subs rem w) (conj acc chunk)))))))))
      (str/split s #"\n" -1)))))

;; -- the tool loop, pure ------------------------------------------------------

(defn hard-wrap
  "Hard-break `s` into lines of at most `width` chars, preserving leading
  whitespace and never reflowing at spaces. Code wraps with this rather than
  word-wrap, because a code line's indentation is part of its meaning."
  [s width]
  (let [w (max 1 (long width))]
    (loop [rem s acc []]
      (if (<= (count rem) w)
        (conj acc rem)
        (recur (subs rem w) (conj acc (subs rem 0 w)))))))

(defn markdown-segments
  "Split assistant markdown into render segments via jolt-markdown. Prose
  segments carry :spans (inline strong/em/strike/code/link) plus the plain
  :text for previews and line counts; fenced code stays verbatim. Numbered
  items keep their number as a render prefix; task lists, rules and tables
  keep their block kind."
  [text]
  (mapv (fn [blk]
          (case (:type blk)
            :heading {:t :heading :kind :heading :level (:level blk)
                      :text (md/spans-text (:spans blk))
                      :spans (:spans blk)}
            :quote {:t :line :kind :quote
                    :text (md/spans-text (:spans blk))
                    :spans (:spans blk)}
            :bullet {:t :line :kind :bullet
                     :text (md/spans-text (:spans blk))
                     :spans (:spans blk)}
            :task {:t :line :kind :task
                   :checked? (:checked? blk)
                   :text (md/spans-text (:spans blk))
                   :spans (:spans blk)}
            :numbered {:t :line :kind :numbered :n (:n blk)
                       :text (md/spans-text (:spans blk))
                       :spans (:spans blk)}
            :hr {:t :hr}
            :table {:t :table :rows (:rows blk) :aligns (:aligns blk)}
            :text {:t :line :kind :text
                   :text (md/spans-text (:spans blk))
                   :spans (:spans blk)}
            :code {:t :code :lines (:lines blk)}))
        (md/parse-blocks (str text))))

;; Test-pinned: chat_test.clj reaches this via #'render/markdown-lines (the
;; "simple highlighter shape the tests pin"), so kondo's unused-private-var
;; analysis (which doesn't see #' refs in tests) must not be trusted alone here.
(defn- markdown-lines
  "The per-line view of markdown-segments: [[kind text] ...], a code block
  flattening to :code lines. This is the simple highlighter shape the tests pin;
  the transcript renders markdown-segments directly."
  [text]
  (vec
   (mapcat (fn [seg]
             (case (:t seg)
               :code (map (fn [l] [:code l]) (:lines seg))
               :hr [[:hr ""]]
               :table [[:table (str/join " | " (map #(str/join " " %) (:rows seg)))]]
               (case (:kind seg)
                 :numbered [[:numbered (str (:n seg) ". " (:text seg))]]
                 [[(:kind seg) (:text seg)]])))
           (markdown-segments text))))

(defn entry-segments
  "One conversation entry as render segments. `wrap` is the prose column width;
  code hard-wraps to the same width without reflowing."
  [e wrap]
  (case (:role e)
    :user
    (map (fn [line] {:t :line :role :user :kind :text :text line})
         (word-wrap (or (:content e) (:text e)) wrap))

    :assistant
    (mapcat
     (fn [seg]
       (case (:t seg)
         :code [{:t :code :role :assistant
                 :lines (vec (mapcat #(hard-wrap % wrap) (:lines seg)))}]
         :hr [{:t :hr :role :assistant}]
         :table [{:t :table :role :assistant
                  :rows (:rows seg) :aligns (:aligns seg) :width wrap}]
         :heading [{:t :heading :role :assistant :level (or (:level seg) 1)
                    :lines (md/wrap-spans (:spans seg) wrap)}]
         (let [lines (md/wrap-spans (:spans seg) wrap)
               kind (:kind seg)]
           (if (empty? lines)
             ;; a blank markdown line stays one blank row, so paragraphs keep
             ;; their separation while adjacent blocks (a tight list) touch
             [{:t :spacer}]
             (cond
               (= :bullet kind)
               (map-indexed
                (fn [i line]
                  {:t :line :role :assistant
                   :kind (if (zero? i) :bullet :bullet-cont)
                   :text (md/spans-text line)
                   :spans line})
                lines)
               (= :task kind)
               (map-indexed
                (fn [i line]
                  (cond-> {:t :line :role :assistant
                           :kind (if (zero? i) :task :task-cont)
                           :text (md/spans-text line)
                           :spans line}
                    (zero? i) (assoc :checked? (:checked? seg))))
                lines)
               (= :numbered kind)
               (map-indexed
                (fn [i line]
                  {:t :line :role :assistant
                   :kind (if (zero? i) :numbered :numbered-cont)
                   :num (:n seg)
                   :text (md/spans-text line)
                   :spans line})
                lines)
               :else
               (map (fn [line] {:t :line :role :assistant :kind kind
                                :text (md/spans-text line)
                                :spans line})
                    lines))))))
     (markdown-segments (or (:content e) (:text e))))

    :tool-call
    (map (fn [line] {:t :line :role :tool-call :kind :text :text line})
         (word-wrap (let [argv (seq (:argv (:args e)))
                          path (tui/call-full-path e)
                          txt (str (or (:name e) "")
                                   (cond path (str " " path)
                                         argv (str " " (str/join " " (map str argv)))
                                         :else ""))]
                      (if (str/blank? txt) "tool-call" txt))
                    wrap))

    :tool-result
    (map (fn [line] {:t :line :role :tool-result :kind :text :text line})
         (word-wrap (turn/format-tool-result
                     (select-keys e [:name :status :exit :error :text]))
                    wrap))

    :eval
    (map (fn [line] {:t :line :role :eval :kind :text :text line})
         (word-wrap (:text e) wrap))

    :thinking (thought/segments (assoc e :cols wrap))

    ;; any other unknown role reads as assistant prose with inline markdown
    ;; highlighting, so **bold**/`code`/etc style as the text streams in, not
    ;; only after the final answer lands.
    (let [spans (md/parse-inline (str (or (:content e) (:text e))))]
      (map (fn [line] {:t :line :role :assistant :kind :text
                       :text (md/spans-text line)
                       :spans line})
           (md/wrap-spans spans wrap)))))

(defn transcript-segments
  "The whole conversation as render segments; blank prose lines are dropped so
  empty model turns don't pad the transcript with dead space."
  [messages wrap]
  (->> messages
       (mapcat #(entry-segments % wrap))
       (remove (fn [seg]
                 (or (= :spacer (:t seg))
                     (and (= :line (:t seg))
                          (str/blank? (str (:text seg)))))))
       vec))

  (defn- line-style
  "Colour/style props for one transcript line."
  [role kind]
  (case role
    :user {:color (themes/color :user) :bold true}
    :assistant (case kind
                 :heading {:color (themes/color :heading) :bold true}
                 :quote {:color (themes/color :muted) :dim true}
                 :bullet {:color (themes/color :body)}
                 {:color (themes/color :body)})
    :tool-call {:color (themes/color :tool) :bold true}
    :tool-result {:color (themes/color :muted) :dim true}
    :eval {:color (themes/color :muted) :dim true}
    :thought (case kind
               :thought-head {:color (themes/color :accent) :bold true}
               {:color (themes/color :muted) :dim true})
    {:color (themes/color :body)}))

(defn- line-prefix
  ([role kind] (line-prefix role kind nil nil))
  ([role kind checked?] (line-prefix role kind checked? nil))
  ([role kind checked? num]
   (case role
     :user "you> "
     :tool-call "  → "
     :tool-result "    "
     :eval "    "
     :thought (case kind
                :thought-head ""
                "  ")
     :assistant (case kind
                  :heading "▍ "
                  :quote "│ "
                  :bullet "  • "
                  :bullet-cont "    "
                  :task (if checked? "  ☑ " "  ☐ ")
                  :task-cont "    "
                  :numbered (str "  " num ". ")
                  :numbered-cont (apply str (repeat (+ 4 (count (str num))) " "))
                  "")
     "")))

(defn- span-props
  "Style props for one inline span: the line's own style by default, overlaid
  with the span's emphasis. glimmer-tui has no italic or strikethrough, so em
  renders underlined and strikethrough renders dim (the terminal conventions)."
  [base {:keys [style]}]
  (let [style (or style #{})]
    (cond-> base
      (:strong style) (assoc :bold true :color (themes/color :strong))
      (:em style)     (assoc :underline true)
      (:strike style) (assoc :dim true)
      (:code style)   (assoc :color (themes/color :inline-code))
      (:link style)   (assoc :color (themes/color :link) :underline true))))

(defn- spans-hiccup
  "A prose line as hiccup: an optional prefix label (bullet/heading/quote
  marker) followed by one label per span, so inline styles render per-span."
  [role kind prefix spans]
  (let [base (line-style role kind)]
    (if (and (empty? prefix) (= 1 (count spans)))
      (let [s (first spans)]
        [:label (assoc (span-props base s) :label (:text s))])
      (into [:hbox {:spacing 0}]
            (concat
             (when (seq prefix)
               [[:label (assoc base :label prefix)]])
             (map (fn [s]
                    [:label (assoc (span-props base s) :label (:text s))])
                  spans))))))

(defn- pad-cell
  [s w align]
  (let [s (str s)
        pad (max 0 (- w (count s)))]
    (case align
      :right (str (apply str (repeat pad " ")) s)
      :center (let [l (quot pad 2) r (- pad l)]
                (str (apply str (repeat l " ")) s (apply str (repeat r " "))))
      (str s (apply str (repeat pad " "))))))

(defn- table-lines
  "Aligned text lines for a markdown table's :rows/:aligns, no wider than
  `width`. Line 0 is the header, line 1 the divider."
  [rows aligns width]
  (let [rows (vec rows)
        ncol (apply max 1 (map count rows))
        aligns (vec (take ncol (concat aligns (repeat :left))))
        maxw (max 6 (- width 6))
        desired (mapv (fn [c]
                        (min maxw (max 4 (apply max 4 (map #(count (str (nth % c ""))) rows)))))
                      (range ncol))
        seps (* 2 (max 0 (dec ncol)))
        colw (if (<= (+ (reduce + desired) seps) width)
               desired
               (loop [ws desired budget (- (+ (reduce + desired) seps) width)]
                 (if (or (zero? budget) (every? #(<= % 4) ws))
                   ws
                   (let [i (first (apply max-key second (map-indexed vector ws)))]
                     (recur (update ws i dec) (dec budget))))))
        cell-lines (mapv (fn [row]
                           (mapv (fn [c] (hard-wrap (str (nth row c "")) (colw c)))
                                 (range ncol)))
                         rows)
        row-h (mapv (fn [cells] (apply max 1 (map count cells))) cell-lines)
        align-cell (fn [s c] (pad-cell s (colw c) (nth aligns c :left)))
        render-row (fn [cells h]
                     (mapv (fn [ln]
                             (str/join "  "
                                       (map-indexed (fn [c _]
                                                      (align-cell (nth (nth cells c) ln "")
                                                                  c))
                                                    (range ncol))))
                           (range h)))
        divider (str/join "  " (mapv (fn [c] (apply str (repeat (colw c) "─"))) (range ncol)))]
    (vec (concat
          (render-row (first cell-lines) (row-h 0))
          [divider]
          (mapcat (fn [i] (render-row (cell-lines i) (row-h i)))
                  (range 1 (count cell-lines)))))))

  (defn- table-hiccup
  [seg]
  (let [lines (table-lines (:rows seg) (:aligns seg) (:width seg))]
    [:box {:bg (themes/color :code-slab) :hexpand true}
     (into [:vbox {:spacing 0 :padding [0 1 0 1]}]
           (map-indexed
            (fn [i line]
              [:label {:label line
                       :color (cond
                                (zero? i) (themes/color :heading)
                                (= 1 i) (themes/color :muted)
                                :else (themes/color :inline-code))
                       :bold (zero? i)}])
            lines))]))

  (defn segment-hiccup
  "One render segment as hiccup."
  [seg]
  (case (:t seg)
    :code [:box {:bg (themes/color :code-slab) :hexpand true}
           [:label {:label (str/join "\n" (:lines seg))
                    :color (themes/color :inline-code)
                    :padding [0 1 0 1]}]]
    :hr [:separator {:char "─" :color (themes/color :muted) :hexpand true}]
    :table (table-hiccup seg)
    :spacer [:label {:label " "}]
    :heading [:box {:bg (themes/heading-band (:level seg)) :hexpand true}
              [:label {:label (str/join "\n" (map #(md/spans-text %) (:lines seg)))
                       :color (themes/color :heading) :bold true
                       :padding [0 1 0 1]}]]
    (let [{:keys [role kind text spans checked? num]} seg]
      (if (and (#{:assistant :thought} role) (seq spans))
        (spans-hiccup role kind (line-prefix role kind checked? num) spans)
        [:label (assoc (line-style role kind)
                       :label (str (line-prefix role kind checked? num) text))]))))

(defn- line-label
  "When `seg` renders as one label, its text and label props; nil when it would
  render as an hbox of spans (a prefix plus styled spans, or several spans).
  Grouping consecutive segments that share props into one multi-line label is
  what keeps a long transcript scrollable: a plain answer becomes one label
  instead of one label per line."
  [{:keys [role kind text spans checked? num] :as seg}]
  (when (= :line (:t seg))
    (let [prefix (line-prefix role kind checked? num)
          base (line-style role kind)]
      (if (and (#{:assistant :thought} role) (seq spans))
        (when (and (empty? prefix) (= 1 (count spans)))
          (let [s (first spans)]
            {:text (:text s)
             :props (span-props base s)}))
        {:text (str prefix text)
         :props base}))))

(defn- line-segs-hiccup
  "A run of :line segments as hiccup, grouping consecutive segments that render
  with identical label props into one multi-line label."
  [segs]
  (let [labeled (mapv (fn [seg] (or (line-label seg) {:seg seg})) segs)]
    (loop [remaining labeled out []]
      (if (empty? remaining)
        (vec out)
        (let [item (first remaining)]
          (if-let [props (:props item)]
            (let [run (take-while #(and (:props %) (= props (:props %))) remaining)
                  n (count run)]
              (recur (drop n remaining)
                     (conj out [:label (assoc props :label (str/join "\n" (map :text run)))])))
            (recur (next remaining)
                   (conj out (segment-hiccup (:seg item))))))))))

;; -- folding -----------------------------------------------------------------
;; Tool results and long code blocks are the bulky, low-signal parts of a
;; transcript, so they fold to a one-line header; Enter on the header (or a
;; click) toggles the body. `expanded` holds the set of keys the operator has
;; opened — a key is the entry index, or [entry-index :code code-index]. Tool
;; results are folded by default; short code blocks stay open.

(defn- toggle-expanded! [expanded k]
  (swap! expanded (fn [s] (if (contains? s k) (disj s k) (conj s k)))))

(defn- fold-header
  "A button that toggles fold key `k`; `open?` picks the glyph."
  [expanded k open? label]
  [:button {:label (str (if open? "▾ " "▸ ") label)
            :color (themes/color :muted)
            :on-click #(toggle-expanded! expanded k)}])

(defn- fold-vbox
  "A vbox whose `header` always shows and whose `body` shows only when the fold
  is `open?`. A closed fold's nil body is dropped, so reconcile never sees a nil
  child (a nil hiccup has no :tag/:spec and crashes compile!)."
  [open? header body]
  (into [:vbox {:spacing 0}] (remove nil? [header (when open? body)])))

(defn- assistant-segs-hiccup
  "An assistant entry's segments as hiccup: long code blocks keep their fold
  header, and runs of plain :line segments collapse into one multi-line label
  per style, so a 500-line answer is a handful of labels rather than 500."
  [expanded last-assistant? i segs]
  (loop [segs (seq segs) code-idx 0 out []]
    (if-not segs
      (vec out)
      (let [seg (first segs)]
        (cond
          (= :code (:t seg))
          (let [k [i :code code-idx]
                open? (contains? @expanded k)
                lines (count (:lines seg))]
            (recur (next segs) (inc code-idx)
                   (conj out
                         (if (and (not last-assistant?) (> lines 12))
                           (fold-vbox open?
                                      (fold-header expanded k open? (str "code · " lines " lines"))
                                      (segment-hiccup seg))
                           (segment-hiccup seg)))))

          (= :line (:t seg))
          (let [run (take-while #(= :line (:t %)) segs)
                n (count run)]
            (recur (drop n segs) code-idx
                   (into out (line-segs-hiccup run))))

          :else
          (recur (next segs) code-idx (conj out (segment-hiccup seg))))))))

(defn- tool-result-summary
  "One line for a folded tool result: name, status, exit, and line count."
  [e]
  (let [lines (count (str/split-lines (str (or (:text e) ""))))]
    (str "tool " (:name e) " · " (name (or (:status e) :?))
         (when (some? (:exit e)) (str " · exit " (:exit e)))
         " · " lines " lines")))

(defn- tool-result-body
  "The tool's stdout as a code slab, verbatim; the header already says what it is."
  [e wrap]
  (let [lines (->> (str/split-lines (str (or (:text e) "")))
                   (mapcat #(hard-wrap % wrap)))]
    [:box {:bg (themes/color :code-slab) :hexpand true}
     [:label {:label (str/join "\n" lines)
              :color (themes/color :inline-code)
              :padding [0 1 0 1]}]]))

(defn- seg-line-count
  "Rendered line count of entry-segments output: prose segments are one line
  each, a code segment counts its verbatim lines."
  [segs]
  (reduce (fn [n seg] (+ n (if (contains? #{:code :heading} (:t seg)) (count (:lines seg)) 1))) 0 segs))

(defn- assistant-summary
  "Fold header for a long assistant answer: its line count and a one-line
  preview of its prose."
  [segs lines]
  (let [preview (some (fn [s] (when (= :line (:t s)) (str/trim (:text s)))) segs)
        preview (when (and preview (seq preview))
                  (if (> (count preview) 40) (str (subs preview 0 40) "…") preview))]
    (str "assistant · " lines " lines" (when preview (str " · " preview)))))

(defn- group-tool-steps
  "Pair each :tool-call with the :tool-result that immediately follows it into
  one {:role :tool-step :call .. :result ..} entry; a call or result with no
  pair is left as-is. Greedy left-to-right, so earlier pairs keep their
  position as the transcript appends."
  [messages]
  (loop [ms (seq messages) out []]
    (if-not ms
      (vec out)
      (let [e (first ms)
            r (second ms)]
        (if (and (= :tool-call (:role e))
                 (= :tool-result (:role r))
                 (= (:name e) (:name r)))
          (recur (nnext ms) (conj out {:role :tool-step :call e :result r}))
          (recur (next ms) (conj out e)))))))

(defn- tool-step-summary
  "Fold header for one tool step: tool name, a clipped view of the argv, then
  status/exit/line-count. The command leads so it stays readable while the
  output is folded."
  [call result]
  (let [tool-name (str (:name call))
        cmd (tui/call-command call)
        cmd (when (and cmd (seq cmd))
              (if (> (count cmd) 40) (str (subs cmd 0 40) "…") cmd))
        lines (count (str/split-lines (str (or (:text result) ""))))]
    (str "→ " tool-name
         (when cmd (str " " cmd))
         " · " (name (or (:status result) :?))
         (when (some? (:exit result)) (str " · exit " (:exit result)))
         " · " lines " lines")))

(defn- entry-hiccup
  "One conversation entry as hiccup: tool steps, tool results, long code blocks
  and long assistant prose are all foldable (collapsed to a header; Enter/click
  opens). The latest assistant answer stays open so the operator reads it whole;
  only earlier long answers fold. `i` is the entry index — stable because
  messages only append."
  [expanded wrap last-assistant? i e]
  (case (:role e)
    :tool-step
    (let [{:keys [call result]} e
          open? (contains? @expanded i)]
      (fold-vbox open?
                 (fold-header expanded i open? (tool-step-summary call result))
                 [:vbox {:spacing 0}
                  (into [:vbox {:spacing 0}]
                        (line-segs-hiccup (entry-segments call wrap)))
                  (tool-result-body result wrap)]))

    :tool-result
    (let [open? (contains? @expanded i)]
      (fold-vbox open?
                 (fold-header expanded i open? (tool-result-summary e))
                 (tool-result-body e wrap)))

    :assistant
    (let [segs (entry-segments e wrap)
          prose-lines (count (remove #(= :code (:t %)) segs))]
      (if (and (> prose-lines 8) (not last-assistant?))
        ;; an older long answer collapses whole; the latest one stays open to read
        (let [k [i :assistant]
              open? (contains? @expanded k)]
          (fold-vbox open?
                     (fold-header expanded k open? (assistant-summary segs (seg-line-count segs)))
                     (into [:vbox {:spacing 0}]
                           (assistant-segs-hiccup expanded last-assistant? i segs))))
        (into [:vbox {:spacing 0}]
              (assistant-segs-hiccup expanded last-assistant? i segs))))

    :user
    [:box {:bg (themes/color :user-block) :hexpand true}
     (into [:vbox {:spacing 0 :padding [0 1 0 1]}]
           (line-segs-hiccup (entry-segments e wrap)))]

    (into [:vbox {:spacing 0}]
          (line-segs-hiccup (entry-segments e wrap)))))

;; -- clipboard (OSC 52) ------------------------------------------------------
;; Native terminal copy (drag-select / Ctrl+Shift+C) works again because faraday
;; runs glimmer-tui with :mouse? false. This is the explicit copy: Ctrl+X yanks
;; the last answer onto the terminal clipboard through glimmer-tui.terminal's
;; OSC 52 writer, which most terminals honour and the rest ignore silently.
(defn emit-clipboard!
  "Yank `text` onto the terminal clipboard via glimmer-tui.terminal's OSC 52
  writer, which most terminals honour and the rest ignore silently."
  [text] (term/copy! text))

  (defn- transcript-view
  "The transcript vbox hiccup for `messages`. `thinking` is the live reasoning
  text, `answer` the live answer and `eval` the live tool output, appended as
  synthetic :thinking, :assistant and :eval entries (never persisted; a thought
  that lands with an answer is carried on that entry instead). Pure in its args,
  so a cached caller can reuse the same hiccup object while the transcript is
  unchanged."
  [messages thinking answer eval expanded wrap]
  (let [grouped (cond-> (vec (thought/expand (group-tool-steps messages)))
                  (seq thinking) (conj {:role :thinking :text thinking :live? true})
                  (seq answer) (conj {:role :assistant :content answer})
                  (seq eval) (conj {:role :eval :text eval}))
        last-assistant-idx (last (keep-indexed (fn [i e] (when (= :assistant (:role e)) i)) grouped))]
    (into [:vbox {:spacing 0 :padding [1 2 1 1]}]
          (if (empty? grouped)
            [[:label {:label "Type a task; faraday runs tools and answers." :dim true}]]
            (map-indexed (fn [i e] (entry-hiccup expanded wrap (= i last-assistant-idx) i e)) grouped)))))

(defonce ^:private transcript-cache (atom nil))
(defonce ^:private transcript-key (atom nil))

(defn transcript-view-cached
  "Single-entry memo over transcript-view: keyed by [messages thinking answer
  eval @expanded wrap], so an unchanged transcript returns the identical hiccup
  object."
  [messages thinking answer eval expanded wrap]
  (let [k [messages thinking answer eval @expanded wrap]]
    (if (= @transcript-key k)
      @transcript-cache
      (let [h (transcript-view messages thinking answer eval expanded wrap)]
        (reset! transcript-key k)
        (reset! transcript-cache h)
        h))))

(defn command-dropdown
  "The / command picker drawn above the composer: up to `max-rows` matching
  commands, the selected row highlighted, and a footer of picker keys. Pure over
  the visible slice from commands/visible-window, so the selection stays pinned
  instead of spilling past a short terminal."
  [matches selected]
  (let [max-rows 8
        [start n] (cmd/visible-window matches selected max-rows)
        shown (subvec matches start (+ start n))]
    [:vbox {:bg (themes/color :canvas) :margin [0 1 0 0] :spacing 0}
     (if (seq shown)
       (into [:vbox {:spacing 0}]
             (map-indexed
              (fn [i c]
                (let [sel? (= (+ start i) selected)
                      name-color (if sel? (themes/color :accent) (themes/color :body))]
                  [:hbox {:hexpand true :spacing 2 :padding [0 1]}
                   [:hbox {:spacing 0}
                    [:label {:label " "
                             :bg (if sel? (themes/color :selection) (themes/color :canvas))}]
                    [:label {:label (:matched c)
                             :color name-color
                             :bold sel?
                             :bg (themes/color :canvas)}]]
                   [:label {:label (:description c)
                            :color (themes/color :chrome)
                            :halign :end :hexpand true
                            :bg (themes/color :canvas)}]]))
              shown))
       [:label {:label "  no matching command" :color (themes/color :muted) :dim true}])
     [:hbox {:padding [0 1]}
      [:label {:label (str (count matches) " command"
                           (when (not= 1 (count matches)) "s"))
               :color (themes/color :muted) :dim true}]
      [:label {:label "↑↓ choose · tab complete · enter run · esc close"
               :color (themes/color :muted) :dim true :halign :end :hexpand true}]]]))

(defn summarize-prompt
  "Run one plain (non-tool-calling) completion on a finished prompt via a
  summarizer cfg (base-url/api-key/model). Low effort; returns the trimmed
  summary text. When `usage` (a ratom) is supplied, the summarizer call's
  token usage is accumulated into it, so /cost counts compression too. Throws
  on transport/model failure so callers can flash the error or fall back."
  [cfg prompt & [usage]]
  (let [resp (json/read-str
              (llm/curl-http
               (assoc cfg :reasoning "low")
               [{:role "user" :content prompt}])
              :key-fn keyword)]
    (when usage
      (swap! usage llm/add-usage (llm/response-usage resp)))
    (str/trim (str (get-in resp [:choices 0 :message :content])))))

(defn summarize-transcript
  "Compress a transcript string into a short standing summary via
  summarize-prompt. This is the /compact seam; wrap-compress's :summarize
  seam uses summarize-prompt directly with the 7-section prompt it built."
  [cfg transcript & [usage]]
  (summarize-prompt
   cfg
   (str "Compress the faraday session transcript below into a short "
        "standing summary: what the operator asked, what was done, "
        "what remains open. Answer with only the summary, no preamble.\n\n"
        transcript)
   usage))

;; -- footer -------------------------------------------------------------------

(defn human-tokens
  "1234 -> \"1.2k\"; under 1000 stays as-is, and a trailing .0 is stripped."
  [n]
  (let [n (long (or n 0))]
    (if (>= n 1000)
      (let [s (format "%.1f" (/ n 1000.0))]
        (str (if (str/ends-with? s ".0") (subs s 0 (- (count s) 2)) s) "k"))
      (str n))))

(defn shorten-home
  "~/.x for paths under the user's home; any other path unchanged."
  [p]
  (let [p (str (or p ""))
        home (System/getProperty "user.home")]
    (if (and (seq home) (str/starts-with? p home))
      (str "~" (subs p (count home)))
      p)))

(defn usage-readout
  "One-line token usage with the cache share: \"↑1.2k(310c) ↓480\". The (cached)
  part appears only when the provider reported a cache read."
  [usage]
  (let [u (or usage {})
        p (long (or (:prompt_tokens u) 0))
        c (long (or (:completion_tokens u) 0))
        cached (long (or (:cached-input-tokens u) 0))]
    (str "↑" (human-tokens p)
         (when (pos? cached) (str "(" (human-tokens cached) "c)"))
         " ↓" (human-tokens c))))

(defn ctx-readout
  "The context estimate against its window: \"ctx 24k/64k 37%\", \"ctx 24k/?\"
  when the window is unproven, \"ctx 24k/≥12k\" when only a floor is known."
  [est]
  (let [e (or est {})
        est-tokens (human-tokens (:estimated e))
        budget (:budget e)
        floor (:floor e)]
    (cond
      (and (number? budget) (pos? budget))
      (str "ctx " est-tokens "/" (human-tokens budget) " "
           (long (Math/round (* 100 (/ (double (or (:estimated e) 0)) (double budget))))) "%")
      (and (number? floor) (pos? floor))
      (str "ctx " est-tokens "/≥" (human-tokens floor))
      :else
      (str "ctx " est-tokens "/?"))))

(defn footer-readout
  "One bottom status line: git branch · thread · cwd · usage · context · model.
  Pure over already-resolved fields; nil branch/thread/cwd drop out."
  [{:keys [branch thread-id cwd usage ctx model]}]
  (str/join "  "
            (filter seq
                    [(when branch (str branch))
                     (when thread-id
                       (str "#" (session/short-thread-id thread-id)))
                     (when cwd (shorten-home cwd))
                     (usage-readout usage)
                     (ctx-readout ctx)
                     (when model (str model))])))
