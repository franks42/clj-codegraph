(ns bench.jvm-daemon
  (:require [bench.server :as server])
  (:gen-class))
(defn -main [sock] (server/start! sock))
