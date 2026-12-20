(ns clj-codegraph.mcp-test
  "M5: the MCP adapter (bin/cg-mcp, bb) against a daemon on a temp socket."
  (:require [clj-codegraph.jobs :as jobs]
            [clj-codegraph.server :as server]
            [clj-codegraph.store :as store]
            [clj-codegraph.test-util :as tu]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

(defn- mcp-session
  "Runs bin/cg-mcp with the given env, feeds it the JSON lines, returns its output lines."
  [env lines]
  (let [pb (doto (ProcessBuilder. ["bb" (str (io/file "bin/cg-mcp"))])
             (.redirectErrorStream false))
        _ (.putAll (.environment pb) env)
        proc (.start pb)]
    (with-open [w (io/writer (.getOutputStream proc))]
      (doseq [l lines] (.write w (str l "\n"))))
    (let [out (slurp (.getInputStream proc))]
      (.waitFor proc)
      (str/split-lines out))))

(deftest mcp-adapter-end-to-end
  (let [repo (tu/fixture-repo)
        db-dir (tu/temp-dir "cg-mdb")
        sock (str (tu/temp-dir "cg-msock") "/cg.sock")
        conn (store/open db-dir)
        {:keys [server queue]} (server/start! conn sock :background? true)]
    (try
      ;; no snapshot yet: the first tool call indexes the worktree itself
      (let [out (mcp-session {"CG_SOCKET" sock "CG_REPO" repo}
                             ["{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},\"clientInfo\":{\"name\":\"t\",\"version\":\"0\"}}}"
                              "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}"
                              "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}"
                              "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"def\",\"arguments\":{\"name\":\"fx.util/helper\"}}}"
                              "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":{\"name\":\"effects\",\"arguments\":{\"name\":\"fx.lazy/install\"}}}"
                              "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/call\",\"params\":{\"name\":\"def\",\"arguments\":{\"name\":\"fx.util/no-such-var\"}}}"
                              "{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"tools/call\",\"params\":{\"name\":\"bogus\",\"arguments\":{}}}"
                              "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"nope\"}"])
            by-id (into {} (for [l out :let [[_ id] (re-find #"\"id\":(\d+)" l)] :when id] [(parse-long id) l]))]
        (testing "one reply per request, none for the notification"
          (is (= #{1 2 3 4 5 6 7} (set (keys by-id))))
          (is (= 7 (count out))))
        (testing "initialize and tools/list"
          (is (str/includes? (by-id 1) "\"protocolVersion\":\"2025-06-18\""))
          (is (str/includes? (by-id 2) "\"name\":\"callers\""))
          (is (str/includes? (by-id 2) "\"inputSchema\"")))
        (testing "tool calls return the daemon's EDN as text"
          (is (str/includes? (by-id 3) "fx.util/helper"))
          (is (not (str/includes? (by-id 3) "isError")))
          (is (str/includes? (by-id 4) ":io/fs")))
        (testing "errors"
          (is (str/includes? (by-id 5) "\"isError\":true") "a missing var is a tool error")
          (is (str/includes? (by-id 6) "unknown tool"))
          (is (str/includes? (by-id 7) "-32601") "an unknown method is a JSON-RPC error")))
      (finally
        (jobs/stop! queue)
        (.close ^java.nio.channels.ServerSocketChannel server)
        (store/close conn)
        (tu/delete-tree db-dir) (tu/delete-tree repo)))))
