(ns fx.arity)

(defn stamp
  ([x] (stamp x (System/currentTimeMillis)))
  ([x t] (assoc x :t t)))

(defn uses-pure [m] (stamp m 42))
(defn uses-clock [m] (stamp m))
(defn passes-ref [] (mapv stamp [{}]))

(defn va
  ([] (va 1 2))
  ([a & more] (println a more)))

(defn calls-va [] (va 1 2 3))

(defprotocol Store
  (fetch [s k] [s k default]))

(defrecord Disk []
  Store
  (fetch [_ k] (slurp k))
  (fetch [_ k d] (or (slurp k) d)))

(defn read-it [s] (fetch s "f"))
