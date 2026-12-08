;; faraday.webfetch — the pure core of the webfetch tool: URL validation and
;; argv building. The tool fetches a URL by running curl INSIDE the sandbox, so
;; the existing egress allow-list is the single source of truth; this namespace
;; only decides what argv to hand the sandbox exec, so it is writ-checkable.
(ns faraday.webfetch
  (:require [clojure.string :as str]))

(def ^:private timeout-s 30)

(defn- scheme [url]
  (when-let [[_ s] (re-matches #"(?i)([a-z][a-z0-9+.-]*)://.*" (str url))]
    (str/lower-case s)))

(defn valid-url?
  "True for an http(s) URL (an absolute URL with an http or https scheme)."
  [url]
  (contains? #{"http" "https"} (scheme url)))

(defn build-argv
  "The curl argv to fetch url: curl -sS --max-time <n> -- <url>. Returns
  {:argv [...]} on success, or {:refusal msg} when the URL is not an http(s) URL."
  [url]
  (if (valid-url? url)
    {:argv ["curl" "-sS" "--max-time" (str timeout-s) "--" (str url)]}
    {:refusal (str "webfetch: " (pr-str url) " is not an http(s) URL — only "
                   "http/https are fetchable; for a local file use read_file.")}))
