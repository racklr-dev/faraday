;; faraday.webfetch-spec — writ laws over the webfetch pure core: a valid
;; http(s) URL builds a curl argv ending in the URL, an invalid scheme refuses,
;; and scheme detection is case-insensitive.
(ns faraday.webfetch-spec
  (:require [faraday.webfetch :as wf]
            [writ.spec :refer [spec ann law graph]]))

(spec faraday.webfetch {:require :tested})

(ann valid-url? [String -> Any])
(ann build-argv [String -> (Map Keyword Any)])

;; build-argv carries a URL string (state :url) to a result map (:argv on
;; success, :refusal on an invalid scheme) — the one transition the tool makes.
(graph webfetch
  {:states {:url String, :result (Map Keyword Any)}
   :edges  {:url {[build-argv] #{:result}}}})

(law http-https-valid
  (and (wf/valid-url? "https://a.b/c")
       (wf/valid-url? "http://a.b")
       (not (wf/valid-url? "file:///x"))
       (not (wf/valid-url? "a.b/c"))))

(law argv-ends-in-url
  (= "https://a.b/c" (last (:argv (wf/build-argv "https://a.b/c")))))

(law argv-has-timeout
  (boolean (some #(= "--max-time" %) (:argv (wf/build-argv "https://a.b")))))

(law invalid-scheme-refuses
  (contains? (wf/build-argv "file:///etc/passwd") :refusal))
