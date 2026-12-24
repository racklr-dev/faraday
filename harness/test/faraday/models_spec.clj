;; faraday.harness.models — local-endpoint + model picking under writ.
(ns faraday.models-spec
  (:require [faraday.harness.models :as m]))

(ann local-host? [Any -> Any])
(ann pick-model [Any Any -> Any])

(spec faraday.harness.models {:require :tested}

  (law local-host-loopback
    (and (m/local-host? "http://127.0.0.1:8080/v1")
         (not (m/local-host? "https://api.openai.com/v1"))))

  (law pick-model-exact-wins
    (= "gpt-4o" (m/pick-model ["gpt-4o" "gpt-4o-mini"] "gpt-4o")))

  (law pick-model-prefix
    (= "gpt-4o-mini" (m/pick-model ["gpt-4o-mini" "llama"] "gpt-4o-mini-x")))

  (law pick-model-none
    (nil? (m/pick-model ["llama"] "zeppelin"))))
