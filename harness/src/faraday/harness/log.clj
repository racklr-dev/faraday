;; faraday.harness.log - pin a no-op clojure.tools.logging factory so loading
;; otel (which pulls tools.logging) doesn't die on "Valid logging implementation
;; could not be found" in a jolt image with no slf4j/jul backend. Require this
;; BEFORE otel.sdk.
(ns faraday.harness.log
  (:require [clojure.tools.logging :as log]
            [clojure.tools.logging.impl :as impl]))

(def ^:private noop-factory
  (reify impl/LoggerFactory
    (impl/name [_] "faraday/noop")
    (impl/get-logger [_ _ns]
      (reify impl/Logger
        (impl/enabled? [_ _level] false)
        (impl/write! [_ _level _throwable _msg] nil)))))

(alter-var-root #'log/*logger-factory* (constantly noop-factory))
