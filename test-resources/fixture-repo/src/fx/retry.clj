(ns fx.retry
  "Functions given to swap! and its kin, which may run them more than once."
  (:require [clojure.string :as str]))

(def state (atom {}))
(def account (ref 0))
(def ^:dynamic *user* nil)

(defn save! [m] (spit "state.edn" m) m)
(defn tidy [m] (dissoc m :tmp))

(defn named-hof [m k f] (update m k f))

(defn named-bad! [] (swap! state save!))
(defn named-good! [] (swap! state tidy))
(defn inline-bad! [k] (swap! state (fn [m] (println "adding" k) (assoc m k 1))))
(defn short-bad! [k] (swap! state #(do (save! %) (assoc % k 1))))
(defn inline-good! [k] (swap! state (fn [m] (assoc m k (str/upper-case (name k))))))
(defn args-once! [k] (swap! state assoc k (save! {})))
(defn partial-bad! [] (swap! state (partial merge-with save!)))
(defn partial-arg-once! [] (swap! state (partial merge (save! {}))))
(defn update-bad! [k] (swap! state update k save!))
(defn update-in-bad! [k] (swap! state update-in [k :n] (fnil (fn [n] (println n) (inc n)) 0)))
(defn stored-fn! [k] (swap! state assoc k (fn [] (println k))))
(defn own-hof! [k] (swap! state named-hof k (fn [v] (println v) v)))
(defn comp-bad! [] (swap! state (comp tidy save!)))
(defn threaded-bad! [] (-> state (swap! save!)))
(defn passed-in! [f] (swap! state f))
(defn made! [] (swap! state (constantly (save! {}))))
(defn tx-bad! [] (dosync (alter account (fn [n] (println n) (inc n)))))
(defn nested! [other] (swap! state (fn [m] (swap! other inc) m)))
(defn local-object! [] (swap! state (fn [m] (persistent! (assoc! (transient m) :a 1)))))
(defn interop-bad! [^java.io.File f] (swap! state (fn [m] (.delete f) m)))

(defn who [] *user*)
(defn calls-who [] (who))
(defn shown [x] (pr-str x))
