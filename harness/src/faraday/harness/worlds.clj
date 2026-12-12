;; faraday.harness.worlds — install another coding agent's skills, extensions and
;; hooks into faraday's ecosystem.
;;
;; faraday already takes hooks (hook-add!, through the gate seam) and skills
;; (.skills/*.clj through defskill), but everything in it is written by hand. The
;; coding agents an operator already runs keep their own copies: a skill as a
;; folder holding a SKILL.md, Gemini's as an extension manifest, hooks as entries
;; in a settings.json. This namespace reads those homes and turns them into a
;; plan; the rules that turn a SKILL.md into a bundle and a settings hook into a
;; faraday hook live in faraday.harness.worlds-plan, which is pure and writ
;; checked.
;;
;;   a skill folder   -> a defskill bundle, named from its front matter, its
;;                      guidance the markdown body
;;   a gemini ext     -> a bundle from its manifest and context file, its mcp
;;                      servers reported as skips
;;   a settings hook  -> a hook-add! shape (cell/position/kind/how/why)
;;   no equivalent    -> reported as a skip, by name, with the reason
;;
;; Nothing here writes. `plan` returns the report and the caller decides, so an
;; install is transparent before it happens and idempotent after (hook-add! is
;; idempotent by content, and a bundle re-registers by name).
(ns faraday.harness.worlds
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.data.json :as json]
            [faraday.harness.worlds-plan :as plan-seams]))

(defn- file?
  [f]
  (when (.isFile ^java.io.File f) f))

(defn- under-roots
  "The sub-folders of a world's skill roots that hold `marker`, as
  {:folder :dir :path}. A skill arrives as a folder holding a SKILL.md; a Gemini
  extension as a folder holding a gemini-extension.json."
  [world home marker]
  (mapcat (fn [root]
            (let [d (io/file home root)]
              (when (.isDirectory ^java.io.File d)
                (keep (fn [sub]
                        (let [m (io/file sub marker)]
                          (when (file? m)
                            {:folder (.getName ^java.io.File sub)
                             :dir (.getPath ^java.io.File sub)
                             :path (.getPath ^java.io.File m)})))
                      (seq (.listFiles ^java.io.File d))))))
          (:skills world)))

(defn- read-settings
  "One settings file as decoded JSON, or nil when it is missing or unreadable."
  [home rel]
  (let [f (io/file home rel)]
    (when (file? f)
      (try (json/read-str (slurp f) :key-fn identity)
           (catch Throwable _ nil)))))

(defn- context-text
  "An extension's context markdown: the file :contextFileName names, else
  GEMINI.md, read from the extension's folder; empty when there is none."
  [folder manifest]
  (let [f (io/file folder (or (get manifest "contextFileName") "GEMINI.md"))]
    (when (file? f)
      (try (slurp f) (catch Throwable _ "")))))

(defn detect
  "What a world's home holds at `home` (default $HOME): whether the home looks
  like that agent's at all, the skill folders, the extensions, and the settings
  files. An unknown world is nil, so the caller refuses it by name."
  ([world] (detect world (System/getProperty "user.home")))
  ([world home]
   (let [w (if (string? world) (plan-seams/world-for world) world)]
     (when w
       (let [skills (under-roots w home "SKILL.md")
             extensions (under-roots w home "gemini-extension.json")]
         {:world (:name w)
          :label (:label w)
          ;; a home is that agent's when its evidence is there OR it already
          ;; holds something installable: a pi home with only skills is still a
          ;; pi home, and refusing it would hide the one thing worth installing.
          :present? (boolean (or (some (fn [rel] (file? (io/file home rel)))
                                       (:evidence w))
                                 (seq skills) (seq extensions)))
          :skills skills
          :extensions extensions
          :settings (keep (fn [rel]
                            (when-let [st (read-settings home rel)] [rel st]))
                          (:settings w))})))))

(defn plan
  "The install plan for a home: the skill bundles, the hooks, and everything
  skipped with its reason. `world` is a name or a world map; `home` defaults to
  $HOME. An unknown world comes back as a refusal carrying the name, and a home
  that is not that agent's is reported as absent rather than read as empty."
  ([world] (plan world (System/getProperty "user.home")))
  ([world home]
   (let [w (if (string? world) (plan-seams/world-for world) world)]
     (if-not w
       {:world (str world) :refused? true
        :skips [{:name (str world)
                 :reason (str "faraday does not install from " (str world)
                              "; known worlds: "
                              (str/join ", " (map :name plan-seams/worlds)))}]}
       (let [d (detect w home)]
         (cond
           (nil? d)
           {:world (str world) :refused? true
            :skips [{:name (str world) :reason "unknown world"}]}

           (not (:present? d))
           {:world (:world d) :label (:label d) :present? false
            :bundles [] :hooks []
            :skips [{:name (:world d)
                     :reason (str "no " (:label d) " home at " home)}]}

           :else
           (let [bundles (mapv (fn [{:keys [folder path]}]
                                 (plan-seams/skill-bundle
                                  (plan-seams/parse-skill-md (slurp path)) folder))
                               (:skills d))
                 exts (keep (fn [{:keys [dir path]}]
                              (let [m (try (json/read-str (slurp path) :key-fn identity)
                                           (catch Throwable _ nil))]
                                (when (map? m)
                                  (plan-seams/extension-bundle
                                   m (context-text dir m)))))
                              (:extensions d))
                 hp (reduce (fn [acc [_ settings]]
                              (let [r (plan-seams/hook-plan (:world d) settings)]
                                (-> acc
                                    (update :hooks into (:hooks r))
                                    (update :skips into (:skips r)))))
                            {:hooks [] :skips []}
                            (:settings d))]
             {:world (:world d) :label (:label d) :present? true
              :bundles (into bundles (keep :bundle exts))
              :hooks (:hooks hp)
              :skips (into (mapcat :skips exts) (:skips hp))})))))))
