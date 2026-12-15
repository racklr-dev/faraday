;; .skills/pdf.clj — read PDF files: extract their text so the agent can read,
;; search, and summarize them. PDFs are binary; nothing in the base toolchain
;; reads them directly, so this skill shells out to whatever extractor is
;; present, trying backends in order of fidelity:
;;   1. pdftotext   (poppler)  — best text + layout, handles most PDFs
;;   2. python3 pymupdf/fitz   — high fidelity, handles images/OCR-less scans
;;   3. python3 pypdf / PyPDF2 — pure-python fallback, text-only PDFs
;;   4. strings(1)             — last resort: crude but never missing
;; The first backend that produces non-empty text wins.
(ns pdf-skill
  (:require [clojure.java.shell :as sh]
            [clojure.string :as str]))

(defn- run
  "Run a shell command; return {:exit :stdout :stderr}."
  [& cmd]
  (let [{:keys [exit out err]} (apply sh/sh cmd)]
    {:exit exit :stdout out :stderr err}))

(defn- non-empty? [s] (and (string? s) (seq (str/trim s))))

(defn- pdftotext [path]
  (run "pdftotext" "-layout" "-enc" "UTF-8" path "-"))

(defn- python-backend [path]
  (let [script (str
                "import sys\n"
                "p=sys.argv[1]\n"
                "try:\n"
                " import fitz\n"
                " d=fitz.open(p)\n"
                " print('\\n'.join(pg.get_text() for pg in d))\n"
                " sys.exit(0)\n"
                "except ImportError:\n pass\n"
                "try:\n"
                " import pymupdf\n"
                " d=pymupdf.open(p)\n"
                " print('\\n'.join(pg.get_text() for pg in d))\n"
                " sys.exit(0)\n"
                "except ImportError:\n pass\n"
                "try:\n"
                " import pypdf\n"
                " r=pypdf.PdfReader(p)\n"
                " print('\\n'.join((pg.extract_text() or '') for pg in r.pages))\n"
                " sys.exit(0)\n"
                "except ImportError:\n pass\n"
                "try:\n"
                " import PyPDF2\n"
                " r=PyPDF2.PdfReader(p)\n"
                " print('\\n'.join((pg.extract_text() or '') for pg in r.pages))\n"
                " sys.exit(0)\n"
                "except ImportError:\n pass\n"
                "sys.stderr.write('no python pdf library available\\n')\n"
                "sys.exit(3)\n")]
    (run "python3" "-c" script path)))

(defn- strings-fallback [path]
  (run "strings" path))

(defn extract-text
  "Extract the text of a PDF at `path`. Tries backends in order and returns the
  first non-empty result. Returns {:status :ok :text .. :backend ..} or
  {:status :error :message ..}."
  [path]
  (let [f (java.io.File. path)]
    (cond
      (not (.exists f)) {:status :error :message (str "no such file: " path)}
      (not (.canRead f)) {:status :error :message (str "cannot read: " path)}
      :else
      (let [backends [["pdftotext" pdftotext]
                      ["python" python-backend]
                      ["strings" strings-fallback]]
            attempts (doall
                      (keep (fn [[name ffn]]
                              (let [r (try (ffn path)
                                           (catch Exception e
                                             {:exit -1 :stdout "" :stderr (ex-message e)}))]
                                (when (non-empty? (:stdout r))
                                  {:backend name :text (:stdout r)})))
                            backends))]
        (if (seq attempts)
          (let [best (first attempts)]
            {:status :ok
             :text (:text best)
             :backend (:backend best)
             :chars (count (:text best))})
          {:status :error
           :message "all PDF extraction backends produced no text"
           :attempts attempts})))))

(faraday.harness.skill/defskill
 {:name "pdf"
  :guidance "use read_pdf to read the text of a PDF file; use pdf_info for metadata. PDFs are binary — never cat them; call read_pdf first."
  :tools [{:name "read_pdf"
           :desc "extract the text content of a PDF file (tries pdftotext, pymupdf/fitz, pypdf, then strings)"
           :args "{:path \"doc.pdf\" :max-chars 20000}"
           :parameters {:type "object"
                        :properties {:path {:type "string" :description "path to the PDF"}
                                     :max-chars {:type "integer" :description "truncate output to this many chars (0 = no limit)"}}
                        :required [:path]}
           :exec (fn [{:keys [path max-chars]}]
                   (let [r (extract-text path)]
                     (if (= :ok (:status r))
                       (let [t (:text r)
                             t (if (and max-chars (pos? max-chars) (> (count t) max-chars))
                                 (str (subs t 0 max-chars) "\n... [truncated]")
                                 t)]
                         {:status :ok
                          :stdout t
                          :stderr (str "[backend: " (:backend r) ", " (:chars r) " chars]")})
                       {:status :error
                        :stdout ""
                        :stderr (:message r)})))}
          {:name "pdf_info"
           :desc "report backend and char count for a PDF (best-effort)"
           :args "{:path \"doc.pdf\"}"
           :parameters {:type "object"
                        :properties {:path {:type "string"}}
                        :required [:path]}
           :exec (fn [{:keys [path]}]
                   (let [r (extract-text path)]
                     (if (= :ok (:status r))
                       {:status :ok
                        :stdout (str "backend=" (:backend r) " chars=" (:chars r))
                        :stderr ""}
                       {:status :error
                        :stdout ""
                        :stderr (:message r)})))}]})