(ns faraday.harness.turn-guard
  "Guard-layer factory for a turn's tool-call gate.
   chat-app builds this over the classify seam instead of closing over the
   whole chat-session environment, so the layer can be lifted out of the
   component one group at a time."
  (:require [clojure.string :as str]
            [faraday.harness.guard :as guard]))

(defn make-turn-guard
  "Build the turn's :guard over an explicit context map.
   Keys: :classify (fn [text] -> {:dangerous :mutating} or nil).
   Returns {:guard (fn [tc entries] -> refusal string or nil)}."
  [{:keys [classify]}]
  {:guard
   ;; A refused tool call never reaches exec: the guard's verdict first, then
   ;; the classifier's flash scores. A dangerous call is blocked outright; a
   ;; mutating one needs a claimed task, so unclaimed work is refused rather
   ;; than run.
   (fn [tc entries]
     (or (when classify (guard/verdict tc entries))
         (when classify
           (let [name (str (:name tc))
                 text (cond
                        (contains? #{"run_shell" "shell" "exec"} name)
                        (str/join " " (map str (get-in tc [:args :argv])))
                        (re-matches #"run_[a-z0-9-]+" name)
                        (str (get-in tc [:args :code]))
                        :else nil)]
             (when text
               (when-let [p (classify text)]
                 (cond
                   (>= (:dangerous p) 0.5)
                   (str "Blocked (flash): dangerous — " (format "%.0f%%" (* 100 (:dangerous p))) ".")
                   (and (>= (:mutating p) 0.5) (not (guard/claimed? entries)))
                   (str "Requires a claimed task (flash: mutating — " (format "%.0f%%" (* 100 (:mutating p))) ").")
                   :else nil)))))))})
