(ns clj-codegraph.results
  "Which calls have their value thrown away? (swap! a inc) returns the atom's new value,
  so a function that uses it depends on the atom's state; (do (swap! a inc) :ok) doesn't
  (P1-b of docs/design/klara-lessons.md, Frank 2026-12-23).

  Works on one top-level form (edamame, with locations). A value counts as thrown away
  only where that is certain: before the last form of a body, in the body of doseq,
  dotimes or while, in finally, or bound to _ in a let. The last form of a body, and the
  branches of if, cond and so on, share the fate of the form around them. Everything else
  counts as used: arguments, tests, what a function returns, and anything inside a macro
  not listed here."
  (:require [clj-codegraph.fresh :as fresh]))

(def ^:private let-like
  #{"let" "let*" "loop" "loop*" "binding" "with-open" "with-redefs" "with-local-vars"
    "when-let" "when-some" "when-first"})

(def ^:private body-discarded #{"doseq" "dotimes"})

(defn- core-head
  "The name of a call's head when it's unqualified or from clojure.core, else nil."
  [x]
  (when (and (seq? x) (symbol? (first x)) (contains? #{nil "clojure.core" "cljs.core"} (namespace (first x))))
    (name (first x))))

(defn discarded-calls
  "#{[row col]} of the calls in form whose value is thrown away."
  [form]
  (let [out (volatile! #{})]
    (letfn [(used [xs] (run! #(ev % false) xs))
            (gone [xs] (run! #(ev % true) xs))
            (body [forms d?] (gone (butlast forms)) (when (seq forms) (ev (last forms) d?)))
            (bindings [v] (doseq [[b init] (partition-all 2 v)] (ev init (= '_ b))))
            (ev [x d?]
              (cond
                (seq? x) (do (when d?
                               (let [{:keys [row col]} (meta x)] (when row (vswap! out conj [row col]))))
                             (ev-seq x d?))
                (reader-conditional? x) (run! #(ev % d?) (take-nth 2 (rest (:form x))))
                (map? x) (used (concat (keys x) (vals x)))
                (coll? x) (used x)))
            (ev-seq [x d?]
              (let [h (core-head x) args (rest x)]
                (cond
                  (nil? h) (used x)
                  (#{"quote" "defmacro"} h) nil
                  (= "do" h) (body args d?)
                  (and (let-like h) (vector? (first args))) (do (bindings (first args)) (body (rest args) d?))
                  (and (#{"if-let" "if-some"} h) (vector? (first args)))
                  (do (bindings (first args)) (run! #(ev % d?) (rest args)))
                  (and (body-discarded h) (vector? (first args))) (do (used (first args)) (gone (rest args)))
                  (= "while" h) (do (used (take 1 args)) (gone (rest args)))
                  (#{"when" "when-not" "locking"} h) (do (used (take 1 args)) (body (rest args) d?))
                  (#{"dosync" "io!"} h) (body args d?)
                  (#{"if" "if-not"} h) (do (used (take 1 args)) (run! #(ev % d?) (rest args)))
                  (= "cond" h) (doseq [[t e] (partition-all 2 args)] (ev t false) (ev e d?))
                  (= "case" h) (do (used (take 1 args))
                                   (doseq [clause (partition-all 2 (rest args))] (ev (last clause) d?)))
                  (#{"and" "or"} h) (do (used (butlast args)) (when (seq args) (ev (last args) d?)))
                  (= "try" h) (let [clause? #(#{"catch" "finally"} (core-head %))]
                                (body (remove clause? args) d?)
                                (doseq [c (filter clause? args)]
                                  (if (= "finally" (core-head c)) (gone (rest c)) (body (drop 3 c) d?))))
                  (= "defmethod" h) (body (drop 4 x) false)
                  (#{"fn" "fn*" "defn" "defn-" "bound-fn"} h)
                  (let [arities (fresh/fn-arities x)]
                    (if (seq arities)
                      (doseq [[_ forms] arities] (body forms false))
                      (used args)))
                  :else (used args))))]
      (ev form false))
    @out))
