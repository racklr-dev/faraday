;; faraday.agent.turn — the shared turn-loop interpreter.
;; agent/run! (blocking) and agent.yield/step! (parked) used to hand-roll the
;; same action interpretation (goal -> nudge -> done -> tool-call -> spawn ->
;; error) in two cond blocks. This namespace is the one loop skeleton: a pure
;; decision over (loop-state, action) that returns a transition map, which each
;; execution strategy then realizes with its own seams (blocking invoke vs
;; async park, checkpoint/hibernate vs live future). run-turn! (the model-chat
;; strategy) is the third consumer the refactor is moving toward.
(ns faraday.agent.turn
  "The shared turn-loop decision: one interpreter, three execution strategies.

  interpret takes the loop l and the action its step-fn returned, and decides
  the next transition as a map with :t one of:

    :nudge         a finalization gate nudged: re-enter with the reason entry
    :nudge-limit   nudges exhausted (stop with :nudge-limit)
    :done          the agent finished
    :tool-call     invoke one tool (or :max-turns when the budget is spent)
    :tool-calls    invoke a batch of tools (native multi-tool; chat seam)
    :repair        a reply that looked like a tool call but did not parse
    :fault         an empty or transport-failed model reply
    :spawn         fan out subagent children (or :spawn-invalid/:max-turns)
    :step-error    the step-fn threw
    :invalid       the action shape is not recognized

  :goal-met is decided by each strategy's pre-step preamble (goal-met? for the
  blocking/parked loops, the {:done {:goal-met true}} preamble for the chat),
  never here.

  It is pure: no I/O, no mutation, no strategy seams. The strategies realize
  the transition (blocking wait, async park + checkpoint, chat streaming).")

(defn nudge-entry [reason]
  {:role :user :content reason})

(defn goal-met?
  "The loop preamble both strategies share: the goal predicate, when given,
  stops the loop before the step-fn is called. Evaluates the predicate exactly
  once per step (a command goal may run a real command)."
  [l]
  (and (:goal-fn l) ((:goal-fn l) l)))

(defn step
  "Call the step-fn, turning a throw into an honest :step-error action."
  [f ctx]
  (try (f ctx) (catch Exception e {:step-error e})))

(defn interpret
  [l action]
  (cond
    (contains? action :nudge)
    (let [reason (or (get-in action [:nudge :reason]) "gate nudge")
          entry (nudge-entry reason)
          nudges (inc (or (:nudges l) 0))
          limited? (>= nudges (or (:max-nudges l) 8))]
      {:t (if limited? :nudge-limit :nudge)
       :entry entry
       :nudges nudges})

    (contains? action :done)
    {:t :done
     :entry {:role :assistant :content (:done action)}
     :done (:done action)}

    (contains? action :tool-call)
    (if (>= (:turns l) (:max-turns l))
      {:t :max-turns}
      {:t :tool-call
       :call (:tool-call action)
       :entry {:role :tool-call
               :name (get-in action [:tool-call :name])
               :args (get-in action [:tool-call :args])
               :display-as (get-in action [:tool-call :display-as])}})

    (contains? action :tool-calls)
    (let [calls (:tool-calls action)]
      (if (and (vector? calls) (seq calls)
               (every? #(and (map? %) (string? (:name %))) calls))
        (if (>= (:turns l) (:max-turns l))
          {:t :max-turns}
          {:t :tool-calls :calls calls})
        {:t :invalid :raw action}))

    (contains? action :repair)
    {:t :repair :raw (get-in action [:repair :raw])}

    (contains? action :fault)
    {:t :fault :fault (:fault action)}

    (contains? action :spawn)
    (let [children (:children (:spawn action))]
      (if (and (vector? children) (seq children)
               (every? #(and (map? %) (string? (:task %)) (seq (:task %))) children))
        (if (>= (:turns l) (:max-turns l))
          {:t :max-turns}
          {:t :spawn :children children})
        {:t :spawn-invalid :children children}))

    (contains? action :step-error)
    {:t :step-error :error (or (ex-message (:step-error action)) "step failed")}

    :else
    {:t :invalid :raw action}))
