(ns clj-codegraph.coretable
  "The reviewed clojure.core table (resources/effects/clojure.core.edn; decisions in
  docs/design/core-table-review.md, P0-a of docs/design/klara-lessons.md). Every public
  name of clojure.core 1.12.4 is listed, plus the special forms, which clj-kondo reports
  as clojure.core calls. A name that isn't listed is :unknown/core, never pure."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]))

(def table (delay (edn/read-string (slurp (io/resource "effects/clojure.core.edn")))))

(def ^:private index
  (delay
    (let [{:keys [effects pure macros special-forms calls]} @table]
      {:effects (merge effects (:effects macros) (:effects special-forms))
       :none (into (set pure) (concat (:none macros) (:none special-forms)))
       :defining (set (:defining macros))
       :calls calls})))

(defn- by-count
  "v is a set, or {arg-count set, :else set}. n < 0 (passed as a value): any count."
  [v n]
  (if (map? v)
    (if (neg? n)
      (reduce into #{} (vals v))
      (get v n (get v :else #{})))
    v))

(defn effects-of
  "Effects of calling clojure.core name nm (unqualified symbol) with n args (n < 0: as a
  value). defining? is true where a defining macro (defn, defmethod …) defines at run time,
  inside a function. Returns a set, or #{:unknown/core} for a name the table doesn't list."
  [nm n defining?]
  (let [{:keys [effects none defining]} @index]
    (cond
      (contains? effects nm) (by-count (get effects nm) n)
      (contains? none nm) #{}
      (contains? defining nm) (if defining? #{:state/define} #{})
      :else #{:unknown/core})))

(defn listed? [nm]
  (let [{:keys [effects none defining]} @index]
    (or (contains? effects nm) (contains? none nm) (contains? defining nm))))

(defn called-positions
  "0-based positions of arguments that clojure.core name nm calls, for a call with n
  args: a vector of indexes; [] if it calls none; nil if nm isn't in the table at all."
  [nm n]
  (let [v (get (:calls @index) nm)]
    (cond
      (nil? v) (when (listed? nm) [])
      (= :all v) (vec (range n))
      (= :butlast v) (vec (range (max 0 (dec n))))
      (map? v) (let [x (get v n (get v :else []))]
                 (cond (= :all x) (vec (range n)) :else (vec x)))
      :else (vec v))))
