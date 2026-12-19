(ns samples
  "Save one trimmed EDN sample per analysis key into docs/design/samples/."
  (:require [inventory :as inv]
            [clojure.pprint :as pp]
            [clojure.string :as str]
            [clojure.walk :as walk]))

(defn relativize [repo x]
  (walk/postwalk #(if (string? %) (str/replace % repo "<repo>") %) x))

(defn pick-examples
  "Up to 3 entries: prefer ones that show rarer fields."
  [entries]
  (let [rare #{:lang :context :defmethod :dispatch-val-str :refer :alias :macro :private
               :keys-destructuring :auto-resolved :skip-analysis :protocol-name :test :deprecated}
        score #(count (filter rare (keys %)))]
    (->> entries (sort-by (comp - score)) (take 2)
         (concat (take 1 entries)) distinct vec)))

(defn -main [repo & paths]
  (let [a (:analysis (:result (inv/run-kondo repo paths {:config-dir (str repo "/.clj-kondo")})))
        out "../../docs/design/samples"]
    (.mkdirs (java.io.File. out))
    (doseq [[k v] a :when (seq v)]
      (spit (str out "/" (name k) ".edn")
            (str ";; clj-kondo " (name k) " sample from signet (" (count v) " entries in full run), S0.2\n"
                 (with-out-str (pp/pprint (relativize repo (pick-examples v)))))))
    (println "context examples:")
    (doseq [u (take 4 (filter :context (:var-usages a)))] (prn (select-keys u [:name :to :context :from-var])))
    (println "usages without :row:" (count (remove :row (:var-usages a))) "e.g.")
    (doseq [u (take 3 (remove :row (:var-usages a)))] (prn (select-keys u [:name :to :from-var :arity :filename])))))
