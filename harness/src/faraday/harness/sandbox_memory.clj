(ns faraday.harness.sandbox-memory
  "The sandbox guest's memory, as the agent's tool. libkrun sets RAM inside
  boot! and has no resize, hotplug or balloon, so a new allocation means a new
  VM: setting the memory terminates the current guest and boots a new one, and
  the in-VM state goes with it. The bounds are the operator's (config's
  sandbox-memory-floor and sandbox.max_memory_mib) — the same ones the settings
  resolver enforces — so an agent asking for too much gets a refusal naming the
  knob rather than a smaller guest than it asked for. Kept out of tools and app:
  the chat's dispatch is a few lines and this is worth testing on its own."
  {:owner "allen-munsch" :license "EPL-2.0"}
  (:require [faraday.harness.config :as config]))

(def default-memory-mib
  "The guest RAM jolt-microvm boots when the operator named none. Not a faraday
  invention: it is the floor below the stack's own default, stated so the agent
  knows what it is standing on before it asks for more."
  512)

(defn describe
  "One line saying what the guest is running on today: the configured allocation,
  or the stack default when the operator named none. Pure, so the system prompt
  and the tool cannot disagree about it."
  [cfg]
  (str "sandbox guest memory: " (or (:memory-mib cfg) default-memory-mib) " MiB"
       (when (:memory-mib cfg) " (sandbox.memory_mib)")
       ". Boot-time: change it with sandbox_memory {:memory-mib N}, which"
       " re-boots the guest and loses its in-VM state."))

(defn set!
  "Re-boot the sandbox guest at (:memory-mib args) MiB, in the run_shell-shaped
  result the chat's tool loop expects. Omitting :memory-mib reports the current
  allocation instead of changing anything. A refusal — a number out of bounds, or
  a host that cannot boot it — comes back as :error with the reason; the guest is
  never silently left at the old size, and never falls back to host exec."
  [cfg factory args]
  (let [n (:memory-mib args)]
    (if (nil? n)
      {:status :ok :exit 0 :stdout (describe cfg) :stderr ""}
      (try
        (config/check-sandbox-memory cfg n)
        (let [r ((:reconfigure! factory) {:memory-mib n})]
          (if (:ok r)
            {:status :ok :exit 0
             :stdout (str "sandbox guest re-booted at " n " MiB (was "
                          (or (:memory-mib cfg) default-memory-mib)
                          "); in-VM state is gone.\n"
                          (describe (assoc cfg :memory-mib n)))
             :stderr ""}
            {:status :error :exit 1 :error (:error r)}))
        (catch Exception e
          {:status :error :exit 1 :error (ex-message e)})))))
