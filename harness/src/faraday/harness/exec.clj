;; faraday.harness.exec — the chat's HOST tool executor + KVM preflight.
;;
;; The sandbox (microVM) executor used to live here too; it now lives in
;; faraday.ensemble (the OTP re-expression): faraday.ensemble/sandbox-exec-factory
;; is the drop-in the chat uses for --exec sandbox. This module keeps only the
;; host exec (--exec shell) and the /dev/kvm preflight gate, plus the dump-guard
;; host-exec shares.
(ns faraday.harness.exec
  (:require [clojure.string :as str]
            [faraday.harness :as h]
            [faraday.harness.tools :as tools]
            [faraday.harness.turn :as turn]
            [faraday.mycelium :as myc]))

(def ^:private dump-guard-re
  #"(?:(?:^|[;&|]\s*)|(?:bash|sh)\s+(?:-lc|-c)\s+)(?:cat\s+\S|head\s+-n\s*[0-9]{4,}\s+\S)")

(defn- dump-guard
  "A guidance message when argv would dump a whole file, else nil. Lives at the
  exec seam so a `cat file` never floods the model context."
  [argv]
  (let [cmd (str/join " " (map str argv))]
    (when (re-find dump-guard-re cmd)
      (str "Don't cat/head a whole file — it floods the context. Use the read_file tool (read_file {:path \"rel/path\"}; add :start/:end for a line range on a large file)."))))

(def ^:private argv-size-ceiling
  "Max total UTF-8 bytes an argv vector may carry before exec is refused.
  Linux ARG_MAX is ~2 MiB per arg list (plus env); 128 KiB is a safe, generous
  ceiling that keeps the spawn far from E2BIG while allowing real shell work."
  (* 128 1024))

(defn- argv-byte-size
  "Total UTF-8 byte length of an argv vector (the value handed to execve)."
  [argv]
  (reduce (fn [n arg] (+ n (alength (.getBytes ^String (str arg) "UTF-8")))) 0 argv))

(defn oversized-argv-guard
  "Guidance message when an argv carries a huge inline payload (the E2BIG
  failure mode), else nil. Refuses before spawn so a giant inline string can
  never reach ARG_MAX and fail the exec."
  [argv]
  (when (> (argv-byte-size argv) argv-size-ceiling)
    (str "argv is " (argv-byte-size argv) " bytes — over the safe " argv-size-ceiling
         "-byte ceiling; passing a huge string inline will fail exec with E2BIG "
         "(Argument list too long). Write the payload to /tmp first (e.g. "
         "strings ... > /tmp/out.txt) and pass it by reference "
         "(curl --data-binary @/tmp/out.txt).")))

(defn host-exec
  "The default tool executor: run argv on the host in faraday's cwd, or evaluate
  a run_<lang> tool's :code via a scratch file. Returns
  {:status :ok|:error :exit int|nil :stdout :stderr :error}."
  [name args]
  (let [argv (if (tools/run-code-tool? name)
               (:argv (tools/run-code-argv name (:code args) (System/getProperty "user.dir")))
               (:argv args))
        shaped (myc/cell-input->sandbox-request {:argv argv})]
    (cond
      (not (:ok shaped))
      {:status :error
       :error (str "tool args must be {:argv [..]}, or {:code \"...\"} for a run_* tool"
                   " [" (clojure.core/name (get-in shaped [:error :type])) "]")}

      (not (or (contains? #{"run_shell" "shell" "exec"} name)
               (tools/run-code-tool? name)))
      {:status :error :error (str "unknown tool " (pr-str name))}

      :else
      (if-let [guard (or (oversized-argv-guard argv) (dump-guard argv))]
        {:status :error :error guard}
        (let [on-eval (when-not (tools/validation-tool? name args) turn/*on-eval*)
              r (h/run-command-streaming argv 120000 on-eval :interrupt turn/*interrupt*)]
          (cond
            (:interrupted? r)
            {:status :error :error "interrupted" :interrupted? true :stdout (:out r)}

            (or (:timeout? r) (nil? (:exit r)))
            {:status :error :error "timed out" :stdout (:out r)}

            :else
            {:status (if (zero? (:exit r)) :ok :error)
             :exit (:exit r)
             :stdout (:out r)
             :stderr ""}))))))

(defn group-members
  "Members of `group` parsed from /etc/group-style lines. Returns a set of names,
  or nil when the group line is absent."
  [lines group]
  (let [line (some (fn [l]
                     (let [l (str/trim l)]
                       (when (str/starts-with? l (str group ":")) l)))
                   lines)]
    (when line
      (set (remove str/blank?
                   (str/split (or (last (str/split line #":" -1)) "") #","))))))

(defn kvm-preflight
  "Describe the host's /dev/kvm for the sandbox: {:exists? :writable? :member?}.
  :member? says whether the current user is listed in the kvm group."
  []
  (let [kvm (java.io.File. "/dev/kvm")
        user (System/getProperty "user.name")
        members (try
                  (group-members (str/split-lines (slurp "/etc/group")) "kvm")
                  (catch Exception _ nil))]
    {:exists? (.exists kvm)
     :writable? (and (.exists kvm) (.canWrite kvm))
     :member? (boolean (and members (members user)))}))

(defn sandbox-preflight!
  "HARD gate: sandbox selected but this process can't open /dev/kvm -> exit 1
  with a copy-pasteable fix. `faraday chat --exec shell` bypasses this."
  []
  (let [{:keys [exists? writable? member?]} (kvm-preflight)]
    (when (not writable?)
      (binding [*out* *err*]
        (println "⚠ faraday: /dev/kvm" (if exists? "not writable" "missing")
                 "— the sandbox will fail closed.")
        (if member?
          (do (println "   you're in the kvm group, but this shell predates it.")
              (println "   fix:  sg kvm -c \"faraday chat ...\"    (or log out and back in)"))
          (do (println "   you're not in the kvm group.")
              (println "   fix:  sudo usermod -aG kvm $USER    (then log out and back in)")))
        (System/exit 1)))))
