;; faraday.observability-spec — writ spec named by spec/observability*.feature; laws land here.
(ns faraday.observability-spec
  (:require [writ.spec :refer [spec]]))
(spec faraday.observability {:require :tested})
