;; faraday.harness.config — provider/role resolution under writ.
(ns faraday.config-spec
  (:require [writ.spec :as writ]
            [faraday.harness.config :as cfg])
  (:import [java.io File]))

(ann resolve-provider [Any Any Any -> Any])

(defn- with-settings [f]
  (spit f "{\"providers\":{\"stub\":{\"provider-type\":\"openai-completions\",\"base-url\":\"http://x/v1\",\"api-key\":\"k\",\"model\":\"m\"}}}")
  f)

(spec faraday.harness.config {:require :tested}

  (law resolve-provider-uses-entry
    (let [f (with-settings (File/createTempFile "fs" ".json"))]
      (= "http://x/v1" (:base-url (cfg/resolve-provider {} :stub {:settings-file (str f)})))))

  (law resolve-provider-opts-win
    (let [f (with-settings (File/createTempFile "fs" ".json"))]
      (= "http://y/v1" (:base-url (cfg/resolve-provider {} :stub {:settings-file (str f) :base-url "http://y/v1"})))))

  (law resolve-provider-keeps-model
    (let [f (with-settings (File/createTempFile "fs" ".json"))]
      (= "m" (:model (cfg/resolve-provider {} :stub {:settings-file (str f)}))))))
