(ns clj-codegraph.coretable
  "The reviewed clojure.core table (resources/effects/clojure.core.edn; decisions in
  docs/design/core-table-review.md, P0-a of docs/design/klara-lessons.md). Every public
  name of clojure.core 1.12.4 is listed, plus the special forms, which clj-kondo reports
  as clojure.core calls. A name that isn't listed is :unknown/core, never pure.

  ClojureScript: cljs.core names are looked up in the same table, plus a short list of
  names only cljs.core has (resources/effects/cljs.core.edn); pass cljs? true for those."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]))

(def table (delay (edn/read-string (slurp (io/resource "effects/clojure.core.edn")))))

(def cljs-table (delay (edn/read-string (slurp (io/resource "effects/cljs.core.edn")))))

(defn- ->index [{:keys [effects pure macros special-forms calls result-reads-state]}]
  {:effects (merge effects (:effects macros) (:effects special-forms))
   :none (into (set pure) (concat (:none macros) (:none special-forms)))
   :defining (set (:defining macros))
   :result-reads-state (set result-reads-state)
   :calls calls})

(def ^:private clj-index (delay (->index @table)))
(def ^:private cljs-index (delay (merge-with into @clj-index (->index @cljs-table))))

(defn- index [cljs?] (if cljs? @cljs-index @clj-index))

(defn cljs-only?
  "Is nm on the list of names only cljs.core has?"
  [nm]
  (let [in? (fn [{:keys [effects none defining]}]
              (or (contains? effects nm) (contains? none nm) (contains? defining nm)))]
    (and (in? @cljs-index) (not (in? @clj-index)))))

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
  [nm n defining? cljs?]
  (let [{:keys [effects none defining]} (index cljs?)]
    (cond
      (contains? effects nm) (by-count (get effects nm) n)
      (contains? none nm) #{}
      (contains? defining nm) (if defining? #{:state/define} #{})
      :else #{:unknown/core})))

(defn result-reads-state?
  "Does the value nm returns depend on the state it changes, as with swap!? Then a call
  whose value is used has :state/read too (P1-b)."
  [nm]
  (contains? (:result-reads-state @clj-index) nm))

(defn listed? [nm cljs?]
  (let [{:keys [effects none defining]} (index cljs?)]
    (or (contains? effects nm) (contains? none nm) (contains? defining nm))))

(defn called-positions
  "0-based positions of arguments that clojure.core name nm calls, for a call with n
  args: a vector of indexes; [] if it calls none; nil if nm isn't in the table at all."
  [nm n cljs?]
  (let [v (get (:calls (index cljs?)) nm)]
    (cond
      (nil? v) (when (listed? nm cljs?) [])
      (= :all v) (vec (range n))
      (= :butlast v) (vec (range (max 0 (dec n))))
      (map? v) (let [x (get v n (get v :else []))]
                 (cond (= :all x) (vec (range n)) :else (vec x)))
      :else (vec v))))
