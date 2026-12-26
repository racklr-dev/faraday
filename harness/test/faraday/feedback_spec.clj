;; faraday.feedback-spec — writ spec named by spec/feedback*.feature; laws land here.
(ns faraday.feedback-spec
  (:require [writ.spec :refer [spec]]))
(spec faraday.feedback {:require :tested})
