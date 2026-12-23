;; Runs inside the recorded project's own JVM, in a scratch copy (bin/cg-record): only
;; Clojure itself may be used here. Reads its orders from the EDN file named by the system
;; property cg.record, runs an expression and writes which functions it went through.
;;
;; Every function of the project, and every library function the project calls, is wrapped.
;; A wrapped call notes the project's part of the call stack. The stack is what shows the
;; code that can't be wrapped: closures and protocol methods, with their line numbers.
;; Arguments and results are never recorded: they may be secrets.
(ns cg-recorder
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.lang StackWalker StackWalker$StackFrame]))

(def recording? (atom false))
(def events (java.util.concurrent.ConcurrentLinkedQueue.))
(def counted (java.util.concurrent.atomic.AtomicLong.))
(def orders (edn/read-string (slurp (System/getProperty "cg.record"))))
(def project-nss (set (map #(munge (str %)) (:nss orders))))

(defn- class-ns
  "The munged namespace a class comes from: a$b and a$b$fn__1 → a; a record a.B → a."
  [^String c]
  (let [i (.indexOf c "$")]
    (if (neg? i)
      (let [d (.lastIndexOf c ".")] (if (pos? d) (subs c 0 d) c))
      (let [n (subs c 0 i)]
        (if (project-nss n) n (let [d (.lastIndexOf n ".")] (if (pos? d) (subs n 0 d) n)))))))

(defn- project-class? [c] (contains? project-nss (class-ns c)))
(defn- wrapper-class? [^String c] (.startsWith c "cg_recorder$wrapped"))
(defn- plumbing? [^String c]
  (or (.startsWith c "cg_recorder") (.startsWith c "clojure.") (.startsWith c "java.") (.startsWith c "jdk.")))

(defn- stack
  "Frames of this thread, innermost first: [class method line]."
  []
  (.walk (StackWalker/getInstance)
         (reify java.util.function.Function
           (apply [_ s]
             (mapv (fn [^StackWalker$StackFrame f] [(.getClassName f) (.getMethodName f) (.getLineNumber f)])
                   (iterator-seq (.iterator ^java.util.stream.Stream s)))))))

(defn- note! [sym lib?]
  (let [frames (stack)
        caller (first (remove #(plumbing? (first %)) frames))]
    ;; a library's calls to itself aren't the project's story
    (when (or (not lib?) (and caller (project-class? (first caller))))
      (if (> (.incrementAndGet ^java.util.concurrent.atomic.AtomicLong counted) (:max-events orders))
        (reset! recording? false)
        (.add ^java.util.concurrent.ConcurrentLinkedQueue events
              {:var sym :lib? lib? :thread (.threadId (Thread/currentThread))
               ;; outermost first; :call marks where a wrapped function was entered
               :frames (vec (reverse (rest (keep (fn [[c :as f]] (cond (wrapper-class? c) :call (project-class? c) f))
                                                 frames))))})))))

(defn- wrapped [f sym lib?]
  (fn [& args]
    (when @recording? (note! sym lib?))
    (apply f args)))

(defn- takes-primitives?
  "A function with ^long or ^double arguments is called in a way a wrapper can't stand in for."
  [f]
  (some #(re-matches #"clojure\.lang\.IFn\$[OLD]+" (.getName ^Class %)) (.getInterfaces (class f))))

(defn- wrap!
  "Wraps v; returns its symbol and the class of its function, or nil if it can't be wrapped."
  [^clojure.lang.Var v lib?]
  (let [m (meta v) f (when (bound? v) (.getRawRoot v))]
    (when (and (fn? f) (not (:macro m)) (not (:dynamic m)) (not (:protocol m)) (not (takes-primitives? f)))
      (alter-var-root v (constantly (wrapped f (symbol v) lib?)))
      [(symbol v) (.getName (class f))])))

(defn- requires [text]
  (->> (tree-seq coll? seq (read-string (str "[" text "\n]")))
       (keep #(when (and (symbol? %) (namespace %)) (symbol (namespace %))))
       distinct))

(defn- load-if-there [n]
  (when-not (find-ns n)
    (when (or (io/resource (str (str/replace (munge (str n)) "." "/") ".clj"))
              (io/resource (str (str/replace (munge (str n)) "." "/") ".cljc")))
      (require n))))

(defn- main []
  (let [{:keys [nss libs setup expr out]} orders
        _ (run! load-if-there (concat (requires (str setup)) (requires expr)))
        result (binding [*ns* (create-ns 'cg-recorder.run)]
                 (refer 'clojure.core)
                 (when setup (load-string setup))
                 (let [thunk (load-string (str "(fn [] " expr "\n)"))
                       vars (into {} (concat (for [n nss :when (find-ns n) [_ v] (ns-interns n) :let [w (wrap! v false)] :when w] w)
                                             (for [l libs :let [v (some-> (find-ns (symbol (namespace l))) (ns-resolve (symbol (name l))))
                                                                w (when (var? v) (wrap! v true))] :when w] w)))
                       _ (reset! recording? true)
                       r (try (let [x (thunk)]
                                (when (seq? x) (dorun x)) ; a lazy result: do the work
                                {:result-type (some-> x class .getName)})
                              (catch Throwable t {:threw (.getName (class t)) :message (ex-message t)}))]
                   (reset! recording? false)
                   (assoc r :vars vars)))]
    (spit out (pr-str (assoc result
                             :main-thread (.threadId (Thread/currentThread))
                             :truncated? (> (.get ^java.util.concurrent.atomic.AtomicLong counted) (:max-events orders))
                             :events (vec events))))
    (flush)
    (shutdown-agents)
    (System/exit 0)))

(main)
