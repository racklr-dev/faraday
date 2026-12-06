;; faraday.harness.gateway — the web gateway as a program-managed user service.
;;
;; `faraday serve` is the web dashboard (faraday.console.main); `faraday chat`
;; is the terminal client of the same spine. Instead of shipping a .service file
;; the operator must sudo-copy, this command owns its own service the way
;; nodecode does: `faraday gateway on` writes a USER systemd unit
;; (~/.config/systemd/user/faraday-gateway.service) with the devShell env baked
;; in — PATH so `jolt` resolves, LD_LIBRARY_PATH so the nix native libs
;; (sqlite, zlib, zstd, ncursesw, openssl) dlopen by soname — enables it at
;; login, and starts it. `off`/`restart`/`status` manage it. macOS gets a
;; launchd agent later; Windows keeps `faraday serve` foreground (nodecode's
;; honest gap).
(ns faraday.harness.gateway
  (:require [clojure.string :as str]
            [clojure.java.io :as io]
            [faraday.harness :as h]))

(def unit-name "faraday-gateway.service")

;; First line of a unit we wrote: names the checkout root it serves. The
;; installer / `gateway restart` uses it to recognize (and refresh) our own
;; units, never a foreign unit of the same name.
(def marker "# faraday gateway: ")

(defn- config-home []
  (or (not-empty (System/getenv "XDG_CONFIG_HOME"))
      (str (System/getProperty "user.home") "/.config")))

(defn- unit-dir []
  (str (config-home) "/systemd/user"))

(defn unit-file []
  (str (unit-dir) "/" unit-name))

(defn- repo-root []
  (if-let [hd (not-empty (System/getenv "FARADAY_HARNESS_DIR"))]
    (or (.getParent (java.io.File. hd))
        (System/getProperty "user.dir"))
    (System/getProperty "user.dir")))

;; % doubles in any path systemd expands specifiers in (ExecStart, WorkingDirectory).
(defn- sysd-path [s]
  (str/replace s "%" "%%"))

(defn- captured-env []
  {:path (System/getenv "PATH")
   :ld-library-path (System/getenv "LD_LIBRARY_PATH")
   :home (System/getProperty "user.home")})

(defn unit-content
  "The systemd user unit for `root`, with the given env baked in. Pure (no
  process or file access), so writ can check the env capture and the
  restart-on-failure contract."
  [{:keys [path ld-library-path home]} root]
  (str marker root "\n"
       "[Unit]\n"
       "Description=faraday web gateway (dashboard on http://127.0.0.1:8787)\n"
       "StartLimitIntervalSec=0\n\n"
       "[Service]\n"
       "Type=simple\n"
       "ExecStart=" (sysd-path (str root "/bin/faraday")) " serve\n"
       "WorkingDirectory=" (sysd-path root) "\n"
       (when path (str "Environment=\"PATH=" path "\"\n"))
       (when ld-library-path (str "Environment=\"LD_LIBRARY_PATH=" ld-library-path "\"\n"))
       "Environment=\"HOME=" home "\"\n"
       "Restart=always\n"
       "RestartSec=5\n"
       "KillMode=mixed\n"
       "TimeoutStopSec=60\n\n"
       "[Install]\n"
       "WantedBy=default.target\n"))

(defn- systemctl
  "systemctl --user with merged output and a 30s bound. Returns {:exit :out}."
  [& args]
  (h/run-command (into ["systemctl" "--user"] args) 30000))

(defn- user-manager? []
  (= 0 (:exit (systemctl "is-system-running"))))

(defn- require-manager! []
  (when-not (user-manager?)
    (binding [*out* *err*]
      (println "⚠ faraday: no systemd user manager reachable from this shell.")
      (println "   `faraday gateway on` needs a login shell where `systemctl --user` works;")
      (println "   on Windows/macOS keep `faraday serve` open in a terminal for now."))
    (System/exit 1)))

(defn- unit-ours? [f]
  (and (.isFile f)
       (try (str/starts-with? (slurp f) marker)
            (catch Exception _ false))))

(defn- print-status []
  (let [mgr? (user-manager?)
        f (io/file (unit-file))
        ours? (unit-ours? f)]
    (println "faraday gateway")
    (println "  unit:    " (unit-file) (if (.isFile f) (str " (" (if ours? "ours" "foreign") ")") ""))
    (if mgr?
      (do (println "  active:  " (str/trim (:out (systemctl "is-active" unit-name))))
          (println "  enabled: " (str/trim (:out (systemctl "is-enabled" unit-name)))))
      (println "  manager: unreachable (no systemd user session in this shell)"))))

(defn- on! []
  (require-manager!)
  (let [env (captured-env)
        root (repo-root)]
    (when (str/blank? (:ld-library-path env))
      (println "⚠ LD_LIBRARY_PATH is empty — run inside `nix develop` so the gateway can dlopen sqlite/zlib/zstd/ncursesw/openssl."))
    (spit (unit-file) (unit-content env root))
    (systemctl "daemon-reload")
    (let [r (systemctl "enable" "--now" unit-name)]
      (if (zero? (:exit r))
        (do (println "gateway enabled and started — http://127.0.0.1:8787")
            (print-status))
        (binding [*out* *err*]
          (println "⚠ could not enable the gateway:" (:out r))
          (System/exit 1))))))

(defn- off! []
  (when (user-manager?)
    (systemctl "disable" "--now" unit-name))
  (let [f (io/file (unit-file))]
    (when (unit-ours? f)
      (io/delete-file f true)
      (when (user-manager?) (systemctl "daemon-reload"))))
  (println "gateway off — stopped, and its unit removed"))

(defn- restart! []
  (require-manager!)
  (spit (unit-file) (unit-content (captured-env) (repo-root)))
  (systemctl "daemon-reload")
  (if (zero? (:exit (systemctl "restart" unit-name)))
    (println "gateway restarted")
    (binding [*out* *err*]
      (println "⚠ could not restart the gateway — is it on? (`faraday gateway on`)")
      (System/exit 1))))

(defn cmd-gateway
  "faraday gateway [on|off|restart|status]. No argument = status."
  [args]
  (let [sub (or (first args) "status")]
    (case sub
      "on"       (on!)
      "off"      (off!)
      "restart"  (restart!)
      "status"   (print-status)
      (do (println "unknown gateway subcommand:" (pr-str sub))
          (println "usage: faraday gateway [on|off|restart|status]")))))
