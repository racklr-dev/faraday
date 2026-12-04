;; faraday.core-request-spec — the writ spec for faraday.core.request, the
;; pure request-shaping half of the plane gate. States what shell-quoting and
;; egress key-normalization mean, so writ can test them over generated inputs
;; (the behavior half lives in spec/plane.feature, which tags these laws with
;; @covered-by-writ).
(ns faraday.core-request-spec
  (:require [clojure.string :as str]
            [faraday.core.request :as req]
            [writ.spec :refer [spec ann refine law graph]]))

(spec faraday.core.request {:require :tested})

(ann shell-quote [String -> String])
(ann argv->command [(List String) -> String])
(ann ->cedar-egress [Any -> Any])

(graph argv->command
  {:states {:argv (List String), :command String}
   :edges  {:argv {[argv->command] #{:command}}}})

;; every shell-quoted element is wrapped in single quotes
(law shell-quote-wraps-in-single-quotes
  (forall [s String]
    (and (str/starts-with? (req/shell-quote s) "'")
         (str/ends-with? (req/shell-quote s) "'"))))

;; an empty argv becomes the empty command (validation lives in the caller)
(law empty-argv-is-the-empty-command
  (= "" (req/argv->command [])))

;; a simple argv is its elements, each single-quoted, space-joined
(law simple-argv-is-joined-quoted-elements
  (= (req/argv->command ["echo" "hi"])
     "'echo' 'hi'"))

;; egress keys normalize hyphen -> underscore (Cedar identifiers)
(law egress-keys-normalize-hyphens-to-underscores
  (= (req/->cedar-egress {:egress-id "e" :allow-cidrs ["1.1.1.1/32"]
                          :host-gateway true :default "deny"})
     {:egress_id "e" :allow_cidrs ["1.1.1.1/32"]
      :host_gateway true :default "deny"}))

;; nil-valued egress fields are dropped, not carried as Cedar attributes
(law egress-drops-nil-fields
  (= (req/->cedar-egress {:egress-id "e" :dns nil :default "deny"})
     {:egress_id "e" :default "deny"}))

;; a nil egress (no contract) normalizes to nil
(law egress-nil-is-nil
  (= nil (req/->cedar-egress nil)))
