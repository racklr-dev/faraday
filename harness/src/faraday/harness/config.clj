;; faraday.harness.config — the settings.json surface for the faraday harness.
;; One resolver for the whole harness, shaped like dirge's config.json (and thus
;; like .claude/settings.json / .gemini/settings.json):
;;
;;   providers   — alias -> {provider-type, base-url, api-key|api-key-env,
;;                            model, reasoning, temperature}; api-key (and the
;;                            value of api-key-env) may start with '!' to run a
;;                            token helper, e.g. "!op read op://private/deepseek"
;;   roles       — policy position -> {provider alias, model, reasoning,
;;                            temperature, agent, system}   (dirge's *_provider
;;                            keys, one map instead of seven)
;;   agents      — name -> {prompt|system, provider, model, reasoning,
;;                            temperature, allow-tools, deny-tools, description}
;;   escalation  — {max-repairs, max-escalations, breaker-threshold,
;;                  ladder [repair escalate orchestrator]}
;;   proposer    — {provider, model, base-url} for the self-improvement proposer
;;   chat        — {provider, model, system, wrap} for the chat TUI
;;
;; Resolution precedence (highest first): opts (CLI flags / test seam) > env >
;; project .faraday/settings.json > ~/.faraday/settings.json > ~/.nodecode/
;; auth.json > built-in defaults. File locations are overridable via opts and
;; the FARADAY_SETTINGS / FARADAY_NODECODE_AUTH env vars, so tests stay
;; hermetic.
(ns faraday.harness.config
  (:require [clojure.data.json :as json]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [faraday.harness.models :as models]))

(defn env [k] (not-empty (System/getenv k)))

;; -- file locations ----------------------------------------------------------

(defn settings-file
  "FARADAY_SETTINGS env, else ~/.faraday/settings.json."
  []
  (or (env "FARADAY_SETTINGS")
      (str (System/getProperty "user.home") "/.faraday/settings.json")))

(defn nodecode-auth-file
  "FARADAY_NODECODE_AUTH env, else ~/.nodecode/auth.json."
  []
  (or (env "FARADAY_NODECODE_AUTH")
      (str (System/getProperty "user.home") "/.nodecode/auth.json")))

(defn project-settings-file
  "The per-project settings file: <root>/.faraday/settings.json (git-ignored,
  like the harness.db). Higher precedence than the user-level file."
  [root]
  (str root "/.faraday/settings.json"))

(defn project-root
  "The project root from opts: :project-root (config/CLI seam) or :proj-root
  (chat/TUI seam)."
  [opts]
  (or (:project-root opts) (:proj-root opts)))

(defn- json-key
  "Read a JSON key string as a keyword, normalizing underscores to hyphens so
  settings.json can use dirge/OpenAI spellings (base_url, api_key,
  provider_type, max_repairs) and merge cleanly with the hyphenated defaults."
  [k]
  (keyword (str/replace (name k) "_" "-")))

(defn read-json-map
  "Read a JSON file into a keyword-keyed map (keys normalized to hyphens); nil
  when path is nil, missing, or unreadable. Never throws."
  [path]
  (when (and path (string? path))
    (try
      (let [f (java.io.File. path)]
        (when (and (.isFile f) (.canRead f))
          (json/read-str (slurp f) :key-fn json-key)))
      (catch Exception _ nil))))

;; -- merged raw config --------------------------------------------------------

(def builtin-defaults
  {:providers
   {:deepseek {:provider-type "openai-completions"
               :base-url "https://api.deepseek.com/v1"
               :model "deepseek-flash"
               :api-key-env "DEEPSEEK_API_KEY"
               :context-tokens 1048576}
    :deepseek-pro {:provider-type "openai-completions"
                   :base-url "https://api.deepseek.com/v1"
                   :model "deepseek-v4-pro"
                   :api-key-env "DEEPSEEK_API_KEY"
                   :context-tokens 1048576}
    :openai {:provider-type "openai-completions"
            :base-url "https://api.openai.com/v1"
            :model "gpt-5"
            :api-key-env "OPENAI_API_KEY"
            :context-tokens 128000}
    :anthropic {:provider-type "anthropic"
               :base-url "https://api.anthropic.com/v1"
               :model "claude-sonnet-5"
               :api-key-env "ANTHROPIC_API_KEY"
               :context-tokens 200000}
    :qwen {:provider-type "openai-completions"
           :base-url "https://dashscope-intl.aliyuncs.com/compatible-mode/v1"
           :model "qwen-plus"
           :api-key-env "DASHSCOPE_API_KEY"
           :context-tokens 1000000}
    :local {:provider-type "openai-completions"
            :base-url "http://localhost:8000/v1"
            ;; no model: chat discovers the first id the running server
            ;; (vllm/llama.cpp/strata on ROCm) serves from /models; no key
            ;; env — local servers run keyless
            :context-tokens 32768}}
   :roles
   ;; No provider of faraday's own here: a role that names none adopts the
   ;; operator's configuration (resolve-role). The deep rungs keep their
   ;; reasoning rung, so an operator with one key still gets a deep answer on
   ;; the rungs that escalate.
   {:default {}
    :repair {}
    :escalate {:reasoning "high"}
    :orchestrator {:reasoning "max"}
    :critic {}
    :review {}
    :summarizer {}
    :subagent {}
    :approval {}}
   :agents {}
   :escalation {:max-repairs 2
                :max-escalations 1
                :breaker-threshold 3
                :ladder [:repair :escalate]}
   :proposer {}
   :chat {}})

(defn- deep-merge
  "Merge maps recursively; later wins. nil on either side defers to the other
  side, so an absent settings layer never clobbers the layer under it. Vectors
  and non-maps replace wholesale."
  [a b]
  (cond
    (nil? a) b
    (nil? b) a
    (and (map? a) (map? b)) (merge-with deep-merge a b)
    :else b))

(defn load-config
  "Read and merge the raw config: builtin defaults < user settings < project
  settings. opts may carry :settings-file, :project-root (or :proj-root),
  :project-settings-file and :auth-file to override the locations (tests use
  these to stay hermetic)."
  [opts]
  (let [user (read-json-map (or (:settings-file opts) (settings-file)))
        proj (read-json-map (or (:project-settings-file opts)
                                (when-let [root (project-root opts)]
                                  (project-settings-file root))))
        extra (select-keys opts [:providers :roles :agents :escalation
                                 :proposer :chat])]
    (reduce deep-merge builtin-defaults [user proj extra])))

;; -- api-key resolution (never prints the key) --------------------------------

(defn- key-from-files
  "Deepseek-shaped key in the faraday settings or nodecode auth file."
  [settings auth alias]
  (or (get-in settings [:api-keys alias :key])
      (get-in auth [:api-keys alias :key])))

(def ^:private token-helper-key
  "Run a token-helper command (the part after a leading '!') and return its
  first non-blank stdout line as the key. Memoized: each helper command runs
  once per process. Throws (uncached) on non-zero exit or empty output, so a
  broken helper surfaces loudly instead of being sent as a literal key."
  (memoize
   (fn [cmd]
     (let [r (shell/sh "sh" "-c" cmd)]
       (when-not (zero? (:exit r))
         (throw (ex-info "token helper failed"
                         {:cmd cmd :exit (:exit r) :out (str/trim (:out r))})))
       (let [out (first (remove str/blank? (str/split-lines (str (:out r)))))]
         (when-not (seq out)
           (throw (ex-info "token helper produced no key" {:cmd cmd})))
         (str/trim out))))))

(defn- resolve-key-value
  "Resolve a candidate key string: a value starting with '!' is a token-helper
  command whose stdout is the key; anything else passes through unchanged.
  nil stays nil."
  [s]
  (when s
    (let [s (str/trim s)]
      (if (str/starts-with? s "!")
        (token-helper-key (str/trim (subs s 1)))
        s))))

(declare provider-key)

(defn provider-key-for-url
  "The key a base-url's provider block declares: the alias whose entry names
  that base-url, resolved through the same precedence as resolve-provider
  (inline :api-key, then its :api-key-env, then the settings/auth key). nil
  when no block names the url — a keyless server needs no key. This is what
  lets `faraday models -u <url>` enumerate a keyed endpoint such as a tailnet
  service instead of answering 401."
  ([base-url] (provider-key-for-url (read-json-map (settings-file))
                                    (read-json-map (nodecode-auth-file))
                                    base-url))
  ([settings auth base-url]
   (let [want (str base-url)
         alias (some (fn [[a e]]
                       (when (= want (str (or (:base-url e) (:base_url e))))
                         a))
                     (:providers settings))]
     (when alias
       (provider-key alias (get-in settings [:providers alias]) settings auth nil)))))

(defn- provider-key
  "Resolve an api key for a provider alias, from that provider alone. opts
  :api-key wins; then FARADAY_LLM_API_KEY/KEY, the operator's own override; then
  the provider's inline :api-key; then its declared :api-key-env; then its key
  under its own alias in the settings/auth files. An explicit inline key beats
  the ambient env var, so a provider that names its own key is hermetic. No
  provider borrows another's credential and faraday ships no default one: a
  provider the operator has not given a key resolves to nil, and the caller says
  so by name."
  [alias entry settings auth opts]
  (resolve-key-value
   (or (:api-key opts)
       (env "FARADAY_LLM_API_KEY")
       (env "FARADAY_LLM_KEY")
       (:api-key entry)
       (when-let [k (:api-key-env entry)] (env (name k)))
       (key-from-files settings auth alias))))

(defn- named-provider
  "The provider alias a config section names, as a keyword, or nil. faraday
  ships no default provider: a section that names none is the operator's gap to
  fill, named here, rather than a silent fall back to deepseek."
  [section]
  (when-let [p (:provider section)]
    (if (keyword? p) p (keyword p))))

(def thinker-roles
  "The deep rungs of the ladder: they take a thinker when the operator
  configured one, and the same model reasoning deeper when they did not — one
  vendor and one key still buys a deep answer where it matters."
  #{:escalate :orchestrator})

(defn- configured-provider
  "The provider a lane adopts when it names none: the operator's own
  configuration, in the order they would expect — the :default role (what this
  setup runs on), then the chat section (what they type into). faraday picks no
  vendor of its own."
  [config]
  (or (named-provider (get-in config [:roles :default]))
      (named-provider (:chat config))))

;; -- providers ----------------------------------------------------------------

(defn resolve-provider
  "Resolve one provider alias into a callable config:
  {:provider alias :base-url :api-key :model :reasoning :temperature
   :provider-type}. opts :base-url/:api-key/:model win; the provider entry in
  the alias's own entry in the merged config fills the rest. Nothing is
  borrowed from another provider: an alias with no base-url anywhere is an
  error naming the alias. A local endpoint (loopback base-url or the :local
  alias) keeps a nil model so chat discovers what the running server serves
  (llm/ensure-model) instead of assuming a cloud model."
  [config alias opts]
  (let [alias (if (keyword? alias) alias (keyword alias))
        settings (read-json-map (or (:settings-file opts) (settings-file)))
        auth (read-json-map (or (:auth-file opts) (nodecode-auth-file)))
        entry (or (get-in config [:providers alias]) {})
        base-url (or (:base-url opts)
                     (env "FARADAY_LLM_BASE_URL")
                     (:base-url entry) (:base_url entry))
        local? (models/local-endpoint? {:provider alias :base-url base-url})
        model (or (:model opts)
                  (env "FARADAY_LLM_MODEL")
                  (:model entry))]
    (when (and (nil? base-url) (not local?))
      (throw (ex-info (str "provider " (name alias) " has no base-url — set"
                           " providers." (name alias) ".base_url in"
                           " ~/.faraday/settings.json, or pass --base-url")
                      {:provider alias})))
    {:provider alias
     :provider-type (or (:provider-type entry) "openai-completions")
     :base-url base-url
     :api-key (provider-key alias entry settings auth opts)
     :model model
     :reasoning (:reasoning entry)
     :temperature (:temperature entry)
     :context-tokens (or (:context-tokens opts)
                         (:context-tokens entry)
                         1048576)
     :context-tokens-operator-p (boolean (:context-tokens opts))}))

;; -- roles ---------------------------------------------------------------------

(def known-roles
  "The policy positions a role entry may occupy. Anything else is still
  accepted (custom roles are allowed), but these are the ones faraday itself
  routes."
  #{:default :repair :escalate :orchestrator :critic :review :summarizer
    :subagent :approval})

(declare resolve-agent)

(defn resolve-role
  "Resolve a policy position into a callable config, like resolve-provider but
  with the role's own :model/:reasoning/:temperature/:agent/:system overlaid
  on its provider. A role may name an :agent, whose prompt becomes the role's
  :system and whose model/reasoning/temperature fill anything the role leaves
  unset. A role that names no provider adopts the operator's configuration — a
  :thinker role for the deep rungs, then the :default role, then the chat
  section — and resolves no provider at all when nothing is configured, rather
  than picking a vendor of faraday's own. Unknown role falls back to the
  :default role."
  [config role opts]
  (let [role (if (keyword? role) role (keyword role))
        entry (or (get-in config [:roles role]) {})
        agent (when-let [a (:agent entry)] (resolve-agent config a opts))
        provider-alias (or (named-provider entry)
                           (named-provider agent)
                           (when (contains? thinker-roles role)
                             (named-provider (get-in config [:roles :thinker])))
                           (configured-provider config))
        p (when provider-alias (resolve-provider config provider-alias opts))]
    (merge p
           {:role role
            :model (or (:model entry) (:model agent) (:model p))
            :reasoning (or (:reasoning entry) (:reasoning agent) (:reasoning p))
            :temperature (or (:temperature entry) (:temperature agent) (:temperature p))}
           (when (or (:system entry) (:prompt agent))
             {:system (or (:system entry) (:prompt agent))}))))

;; -- agents ---------------------------------------------------------------------

(defn resolve-agent
  "Resolve a named agent profile: {:name :prompt :provider :base-url :api-key
  :model :reasoning :temperature :allow-tools :deny-tools :description}.
  The profile's :provider is resolved the same way a role's is; :prompt and
  :system are synonyms (a system prompt body)."
  [config name opts]
  (let [name (if (keyword? name) name (keyword name))
        entry (or (get-in config [:agents name]) {})
        provider-alias (or (named-provider entry) (configured-provider config))
        p (when provider-alias (resolve-provider config provider-alias opts))]
    (merge p
           {:name name
            :model (or (:model entry) (:model p))
            :reasoning (or (:reasoning entry) (:reasoning p))
            :temperature (or (:temperature entry) (:temperature p))
            :description (:description entry)}
           (when-let [pr (or (:prompt entry) (:system entry))]
             {:prompt pr})
           (when (:allow-tools entry) {:allow-tools (mapv str (:allow-tools entry))})
           (when (:deny-tools entry) {:deny-tools (mapv str (:deny-tools entry))}))))

;; -- escalation ------------------------------------------------------------------

(defn resolve-escalation
  "{:max-repairs :max-escalations :breaker-threshold :ladder [...]}. The
  ladder is a vector of policy positions tried in order after :default fails;
  :orchestrator is the final rung (a deep thinker) and is included only when a
  role or agent of that name is configured."
  [config]
  (let [e (:escalation config)
        ladder (or (:ladder e) (:ladder (:escalation builtin-defaults)))
        ladder (mapv #(if (keyword? %) % (keyword %)) ladder)]
    {:max-repairs (or (:max-repairs e) 2)
     :max-escalations (or (:max-escalations e) 1)
     :breaker-threshold (or (:breaker-threshold e) 3)
     :ladder ladder}))

(defn rescue-role
  "The deeper-thinker policy position for a rescue loop: the LAST rung of the
  :escalation ladder that names a role or agent this setup configures (custom or
  builtin), or nil when no rung is configured - the rescue then guides the same
  model with a corrective brief instead of escalating. The ladder is read
  entirely from configuration; no provider is hardcoded here."
  [config]
  (let [ladder (:ladder (resolve-escalation config))
        roles (get config :roles {})
        agents (get config :agents {})
        rung (fn [r] (or (get roles r) (get agents r)))]
    (last (remove nil? (map (fn [r] (when (rung r) r)) ladder)))))

;; -- proposer / chat ------------------------------------------------------------

(def sandbox-memory-floor
  "The smallest guest RAM faraday will boot: below it the guest cannot run a
  package manager, let alone a compiler."
  256)

(def sandbox-memory-ceiling
  "The largest guest RAM faraday will boot when the operator names no ceiling.
  A bigger ask is the operator's to make explicitly (sandbox.max_memory_mib),
  not something a running agent can talk its way into."
  8192)

(defn- bounded-int
  "An integer setting from the operator's config, or an error naming the setting
  and its bounds. nil stays nil (the layer below keeps its own default). A
  non-integer, or a value outside [floor ceiling], is refused by name: silently
  clamping would let the agent believe it asked for one thing and boot another."
  [setting value floor ceiling]
  (cond
    (nil? value) nil
    (not (integer? value))
    (throw (ex-info (str setting " must be a whole number, got " (pr-str value))
                    {:setting setting :value value}))
    (< value floor)
    (throw (ex-info (str setting " is " value ", below the " floor " floor: the"
                         " guest cannot run a package manager or a compiler that"
                         " small")
                    {:setting setting :value value :floor floor}))
    (> value ceiling)
    (throw (ex-info (str setting " is " value ", over the " ceiling " ceiling:"
                         " raise sandbox.max_memory_mib if the host really has"
                         " the memory")
                    {:setting setting :value value :ceiling ceiling}))
    :else value))

(defn sandbox-memory-ceiling-for
  "The ceiling a guest-memory ask is judged against: the operator's
  sandbox.max_memory_mib, else sandbox-memory-ceiling."
  [config]
  (or (:max-memory-mib (:sandbox config)) sandbox-memory-ceiling))

(defn check-sandbox-memory
  "Validate a guest-memory ask (MiB) against the operator's bounds, or throw
  naming the setting and the knob to raise. The settings resolver and the
  sandbox_memory tool both go through here, so an agent asking for too much gets
  the refusal the operator would, not a clamped number and a smaller guest."
  [config value]
  (bounded-int "sandbox.memory_mib" value sandbox-memory-floor
               (sandbox-memory-ceiling-for config)))

(defn resolve-sandbox
  "Resolve the sandbox extension surface: {:apk-packages [...] :nix-flake s
  :memory-mib n :cpus n :egress ..}. Reads the merged config's :sandbox object
  (json-key normalized) plus the operator's flat spellings sandbox_apk_packages /
  sandbox_nix_flake. :memory-mib and :cpus are the guest's libkrun allocation:
  both are BOOT-TIME settings (libkrun sets RAM inside boot! and has no resize,
  hotplug or balloon), so they land in the pool's boot opts and changing one
  means re-booting the VM. An out-of-range value is refused by name, never
  clamped."
  [config]
  (let [s (:sandbox config)
        e (:egress s)]
    {:apk-packages (mapv str (or (:apk-packages s) (:sandbox-apk-packages config) []))
     :nix-flake (or (:nix-flake s) (:sandbox-nix-flake config))
     :memory-mib (check-sandbox-memory config (:memory-mib s))
     :cpus (bounded-int "sandbox.cpus" (:cpus s) 1 64)
     :egress (when (or (:allowed-domains e) (:allowed-ports e) (:allowed-cidrs e))
               (cond-> {}
                 (:allowed-domains e) (assoc :allow-domains (mapv str (:allowed-domains e)))
                 (:allowed-ports e)   (assoc :allow-ports (mapv long (:allowed-ports e)))
                 (:allowed-cidrs e)   (assoc :allow-cidrs (mapv str (:allowed-cidrs e)))
                 (:upstream e)        (assoc :upstream (:upstream e))))}))

(defn resolve-proposer
  "Resolve the model-proposer's LLM config: {:base-url :api-key :model ...}.
  Backward compatible with the old ~/.faraday/settings.json llm.* shape: the
  new proposer.{provider,model,base-url} section wins, then llm.*. A proposer
  that names no provider adopts the operator's configured one — the :default
  role, then the chat section."
  [config opts]
  (let [settings (read-json-map (or (:settings-file opts) (settings-file)))
        llm (or (:llm settings) {})
        entry (or (:proposer config) {})
        alias (or (named-provider entry) (configured-provider config))
        p (when alias (resolve-provider config alias opts))
        llm-key (or (:api_key llm) (:api-key llm))]
    {:base-url (or (:base-url opts)
                   (env "FARADAY_LLM_BASE_URL")
                   (:base-url entry) (:base_url entry)
                   (:base_url llm) (:base-url llm)
                   (:base-url p))
     :api-key (resolve-key-value
               (or (:api-key opts)
                   (env "FARADAY_LLM_API_KEY")
                   (env "FARADAY_LLM_KEY")
                   (:api-key entry)
                   (:api-key p)
                   llm-key))
     :model (or (:model opts)
                (env "FARADAY_LLM_MODEL")
                (:model entry)
                (:model llm)
                (:model p))}))

(defn- normalize-context
  "A context value is a string or a sequential collection of strings; return a
  vector of non-blank strings, or nil when empty. The chat injects these into
  its system prompt as operator-provided context — the nodecode/dirge/samizdat
  model: an editable standing context that rides every request."
  [v]
  (let [vs (cond
             (string? v) [v]
             (sequential? v) (vec v)
             :else nil)]
    (not-empty
     (vec (remove (fn [s] (or (nil? s) (str/blank? (str s)))) vs)))))

(defn resolve-chat
  "Resolve the chat TUI's defaults: {:base-url :api-key :model :system :wrap
  :context}. Backward compatible with the old llm.* shape:
  chat.{provider,model,system,wrap,context} wins, then llm.*. A chat section
  that names no provider adopts the :default role's; with nothing configured
  anywhere, the chat entry says so by name before it sends anything."
  [config opts]
  (let [settings (read-json-map (or (:settings-file opts) (settings-file)))
        llm (or (:llm settings) {})
        entry (or (:chat config) {})
        alias (or (named-provider entry) (configured-provider config))
        p (when alias (resolve-provider config alias opts))]
    {:provider alias
     :base-url (or (:base-url opts)
                   (env "FARADAY_LLM_BASE_URL")
                   (:base-url entry) (:base_url entry)
                   (:base_url llm) (:base-url llm)
                   (:base-url p))
     :api-key (resolve-key-value
               (or (:api-key opts)
                   (env "FARADAY_LLM_API_KEY")
                   (env "FARADAY_LLM_KEY")
                   (:api-key entry)
                   (:api-key p)
                   (or (:api_key llm) (:api-key llm))))
     :model (or (:model opts)
                (env "FARADAY_LLM_MODEL")
                (:model entry)
                (:model llm)
                (:model p))
     :system (or (:system entry))
     :reasoning (or (:reasoning entry))
     :context (normalize-context (or (:context opts) (:context entry) (:context config)))
     :context-tokens (or (:context-tokens opts) (:context-tokens p))
     :context-tokens-operator-p (boolean (:context-tokens opts))
     :wrap (or (:wrap opts) (:wrap entry))}))

;; -- volume mounts (compose-style) --------------------------------------------

(defn expand-home
  "~/x -> the operator's home/x; other paths pass through."
  [p]
  (let [p (str p)]
    (if (or (= "~" p) (str/starts-with? p "~/"))
      (str (System/getProperty "user.home") (subs p 1))
      p)))

(defn parse-mount
  "Parse a compose-style mount string \"host:guest[:mode]\" into
  {:host :guest :readonly?}. mode defaults to ro (read-only); :rw opts into
  writes. Returns nil when host or guest is blank."
  [s]
  (let [[h g mode] (str/split (str s) #":" -1)]
    (when (and (seq h) (seq g))
      {:host (expand-home h)
       :guest g
       :readonly? (not= "rw" (or mode "ro"))})))

(defn resolve-mounts
  "The global volume mounts from config :mounts (a vector of compose-style
  \"host:guest[:ro|rw]\" strings, defaulting to ro). Returns
  [{:host :guest :readonly?} ..]; unparsable entries are dropped."
  [config]
  (keep parse-mount (:mounts config)))

;; -- context projection settings (faraday.agent.projection) ----------------------

(defn projection-config
  "The context-projection settings: :projection :none|:paginate picks the
  strategy (default :none — the ledger transcript rides verbatim); :batch
  (1..3, default 1) is read_page's default batch size; :strategy
  (:mild|:aggressive, default :aggressive) and :max-tokens (default 600) tune
  the mdmin pass. :none bypasses projection entirely; the ledger is untouched
  either way — projection is a read-only, recomputable view."
  [config]
  {:mode (or (when-let [m (:projection config)]
               (keyword (name m)))
             :none)
   :batch (max 1 (min 3 (long (or (:batch config) 1))))
   :strategy (keyword (name (or (:strategy config) :aggressive)))
   :max-tokens (long (or (:max-tokens config) 600))})

;; -- model-step opts (the bridge to faraday.agent.model) -------------------------

(defn model-step-opts
  "Turn the merged config into faraday.agent.model/model-agent opts.

  provider-builder is (fn [resolved-provider] -> (fn [request] -> response)),
  e.g. faraday.harness.llm/provider. The returned map carries :providers
  {alias provider-fn}, :role-config {position alias-or-map}, :escalation-ladder
  [{:role pos :attempts n}], and the three breaker knobs. The ladder ends at
  :orchestrator only when that role/agent is configured — the deep-thinker
  rung the loop escalates to before it circuit-breaks.

  :reasoning/:model/:temperature overrides travel with the role, not the
  ladder: when a role entry is a map, the ladder resolves it to a request the
  provider-builder can see (see resolve-role)."
  [config opts provider-builder]
  (let [esc (resolve-escalation config)
        roles (:roles config)
        role-config (into {}
                          (map (fn [[pos entry]]
                                 [pos (if (map? entry)
                                        (resolve-role config pos opts)
                                        entry)])
                               roles))
        ladder (mapv (fn [pos]
                       {:role pos
                        :attempts (case pos
                                    :repair (:max-repairs esc)
                                    :escalate (:max-escalations esc)
                                    1)})
                     (filter #(contains? role-config %) (:ladder esc)))
        aliases (set (keep (comp :provider second) role-config))]
    {:providers (into {}
                      (for [alias aliases]
                        [alias (provider-builder (resolve-provider config alias opts))]))
     :role-config role-config
     :escalation-ladder ladder
     :max-repairs (:max-repairs esc)
     :max-escalations (:max-escalations esc)
     :breaker-threshold (:breaker-threshold esc)
     :projection (projection-config config)}))

;; -- validation -------------------------------------------------------------------

(defn validate-config
  "Return a vector of problem strings; empty = valid. Checks provider alias
  references from roles/agents/proposer/chat and role/agent references from
  the escalation ladder, without touching any secret."
  [config]
  (let [providers (set (keys (:providers config)))
        roles (set (keys (:roles config)))
        agents (set (keys (:agents config)))
        problems (transient [])]
    (doseq [[pos entry] (:roles config)]
      (when (map? entry)
        (let [alias (named-provider entry)]
          (when (and alias (not (contains? providers alias)))
            (conj! problems (str "role " (name pos) " references unknown provider " (pr-str alias)))))))
    (doseq [[name entry] (:agents config)]
      (let [alias (named-provider entry)]
        (when (and alias (not (contains? providers alias)))
          (conj! problems (str "agent " (name name) " references unknown provider " (pr-str alias))))))
    (let [e (:escalation config)]
      (doseq [pos (:ladder e)]
        (let [pos (if (keyword? pos) pos (keyword pos))]
          (when-not (or (contains? roles pos) (contains? agents pos))
            (conj! problems (str "escalation ladder names unknown role/agent " (pr-str pos)))))))
    (doseq [[section {:keys [provider]}] (select-keys config [:proposer :chat])]
      (when (and provider (not (contains? providers (keyword provider))))
        (conj! problems (str (name section) " references unknown provider " (pr-str provider)))))
    (when-let [p (:projection config)]
      (when-not (contains? #{"none" "paginate"} (name p))
        (conj! problems (str "invalid :projection " (pr-str p) " (want :none or :paginate)"))))
    (when-let [b (:batch config)]
      (when-not (and (integer? b) (<= 1 b 3))
        (conj! problems (str "invalid :batch " (pr-str b) " (want an integer 1..3)"))))
    (when-let [s (:strategy config)]
      (when-not (contains? #{"mild" "aggressive" "none"} (str s))
        (conj! problems (str "invalid :strategy " (pr-str s) " (want :mild or :aggressive)"))))
    (when-let [l (:tool-result-limit config)]
      (when-not (and (integer? l) (pos? l))
        (conj! problems (str "invalid :tool-result-limit " (pr-str l) " (want a positive integer)"))))
    (persistent! problems)))
