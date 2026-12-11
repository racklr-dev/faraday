;; faraday.bdd.roadmap-steps — declared TDD stubs (tbd/pending!) for the
;; scenarios whose @covered-by module does not exist yet: the console M0-M6
;; ports, the fleet M-a..M-d routes, the cell loader / registry / marketplace /
;; shareable extraction, and the home bundle. Each step names the module that
;; would implement it, so `make spec` reports them as stubbed rather than
;; undefined: the gate stays green while the gap stays visible, and turning a
;; stub into a real step is the work each milestone asks for.
;;   Run: make spec
(ns faraday.bdd.roadmap-steps
  (:require [tbd :as g]))

(defn- stub [ns]
  (fn [] (g/pending! (str ns " is not implemented yet"))))

(def raw-defs
  [;; ---- cells: the shareable extraction ----
   [#"^Given the extracted cell published at a pinned sha$" (stub "faraday.cells.shareable")]
   [#"^When a fresh store installs it from the index$" (stub "faraday.cells.shareable")]
   [#"^Then the loader registers the cell's tools$" (stub "faraday.cells.loader")]

   ;; ---- cells: the loader ----
   [#"^Given an installed and enabled demo cell$" (stub "faraday.cells.loader")]
   [#"^When the harness boots and loads cells$" (stub "faraday.cells.loader")]
   [#"^Then the cell's tool appears in list_tools$" (stub "faraday.cells.loader")]
   [#"^Given a cell that is installed but disabled$" (stub "faraday.cells.loader")]
   [#"^When the harness boots$" (stub "faraday.cells.loader")]
   [#"^Then the disabled cell's tool is absent from list_tools$" (stub "faraday.cells.loader")]
   [#"^Given a cell whose provides throw at load$" (stub "faraday.cells.loader")]
   [#"^Then boot logs and skips the cell and does not crash$" (stub "faraday.cells.loader")]

   ;; ---- cells: the registry (M7b) ----
   [#"^Given the cell registry's pure seams$" (stub "faraday.cells.registry")]
   [#"^When a manifest is validated and a slug is built$" (stub "faraday.cells.registry")]
   [#"^Then the writ laws hold over generated manifests and slugs$" (stub "faraday.cells.registry")]

   ;; ---- cells: the marketplace (index + console surface, M8) ----
   [#"^Given the faraday-marketplace seed index$" (stub "faraday.cells.marketplace")]
   [#"^When hub browse runs against the index$" (stub "faraday.cells.marketplace")]
   [#"^Then the seed entries are listed$" (stub "faraday.cells.marketplace")]
   [#"^Given the seed index registered as a source$" (stub "faraday.cells.marketplace")]
   [#"^When check-update runs$" (stub "faraday.cells.marketplace")]
   [#"^Then it completes clean$" (stub "faraday.cells.marketplace")]
   [#"^Given the cells tab in the console$" (stub "faraday.console.marketplace")]
   [#"^When a cell is installed enabled checked and updated$" (stub "faraday.console.marketplace")]
   [#"^Then the Default-updated compare flow resolves Keep mine or Take new$"
    (stub "faraday.console.marketplace")]

   ;; ---- console M0: the board leaf ----
   [#"^Given the console and harness modules on the classpath$" (stub "faraday.console.board")]
   [#"^When the board runtime is required from the new leaf module$" (stub "faraday.console.board")]
   [#"^Then no harness ns requires a console ns and no console ns requires a harness ns$"
    (stub "faraday.console.board")]

   ;; ---- console M1: the test harness + door checks ----
   [#"^Given a console handler with no session seeded$" (stub "faraday.console.handler")]
   [#"^When a request arrives at a protected route$" (stub "faraday.console.handler")]
   [#"^Then the door check rejects it before the handler runs$" (stub "faraday.console.handler")]
   [#"^Given a fresh console session$" (stub "faraday.console.handler")]
   [#"^When the test harness seeds the session$" (stub "faraday.console.handler")]
   [#"^Then a tab-id and a CSRF token are present and stable$" (stub "faraday.console.handler")]

   ;; ---- console M2: navigation ----
   [#"^Given the typed route table$" (stub "faraday.console.routes")]
   [#"^When a route string is resolved$" (stub "faraday.console.routes")]
   [#"^Then it maps to a typed entry covering chats runs sandboxes cells board and settings$"
    (stub "faraday.console.routes")]
   [#"^Given a sessionStorage route memory$" (stub "faraday.console.routes")]
   [#"^When a deep link for a tab is opened$" (stub "faraday.console.routes")]
   [#"^Then the matching tab is restored and active$" (stub "faraday.console.routes")]

   ;; ---- console M3: the chat handler port ----
   [#"^Given a flat multi-chat session$" (stub "faraday.console.chat")]
   [#"^When a message is sent and streamed over SSE$" (stub "faraday.console.chat")]
   [#"^Then the chat round-trips with steered updates$" (stub "faraday.console.chat")]

   ;; ---- console M4: the composer port ----
   [#"^Given a composer holding a draft$" (stub "faraday.console.composer")]
   [#"^When a tool approval is requested$" (stub "faraday.console.composer")]
   [#"^Then the composer state surfaces the approval and the attached context$"
    (stub "faraday.console.composer")]

   ;; ---- console M5: the control plane ----
   [#"^Given the control-plane surface$" (stub "faraday.console.control-plane")]
   [#"^When the runs sandboxes and settings endpoints are read$" (stub "faraday.console.control-plane")]
   [#"^Then each returns the harness data the web app needs$" (stub "faraday.console.control-plane")]

   ;; ---- console M6: checkpoints + export ----
   [#"^Given a session open in the console$" (stub "faraday.console.export")]
   [#"^When an export action is triggered$" (stub "faraday.console.export")]
   [#"^Then a bundle is returned that the tests can re-import$" (stub "faraday.console.export")]

   ;; ---- fleet: the home bundle ----
   [#"^Given a home with settings and cells$" (stub "faraday.fleet.home-bundle")]
   [#"^When the home bundle is exported and imported into a fresh home$" (stub "faraday.fleet.home-bundle")]
   [#"^Then settings and cells are restored with redact-cfg applied$" (stub "faraday.fleet.home-bundle")]

   ;; ---- fleet M-a: the sandbox routes ----
   [#"^Given a fake sandbox pool$" (stub "faraday.fleet.sandboxes")]
   [#"^When the /sandboxes endpoints are invoked$" (stub "faraday.fleet.sandboxes")]
   [#"^Then list stats hibernate restore and destroy are each handled$" (stub "faraday.fleet.sandboxes")]

   ;; ---- fleet M-b: the instance bundle ----
   [#"^Given an instance on a source pool$" (stub "faraday.fleet.bundle")]
   [#"^When the bundle is exported and restored on a target pool$" (stub "faraday.fleet.bundle")]
   [#"^Then the thread state is restored and the runtime-version pin is verified$"
    (stub "faraday.fleet.bundle")]

   ;; ---- fleet M-c: the host registry ----
   [#"^Given two registered gateways$" (stub "faraday.fleet.registry")]
   [#"^When a query is fanned out$" (stub "faraday.fleet.registry")]
   [#"^Then both gateways respond and the responses merge$" (stub "faraday.fleet.registry")]

   ;; ---- fleet M-d: the fleet view ----
   [#"^Given a two-gateway fixture$" (stub "faraday.console.fleet-view")]
   [#"^When the fleet view renders from the registry$" (stub "faraday.console.fleet-view")]
   [#"^Then hosts drill to sandboxes and threads$" (stub "faraday.console.fleet-view")]])

(def defs raw-defs)
