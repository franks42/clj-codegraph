(ns realstats
  (:require [inventory :as inv]
            [clojure.string :as str]))
(defn -main [repo & paths]
  (let [cfg (let [d (str repo "/.clj-kondo")] (when (.isDirectory (java.io.File. d)) d))
        a (:analysis (:result (inv/run-kondo repo paths (cond-> {} cfg (assoc :config-dir cfg)))))
        vu (:var-usages a)
        lu (:local-usages a)
        call-pos (filter #(and (:name-col %) (not= (:col %) (:name-col %))) lu)]
    (println "==" (last (str/split repo #"/")))
    (println "  var-usages:" (count vu)
             "| no :from-var:" (count (remove :from-var vu))
             "| :to unknown-namespace:" (count (filter #(= :clj-kondo/unknown-namespace (:to %)) vu))
             "| refs (no :arity):" (count (remove :arity vu)))
    (println "  local-usages:" (count lu) "| in call position (:col ≠ :name-col):" (count call-pos))
    (println "  instance-invocations:" (count (:instance-invocations a))
             "| java-class-usages with :call true:" (count (filter :call (:java-class-usages a))))
    (println "  protocol-impls:" (count (:protocol-impls a))
             "| defmethods:" (count (filter :defmethod vu)))))
