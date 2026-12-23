(ns probe.results
  "Is what swap! returns used? (P1-b)")

(def counter (atom 0))

(defn next-id [] (swap! counter inc))
(defn passes-on [] (str "id-" (swap! counter inc)))
(defn old-value [] (first (reset-vals! counter 0)))
(defn as-a-value [] (map swap! [counter] [inc]))
(defn uses-next-id [] (str "x" (next-id)))
(defn claims [] (when (compare-and-set! counter 0 1) :mine))

(defn counts [x] (swap! counter inc) x)
(defn sets [x] (reset! counter x))
(defn counts-all [xs] (doseq [_ xs] (swap! counter inc)))

(defn prints [x] (println x) x)
(defn ask [] (read-line))
