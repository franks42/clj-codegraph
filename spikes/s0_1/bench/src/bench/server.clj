(ns bench.server
  "Newline-delimited EDN over a Unix domain socket; one thread per connection."
  (:require [clojure.edn :as edn]
            [bench.ops :as ops])
  (:import [java.net UnixDomainSocketAddress StandardProtocolFamily]
           [java.nio.channels ServerSocketChannel Channels]
           [java.io BufferedReader PrintWriter]))

(defn handle [line]
  (let [{:keys [op args]} (edn/read-string line)
        f (get ops/ops op)
        t0 (System/nanoTime)]
    (try
      (if f
        (let [r (f args)] {:ok r :server-ms (/ (- (System/nanoTime) t0) 1e6)})
        {:error (str "unknown op " op)})
      (catch Exception e {:error (str (class e) ": " (ex-message e))}))))

(defn serve-conn [ch]
  (with-open [r (BufferedReader. (Channels/newReader ch "UTF-8"))
              w (PrintWriter. (Channels/newWriter ch "UTF-8"))]
    (loop []
      (when-let [line (.readLine r)]
        (.println w (pr-str (handle line)))
        (.flush w)
        (recur)))))

(defn start! [sock-path]
  (let [f (java.io.File. ^String sock-path)]
    (.delete f)
    (let [srv (doto (ServerSocketChannel/open StandardProtocolFamily/UNIX)
                (.bind (UnixDomainSocketAddress/of ^String sock-path)))]
      (println "listening on" sock-path)
      (flush)
      (loop []
        (let [ch (.accept srv)]
          (future (try (serve-conn ch) (catch Exception e (println "conn error" (ex-message e)))))
          (recur))))))
