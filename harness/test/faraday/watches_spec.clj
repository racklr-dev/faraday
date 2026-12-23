;; faraday.watches-spec — writ spec named by spec/watches*.feature; laws land here.
(ns faraday.watches-spec
  (:require [writ.spec :refer [spec]]))
(spec faraday.watches {:require :tested})
