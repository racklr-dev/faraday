;; faraday.calculus.clamp — the hard block on large reads. A tool result over
;; the ceiling never rides into the transcript whole: its text fields are
;; truncated to the limit and a trailer suggests paginating or a line-numbered
;; read. Pure over (text-or-result, limit) — no stores, no globals — so the
;; ledger and the file on disk stay the canonical copies and clamping a view
;; loses nothing recoverable: the model re-reads the span it needs. The live
;; ceiling lives in the harness (config :tool-result-limit), which passes it in.
(ns faraday.calculus.clamp
  (:require [clojure.string :as str]))

(def default-limit
  "The default tool-result ceiling in characters (~5 KB). A result over it is
  truncated and pointed at a paginated / line-numbered read instead of riding
  into the transcript whole."
  5192)

(defn clamp-text
  "Truncate s to limit characters, appending the pagination hint when cut.
  Returns {:text :truncated? :shown :total}. Never grows the text: a result at
  or under the limit passes through verbatim."
  [s limit]
  (let [s (str (or s ""))
        limit (max 1 (long limit))
        lines (count (str/split-lines s))]
    (if (<= (count s) limit)
      {:text s :truncated? false :shown (count s) :total (count s)}
      (let [hint (str "\n\n[faraday: read truncated — showing the first " limit " of " (count s)
                      " characters" (when (pos? lines) (str " (" lines " lines total)"))
                      ". Large reads are blocked; read the span you need instead:\n"
                      "  read_file(:path \"<file>\" :start 1 :end 200)  ; line-numbered read\n"
                      "  sed -n '1,200p' <file>                        ; shell line range\n"
                      "  wc -l <file>                                  ; size it first, then page]")]
        {:text (str (subs s 0 limit) hint)
         :truncated? true :shown limit :total (count s)}))))

(defn clamp-result
  "Clamp a run_shell-shaped result's :stdout/:stderr/:error text fields to
  limit characters. Returns the result with :truncated? true when anything was
  cut; :status/:exit/:progress? are never touched, so the tool loop still reads
  it as the tool left it. Idempotent: a result already marked :truncated?
  passes through unchanged, so clamping at two chokepoints (chat's :exec
  wrapper and tools/dispatch) is safe."
  [result limit]
  (if (or (nil? result) (:truncated? result))
    result
    (let [limit (max 1 (long limit))]
      (reduce
       (fn [r k]
         (let [t (get r k)]
           (if (string? t)
             (let [c (clamp-text t limit)]
               (if (:truncated? c)
                 (-> r (assoc k (:text c)) (assoc :truncated? true))
                 r))
             r)))
       result
       [:stdout :stderr :error]))))
