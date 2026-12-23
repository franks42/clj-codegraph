(ns probe.core
  "Functions the effect analysis once called pure though they aren't (appendix A of
  docs/design/klara-lessons.md), and cases for the 2026-12-22 decisions
  (docs/design/core-table-review.md)."
  (:require [clojure.walk :as walk] [cheshire.core :as json] [clojure.string :as str])
  (:import [java.util Arrays]))

;; must not be :pure: write to an argument
(defn w-aset [a] (aset a 0 1))
(defn w-aset-byte [a] (aset-byte a 0 1))
(defn w-arrays-fill [^bytes a] (Arrays/fill a (byte 0)))
(defn w-arrays-sort [^longs a] (Arrays/sort a))
(defn w-sort-array [a] (sort a))          ; sorts an object array in place: a documented exception
(defn w-conj! [t] (conj! t 1))
(defn w-assoc! [t] (assoc! t :a 1))

;; must not be :pure: global or runtime state
(defn g-derive [] (derive ::a ::b))
(defn g-add-tap [f] (add-tap f))
(defn g-remove-method [mm] (remove-method mm :x))
(defn g-ensure [r] (ensure r))
(defn g-var-get [v] (var-get v))
(defn g-extend [t] (extend t))
(defn g-gensym [] (gensym))
(defn g-in-ns [] (in-ns 'zz))
(defn g-ns-map [] (ns-map 'clojure.core))
(defn g-refer [] (refer 'clojure.set))

;; must not be :pure: I/O
(defn io-file-seq [d] (doall (file-seq d)))
(defn io-line-seq [r] (doall (line-seq r)))
(defn io-read [r] (read r))
(defn io-compile [] (compile 'zz))
(defn io-json-stream [m w] (json/generate-stream m w))
(defn io-json-parse [r] (json/parse-stream r))

;; must be :unknown/param
(defn h-reductions [f xs] (reductions f xs))
(defn h-tree-seq [b c x] (tree-seq b c x))
(defn h-complement [f] (complement f))
(defn h-sort-cmp [f xs] (sort f xs))
(defn h-walk [f x] (walk/postwalk f x))
(defn h-replace [f s] (str/replace s #"a" f))
(defn h-sequence [xf xs] (sequence xf xs))
(defn h-into [xf xs] (into [] xf xs))

;; must stay :pure
(defn c-pure [x] (inc x))
(defn c-sort [xs] (sort xs))              ; (sort xs): position 0 is the collection, not a function
(defn l-local-array [n] (let [a (long-array n)] (aset a 0 1) (vec a)))
(defn l-transient [xs] (persistent! (reduce conj! (transient []) xs)))
(defn l-loop-transient [xs]
  (loop [t (transient []) xs xs]
    (if (seq xs) (recur (conj! t (first xs)) (rest xs)) (persistent! t))))
(defn l-fill-local [] (let [a (byte-array 4)] (Arrays/fill a (byte 1)) (vec a)))

;; decisions of 2026-12-22
(defn d-nonce [i]                         ; Q22: arrays are values, so a new one is pure
  (let [n (byte-array 12)]
    (doseq [j (range 8)] (aset-byte n (- 11 j) (unchecked-byte (bit-shift-right i (* 8 j)))))
    n))
(defn d-aget [^bytes bs] (aget bs 0))      ; Q20: reading an argument is pure
(defn d-format [x] (format "%.2f" x))      ; Q18: the default locale, :state/read
(defn d-format-hex [bs] (apply str (map #(format "%02x" %) bs))) ; a locale-free literal: pure
(defn d-format-upper [s] (format "%S" s))  ; upper-cases by locale
(defn d-format-arg [f x] (format f x))     ; not a literal
(defn d-format-threaded [x] (-> x (format "abc"))) ; x is the format string
(defn d-format-last [x] (->> x (format "%s!")))
(defn d-string-format [x] (String/format "%d" (into-array Object [x]))) ; the default locale too
(defn d-string-value-of [x] (String/valueOf x)) ; the rest of String stays pure
(defn d-new-atom [] (atom 0))              ; Q4/Q13: :state/new and :concurrency
(defn d-local-atom [] (let [a (atom 0)] (swap! a inc) @a)) ; Q17: no :state/new, the writes stay
(defn d-closure-atom [] (let [a (atom 0)] (fn [] (swap! a inc)))) ; leaves through the closure
(defn d-returned-transient [] (transient []))
(defn d-hash [x] (hash x))                 ; Q7: :nondet/run
(defn d-re-find-1 [m] (re-find m))         ; Q12: one argument advances a Matcher
(defn d-re-find-2 [s] (re-find #"a" s))    ; two arguments: pure
(defn d-inner-defn [] (defn made-at-run-time [] 1)) ; defines at run time
(defn d-unlisted [x] (clojure.core/no-such-fn x))   ; not in the table: unknown

;; a record field named type doesn't make clojure.core/type a parameter elsewhere
(defrecord Rec [type])
(defn s-core-type [xs] (mapv (comp str type) xs))
