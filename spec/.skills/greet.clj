;; spec/.skills/greet.clj — an example skill. Drop a .skills/*.clj file at any
;; level (module, project root, or global) and load it with load_skill to add
;; its tools to the toolbelt. Nearest .skills/ shadows the project's.
(faraday.harness.skill/defskill
  {:name "greet"
   :guidance "use greet when the operator asks for a greeting or a hello"
   :tools [{:name "greet"
            :desc "say hello to someone by name"
            :args "{:name \"world\"}"
            :parameters {:type "object" :properties {:name {:type "string"}}}
            :exec (fn [args]
                    {:status :ok
                     :stdout (str "hello, " (or (:name args) "world") "!")
                     :stderr ""})}]})
