(ns fx.lazy
  "Delays (design D1): forcing one has its body's effects, at first force.")

(def basis (delay (slurp "deps.edn")))

(def counter (atom 0))

(defn install [] (count @basis))

(defn bump [] @counter)

(defn- fact-source [pairs] {:pairs pairs :index (delay (group-by first pairs))})

(defn candidates [src k] (get @(:index src) k))

(defn local-delay [] (let [d (delay (+ 1 2))] (deref d)))

(defn shadowed [basis] @basis)

(defn uses-source [pairs k] (candidates (fact-source pairs) k))

(defn explain [r i] (assoc r :index i))

(defn- cell-source [] {:cell (delay 1)})

(defn- other-source [] {:cell (atom 0)})

(defn read-cell [src] @(:cell src))
