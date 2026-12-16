;; faraday.calculus-mdmin-spec — the writ spec for the pure text half of
;; context projection. mdmin compress sheds whitespace redundancy — and, at
;; :aggressive, duplicate adjacent lines and filler phrases — without ever
;; touching fenced code; chunk splits a doc on ATX headings into
;; token-bounded pages. These are the laws the projection's recomputability
;; rests on: the same ledger text always compresses and chunks the same way.
(ns faraday.calculus-mdmin-spec
  (:require [faraday.calculus.mdmin :as m]
            [writ.spec :refer [spec ann refine law]]))

(spec faraday.calculus.mdmin {:require :tested})

;; The option maps the pipeline trades in, and the token estimate: refine
;; aliases are what writ's type checker counts as declared.
(refine CompressOpts (Map Keyword Any))
(refine ChunkOpts (Map Keyword Any))
(refine Tokens Nat)

(ann estimate-tokens [String -> Tokens])
(ann compress [CompressOpts -> String])
(ann chunk [ChunkOpts -> (Vec (Map Keyword Any))])

;; the private loop helpers the static gate checks for descent
(ann paragraphs [(Vec String) -> (Vec (Vec String))])
(ann sections [(Vec String) -> (Vec (Map Keyword Any))])
(ann pack-section [(Vec (Vec String)) Nat Any -> (Vec (Map Keyword Any))])
(ann compress-lines [(Vec String) Keyword -> (Vec String)])

;; :none is the identity: the canonical text passes through verbatim
(law none-strategy-is-the-identity
  (forall [t String] (= t (m/compress {:text t :strategy :none}))))

;; compression never grows the doc — it only sheds redundancy
(law aggressive-never-grows-the-doc
  (forall [t String]
    (<= (count (m/compress {:text t :strategy :aggressive}))
        (count t))))

;; :aggressive sheds filler phrases — the law says what the code does
(law aggressive-sheds-filler-phrases
  (not (re-find #"(?i)it should be noted that"
                (m/compress {:text "It should be noted that faraday is a control plane."
                             :strategy :aggressive}))))

;; :aggressive drops duplicate adjacent lines
(law aggressive-drops-duplicate-adjacent-lines
  (= "dup\nnext"
     (m/compress {:text "dup\ndup\nnext" :strategy :aggressive})))

;; fenced code is never touched, even at :aggressive
(law fenced-code-is-preserved
  (= "```sh\n  keep   these   spaces\n```"
     (m/compress {:text "```sh\n  keep   these   spaces\n```"
                  :strategy :aggressive})))

;; :mild only strips trailing whitespace — inner runs and fillers stay
(law mild-strips-trailing-whitespace-only
  (= "a  b\n\nc"
     (m/compress {:text "a  b   \n\n\nc" :strategy :mild})))

;; the token estimate is chars/4 rounded up, floored at 1: it always covers
;; the text (4 * tokens >= chars) and never claims less than one token
(law token-estimate-covers-the-text
  (forall [t String]
    (and (<= (count t) (* 4 (m/estimate-tokens t)))
        (>= (m/estimate-tokens t) 1))))

;; and it hits the floor on empty text exactly
(law token-estimate-floors-at-one
  (= 1 (m/estimate-tokens "")))

;; chunking: blank text is no pages; a two-heading doc is exactly two pages,
;; each stamped with its own heading (boundaries fall on headings)
(law blank-text-chunks-to-nothing
  (= [] (m/chunk {:text "   " :max-tokens 600})))

(law two-headings-chunk-to-two-pages
  (= ["# A" "# B"] (mapv :heading (m/chunk {:text "# A\n\nalpha\n\n# B\n\nbeta"
                                            :max-tokens 600}))))

;; every chunked page carries an index, in order
(law pages-are-indexed-in-order
  (forall [t String]
    (= (range (count (m/chunk {:text t :max-tokens 600})))
       (mapv :index (m/chunk {:text t :max-tokens 600})))))
