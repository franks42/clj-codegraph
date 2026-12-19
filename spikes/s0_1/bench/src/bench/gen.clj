(ns bench.gen
  "Deterministic synthetic code graph: vars + usages as Datalevin tx maps."
  (:require [clojure.string :as str]))

(def vocab ["config" "load" "parse" "user" "request" "handler" "cache" "file" "token"
            "session" "query" "index" "map" "vector" "transform" "validate" "render" "db"])

(defn generate [{:keys [n-vars n-usages seed] :or {seed 42}}]
  (let [rnd (java.util.Random. seed)
        ri (fn [n] (.nextInt rnd n))
        n-ns (max 1 (quot n-vars 40))
        fqn (fn [i] (symbol (str "app.ns" (mod i n-ns)) (str "f" i)))
        file (fn [i] (str "src/app/ns" (mod i n-ns) ".clj"))
        words (fn [k] (str/join " " (repeatedly k #(nth vocab (ri (count vocab))))))
        n-hubs (max 1 (quot n-vars 100))
        vars (mapv (fn [i]
                     {:var/fqn (fqn i)
                      :var/ns (symbol (namespace (fqn i)))
                      :var/name (name (fqn i))
                      :var/file (file i)
                      :var/row (inc (* 12 (quot i n-ns)))
                      :var/doc (words 8)
                      :var/source (str "(defn " (name (fqn i)) "\n  \"" (words 8) "\"\n  [x y]\n"
                                       (str/join "\n" (repeatedly 6 #(str "  (" (words 3) " x y)"))) ")")})
                   (range n-vars))
        usages (mapv (fn [_]
                       (let [from (ri n-vars)
                             to (if (< (ri 100) 30) (ri n-hubs) (ri n-vars))]
                         {:usage/from (fqn from)
                          :usage/to (fqn to)
                          :usage/kind (if (< (ri 100) 85) :call :ref)
                          :usage/arity (ri 4)
                          :usage/file (file from)
                          :usage/row (inc (ri 400))}))
                     (range n-usages))]
    {:vars vars :usages usages}))
