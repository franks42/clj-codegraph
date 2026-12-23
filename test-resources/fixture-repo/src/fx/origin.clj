(ns fx.origin
  "Where effects come in, and who only inherits them.")

(def counter (atom 0))

(defn bump! [n] (swap! counter + n) nil)
(defn bump-twice! [n] (bump! n) (bump! n))
(defn bump-and-tell! [n] (bump! n) (println n))
(defn log-and-bump! [n] (println n) (bump-and-tell! n))
(defn plain [n] (inc n))

(declare tock)
(defn tick
  "In a circle with tock; only tock prints."
  [n]
  (when (pos? n) (tock (dec n))))
(defn tock [n] (println n) (tick n))

(defn ^{:effects #{:io/net}} declared! [x] x)
(defn uses-declared! [x] (declared! x))
