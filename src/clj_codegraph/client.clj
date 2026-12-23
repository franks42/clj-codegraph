(ns clj-codegraph.client
  "Talking to the daemon from a Babashka program: one EDN request per connection."
  (:require [clojure.edn :as edn])
  (:import [java.net UnixDomainSocketAddress]
           [java.nio.channels Channels SocketChannel]))

(defn default-socket []
  (or (System/getenv "CG_SOCKET") (str (System/getProperty "user.home") "/.clj-codegraph/cg.sock")))

(defn- connect
  "A busy daemon can refuse a connection for a moment (its accept queue is full), so
  try for about half a second before calling it down."
  [socket]
  (loop [tries 5]
    (let [ch (try (SocketChannel/open (UnixDomainSocketAddress/of ^String socket))
                  (catch java.io.IOException _ nil))]
      (cond ch ch
            (pos? tries) (do (Thread/sleep 100) (recur (dec tries)))
            :else (throw (ex-info (str "no daemon at " socket) {:type :no-daemon}))))))

(defn call [socket req]
  (with-open [ch (connect socket)]
    (let [w (java.io.PrintWriter. (Channels/newWriter ch "UTF-8"))
          r (java.io.BufferedReader. (Channels/newReader ch "UTF-8"))]
      (.println w (pr-str req))
      (.flush w)
      (let [line (or (.readLine r) (throw (ex-info "the daemon closed the connection" {:type :no-daemon})))
            resp (edn/read-string line)]
        (if (contains? resp :ok)
          (:ok resp)
          (throw (ex-info (str (:error resp)) (assoc (:data resp) :type (:type resp)))))))))

(defn asker
  "(fn [op args] result) for one repo's live worktree (repo nil: only operations that need none)."
  ([socket repo] (asker socket repo "cg-browse"))
  ([socket repo client]
   (fn [op args]
     (call socket (cond-> {:op op :args args :client client :req-id (str (random-uuid))}
                    repo (assoc :repo repo))))))
