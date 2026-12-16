(require (quote ui_test.protocol) (quote ui_test.adapters.tui))
(let [a (ui_test.adapters.tui/new-tui)
      c (ui_test.protocol/start a {:argv ["/home/jm/projects/jolt/faraday/bin/faraday" "chat"] :size [48 120]})]
  (Thread/sleep 60000)
  (spit "/home/jm/projects/jolt/faraday/spec/goldens/tui_boot.txt"
        (ui_test.protocol/read a c {:what :region-text :region [0 0 120 48]}))
  (ui_test.protocol/stop a c))
