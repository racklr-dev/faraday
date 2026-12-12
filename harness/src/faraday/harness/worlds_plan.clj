;; faraday.harness.worlds-plan — the PURE half of the worlds installer: the
;; registry of coding-agent homes, a SKILL.md's front matter and body, a skill
;; folder or a Gemini extension as a faraday bundle, and a settings.json's hooks
;; as faraday hook maps. Split out of faraday.harness.worlds (the impure side,
;; which walks a home on disk) the same way faraday.cells.loader-plan is split
;; from faraday.cells.loader, so writ can check every rule here: no filesystem,
;; no interop, nothing that depends on a machine.
(ns faraday.harness.worlds-plan
  (:require [clojure.string :as str]))

;; -- the worlds ----------------------------------------------------------------

(def worlds
  "The coding-agent homes faraday installs from, named the way nodecode's
  importer names them. :roots is where the agent keeps its home under $HOME;
  :skills are the folders holding one skill each; :settings are the files whose
  :hooks faraday reads; :evidence is what proves the home is that agent's at
  all, so an empty or unrelated folder is reported rather than mistaken for one."
  [{:name "claude" :label "Claude Code"
    :roots [".claude"]
    :skills [".claude/skills"]
    :settings [".claude/settings.json"]
    :evidence [".claude/settings.json" ".claude.json"]}
   {:name "gemini" :label "Gemini CLI"
    :roots [".gemini"]
    :skills [".gemini/skills" ".gemini/extensions"]
    :settings [".gemini/settings.json"]
    :evidence [".gemini/settings.json"]}
   {:name "pi" :label "pi"
    :roots [".pi/agent"]
    :skills [".pi/agent/skills"]
    :settings [".pi/agent/settings.json"]
    :evidence [".pi/agent/settings.json" ".pi/agent/auth.json"]}])

(defn world-for
  "The world named `name`, or nil when faraday does not install from it."
  [name]
  (some (fn [w] (when (= (str name) (:name w)) w)) worlds))

;; -- a SKILL.md ----------------------------------------------------------------

(defn- fence?
  "A line that opens or closes a SKILL.md's --- header fence."
  [l]
  (str/starts-with? (str/trim l) "---"))

(defn parse-skill-md
  "A SKILL.md's text as {:name :description :body}: the keys of its --- fenced
  header, quoted values unquoted, and everything after the closing fence. A file
  with no header is all body and names nothing."
  [text]
  (let [ls (str/split (str text) #"\r?\n")
        open (some (fn [[i l]] (when (fence? l) i)) (map-indexed vector ls))]
    (if-not open
      {:body (str/join "\n" ls)}
      (let [close (->> (map-indexed vector (subvec ls (inc open)))
                       (drop 1)
                       (some (fn [[i l]] (when (fence? l) (+ i (inc open))))))
            header (when close (subvec ls (inc open) close))
            body (when close (str/join "\n" (subvec ls (inc close))))
            fm (into {}
                     (keep (fn [l]
                             (when-let [[k v] (seq (str/split l #":" 2))]
                               (when (re-matches #"[A-Za-z][A-Za-z0-9_-]*" (str/trim k))
                                 [(keyword (str/trim k))
                                  (str/trim (str/replace (str/trim v) #"^[\"']|[\"']$" ""))])))
                           header))]
        (cond-> {:body (or body "")}
          (:name fm) (assoc :name (:name fm))
          (:description fm) (assoc :description (:description fm)))))))

(defn skill-bundle
  "One parsed SKILL.md as a faraday defskill map: the bundle is named from the
  front matter when it says so, else from the folder it came from, and its
  guidance is the markdown body."
  [parsed folder]
  (let [p (or parsed {})]
    {:name (or (:name p) folder)
     :guidance (str/trim (str (:body p "")))}))

;; -- hooks ---------------------------------------------------------------------

(defn- hook-events
  "The seam a Claude hook event lands on, or nil when faraday has none. The
  event decides the cell and the position; an event with no faraday seam is
  skipped rather than guessed at."
  [event]
  (get {"PreToolUse"  {:cell "invoke" :position "pre"}
        "PostToolUse" {:cell "invoke" :position "post"}}
       event))

(defn hook-plan
  "One settings file's decoded JSON as faraday hook maps plus the entries it
  could not place. Claude's hooks are event -> a list of matchers -> a list of
  handlers; a command handler becomes a :command hook at the seam its event
  names, and an event faraday has no seam for is a skip carrying the reason.
  The JSON arrives with string keys, so that is what is read here."
  [world-name settings]
  (let [hooks (get (or settings {}) "hooks")
        entries (when (map? hooks)
                  (mapcat (fn [[event matchers]]
                            (mapcat (fn [m]
                                      (map (fn [h] {:event event
                                                    :matcher (get m "matcher")
                                                    :handler h})
                                           (get m "hooks")))
                                    (when (seq matchers) matchers)))
                          hooks))]
    {:hooks (keep (fn [{:keys [event matcher handler]}]
                    (let [seam (hook-events event)]
                      (when (and seam (= "command" (get handler "type")))
                        {:cell (:cell seam)
                         :position (:position seam)
                         :kind "gate"
                         :gate "advisory"
                         :how {:command (get handler "command")}
                         :why (str (or (:label (world-for world-name)) world-name)
                                   " " event
                                   (when (seq matcher) (str " (" matcher ")")))})))
                  entries)
     :skips (keep (fn [{:keys [event handler]}]
                    (when-not (and (hook-events event) (= "command" (get handler "type")))
                      {:name (str event (when-let [c (get handler "command")] (str " " c)))
                       :reason (if (hook-events event)
                                 "only a command handler maps to a faraday hook"
                                 "no faraday seam for this hook event")}))
                  entries)}))

;; -- a Gemini extension --------------------------------------------------------

(defn extension-bundle
  "One Gemini extension as a faraday bundle plus what it cannot carry: the
  bundle is named from the manifest and its guidance is the context file's
  contents, and each mcp server is a skip, because faraday has no seam for
  another agent's MCP servers and silently dropping one would be the dishonest
  option. The manifest arrives decoded with string keys."
  [manifest context-text]
  {:bundle {:name (str (or (get manifest "name") "gemini-extension"))
            :guidance (str/trim (str context-text ""))}
   :skips (mapv (fn [k]
                  {:name (str "mcp " k)
                   :reason "faraday has no seam for another agent's mcp servers"})
                (keys (get manifest "mcpServers" {})))})
