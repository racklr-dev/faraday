;; faraday.harness.theme-picker — the theme picker's model (Phase 2 #4). The
;; picker lists the available themes and previews the selected one's palette.
;; This namespace holds the theme-specific parts — the rows (one per theme, the
;; live one marked) and the preview swatches (the key colours for the preview
;; lane) — while the list/selection/Esc mechanics come from the dialog engine
;; (faraday.harness.dialog) and persisting the choice from themes/select!.
(ns faraday.harness.theme-picker
  (:require [faraday.themes :as themes]))

(def swatch-roles
  "The colour roles the theme picker preview lane paints, in order: the
  surface, the two speakers, the tool, the interactive accent, a link and the
  warning — enough to tell themes apart at a glance."
  [:canvas :user :assistant :tool :accent :link :danger])

(defn rows
  "The theme picker rows: one per available theme (built-in + user), sorted by
  name. Each row is a dialog item with :label, :id and a :value; the live theme
  (the current argument) is marked so the picker shows what is active. A nil
  current marks none."
  [current]
  (mapv (fn [name]
          {:label name :id name
           :value (when (= name current) "live")})
        (sort (themes/available))))

(defn swatches
  "The selected theme name preview as [role colour] pairs for the preview lane:
  swatch-roles resolved under the theme appearance. nil for an unknown or
  invalid theme (mirroring themes/preview)."
  [name]
  (when-let [pal (themes/preview name)]
    (mapv (fn [r] [r (r pal)]) swatch-roles)))
