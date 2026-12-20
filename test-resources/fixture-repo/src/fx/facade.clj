(ns fx.facade
  "Calls through a var whose value was computed at load (S4, 2026-12-20).")

(def backend-fn (resolve 'clojure.core/identity))

(def table {:a 1})

(defn via-facade [x] (backend-fn x))

(defn via-table [] (table :a))

(defn passes-facade [xs] (mapv backend-fn xs))
