(require '[clojure.string :as str])
(defn shout [s] (str/upper-case s))
(println (shout "hi"))
