;; Capture the pixel-perfect goldens: TUI boot banner (48x120, top 4 rows) and
;; console screenshot. Run from faraday/harness: jolt capture_goldens.clj
(require (quote clojure.string) (quote ui_test.protocol) (quote ui_test.adapters.tui)
         (quote ui_test.adapters.bui.rpc))
(def goldens "/home/jm/projects/jolt/faraday/spec/goldens")
;; --- TUI banner
(let [a (ui_test.adapters.tui/new-tui)
      c (ui_test.protocol/start a {:argv ["/home/jm/projects/jolt/faraday/bin/faraday" "chat"] :size [48 120]})]
  (loop [n 0]
    (when (and (< n 300)
               (not (clojure.string/includes?
                     (ui_test.protocol/read a c {:what :region-text :region [0 0 120 4]}) "faraday")))
      (Thread/sleep 1000) (recur (inc n))))
  (spit (str goldens "/tui_banner.txt")
        (ui_test.protocol/read a c {:what :region-text :region [0 0 120 4]}))
  (ui_test.protocol/stop a c)
  (println :tui-golden-done))
;; --- console screenshot
(let [rpc (ui_test.adapters.bui.rpc/start ["node" "/home/jm/projects/jolt/jolt-ui-test/drivers/playwright_driver.js"])
      _ (ui_test.adapters.bui.rpc/call rpc :goto {:url "http://127.0.0.1:8787/"})
      b64 (ui_test.adapters.bui.rpc/call rpc :screenshot {})]
  (with-open [o (java.io.FileOutputStream. (str goldens "/console_home.png"))]
    (.write o (.decode (java.util.Base64/getDecoder) ^String b64)))
  (ui_test.adapters.bui.rpc/close rpc)
  (println :console-golden-done))
