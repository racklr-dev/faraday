(ns faraday.harness.terminal
  "Terminal-protocol wiring for the TUI: desktop notifications at turn end and
  the tab title that tracks the agent's phase.
  A long agent turn is invisible unless the operator watches the screen; the
  terminal-protocol surface (glimmer-tui.terminal, carried by the fork pin) raises
  desktop notifications. faraday decides WHICH events earn one: the answer or the
  fault, never the play-by-play. The decision (notify-text/notify-title) is pure;
  the host IO is an injected seam (notify-event!'s notify-fn, defaulting to
  glimmer-tui.terminal/notify!, itself a no-op off a tty). Copy needs no gate
  here: capabilities carry :clipboard true on every family (OSC 52 is ignored
  where unsupported) and copy! is a no-op off a tty."
  {:owner "allen-munsch" :license "EPL-2.0"}
  (:require [clojure.string :as str]
            [glimmer-tui.terminal :as term]))

(def notify-body-limit
  "The completion body is clipped to this many chars: a desktop notification is
  a glance, not a transcript."
  200)

(defn notify-text
  "The notification body for a stream event, or nil to stay silent: a
  completion carries the answer's text (trimmed, clipped to notify-body-limit);
  an error names the fault. Chunks, tool calls and everything else never notify
  - a turn is one glance at the end, not a play-by-play. Pure."
  [event]
  (case (:kind event)
    "completion" (let [t (str/trim (str (:text event)))]
                   (when (seq t)
                     (subs t 0 (min notify-body-limit (count t)))))
    "error" (get-in event [:error :message])
    nil))

(defn notify-title
  "The notification title, distinguishing an answer from a fault so the
  operator can triage from the notification centre. Pure."
  [event]
  (case (:kind event)
    "completion" "faraday: answer ready"
    "error" "faraday: turn failed"
    "faraday"))

(defn notify-event!
  "Raise the desktop notification for a stream event when it earns one. The
  notify-fn seam (title body -> anything) defaults to glimmer-tui.terminal/
  notify!, which is a no-op when stdout is not a tty; tests inject a fake."
  ([event] (notify-event! event term/notify!))
  ([event notify-fn]
   (when-let [body (notify-text event)]
     (notify-fn (notify-title event) body))))

(defn set-tab-title!
  "Emit the terminal tab title when it differs from the title last emitted, and
  return the title to remember for the next call: the tab tracks the agent's
  phase (faraday.harness.status/terminal-title) without re-emitting the escape
  on every tick, the way dirge does. The set-fn seam defaults to
  glimmer-tui.terminal/set-title!, itself a no-op off a tty (headless and web
  never set it). The decision of WHICH title is pure: status/terminal-title."
  ([last title] (set-tab-title! last title term/set-title!))
  ([last title set-fn]
   (when (not= last title) (set-fn title))
   title))
