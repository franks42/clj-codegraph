(ns bench.bb-daemon
  (:require [babashka.pods :as pods]))
(pods/load-pod 'huahaiy/datalevin "1.2.13")
(require '[bench.server :as server])
(defn -main [sock] (server/start! sock))
