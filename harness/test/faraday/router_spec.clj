;; faraday.router-spec — writ spec named by spec/router*.feature; laws land here.
(ns faraday.router-spec
  (:require [writ.spec :refer [spec]]))
(spec faraday.router {:require :tested})
