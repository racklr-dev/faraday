;; faraday.harness.worker - run a turn off the driving thread. The TUI/main
;; thread submits work here and gets a promise back; the worker runs it on its
;; own thread so a wedged exec/VM call no longer pins the driver. Spans wrap the
;; whole turn so one trace covers it.
(ns faraday.harness.worker
  (:require [otel.trace :as trace]
            [otel.sdk :as sdk]))

(def tracer (sdk/tracer "faraday.harness"))

(defn submit!
  "Run f on a daemon thread; return a promise deref-able to f's result (or the
  thrown Throwable). `tracer`/`name`/`attrs` open one span for the whole run."
  [tracer name attrs f]
  (let [p (promise)]
    (doto (Thread.
            (fn []
              (trace/with-span [_sp tracer name attrs]
                (try (deliver p (f))
                     (catch Throwable e (deliver p e)))))
            "faraday-worker")
      (.setDaemon true) (.start))
    p))
