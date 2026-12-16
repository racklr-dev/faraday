;; faraday.calculus.mdmin test: the pure text half of context projection.
;; compress sheds whitespace/filler/dupes without touching fenced code;
;; chunk splits on ATX headings into token-bounded pages. Hermetic: pure
;; fns, no stores. Run: cd calculus && jolt run test/faraday/calculus/mdmin_test.clj
(ns faraday.calculus.mdmin-test
  (:require [faraday.calculus.mdmin :as m]
            [clojure.string :as str]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(defn check-true [label got] (check label true (boolean got)))

;; -- estimate-tokens ----------------------------------------------------------
(check "estimate-tokens is chars/4 rounded up" 2 (m/estimate-tokens "abcdefg"))
(check "estimate-tokens floors at 1" 1 (m/estimate-tokens ""))

;; -- compress ------------------------------------------------------------------
(check ":none passes text through verbatim"
       "a  b   \n\n\nc"
       (m/compress {:text "a  b   \n\n\nc" :strategy :none}))

(check-true ":aggressive sheds filler phrases"
            (not (re-find #"(?i)it should be noted that"
                          (m/compress {:text "It should be noted that faraday is a control plane."
                                       :strategy :aggressive}))))

(check ":aggressive drops duplicate adjacent lines"
       "dup\nnext"
       (m/compress {:text "dup\ndup\nnext" :strategy :aggressive}))

(check ":mild strips trailing whitespace, keeps inner runs"
       "a  b\n\nc"
       (m/compress {:text "a  b   \n\n\nc" :strategy :mild}))

(check "fenced code is never touched"
       "```sh\n  keep   these   spaces\n```"
       (m/compress {:text "```sh\n  keep   these   spaces\n```" :strategy :aggressive}))

(check-true "compress is deterministic"
            (= (m/compress {:text "# A\n\nx  y\n\n# B\n\nz" :strategy :aggressive})
               (m/compress {:text "# A\n\nx  y\n\n# B\n\nz" :strategy :aggressive})))

;; -- chunk ---------------------------------------------------------------------
(let [pages (m/chunk {:text "# A\n\nalpha text\n\n# B\n\nbeta text" :max-tokens 600})]
  (check "chunk splits on headings" 2 (count pages))
  (check "page 0 carries heading A" "# A" (:heading (nth pages 0)))
  (check "page 1 carries heading B" "# B" (:heading (nth pages 1)))
  (check "pages are index-stamped" [0 1] (mapv :index pages)))

(check "blank text chunks to []" [] (m/chunk {:text "   "}))

(let [big (str/join "\n\n" (repeat 30 "paragraph of some length here"))
      pages (m/chunk {:text (str "# T\n\n" big) :max-tokens 10})]
  (check-true "an oversized section splits into several pages" (> (count pages) 1))
  (check-true "every overflow page keeps the section heading"
              (every? #(= "# T" (:heading %)) pages)))

(println "mdmin_test: all green")
