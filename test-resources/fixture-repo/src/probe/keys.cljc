(ns probe.keys
  "Cases for the map keys a function reads and adds (clj-codegraph.mapkeys)."
  (:require [clojure.string :as str]
            [clojure.set :as u]))

(defn authorize [{:keys [roles] :user/keys [id] :as req}]
  (and id (contains? roles :admin) (:session req)))
(defn enrich [session ttl]
  (assoc session :session/expires ttl ::seen true))
(defn lookups [m]
  [(:a m) (get m :b) (:c m 0) (get m "s") (get-in m [:d :e]) (-> m :f :g)])
(defn nested [req]
  (let [{:keys [user] {:keys [port] :or {port 80}} :server} req
        nm (:name user)]
    [(str/trim nm) port]))
(defn own-key [m]
  (let [m (assoc m :tmp 1)] (+ (:tmp m) (:n m))))
(defn counted [m] (-> m (update :hits (fnil inc 0)) (update-in [:by :day] conj 1) (assoc-in [:x :y] 2)))
(defn branchy [m flag] (:z (if flag (assoc m :z 1) m)))
(defn passes [req] (if (:ok req) (authorize req) (enrich req 10)))
(defn incomplete [m k] [(get m k) (select-keys m [:p]) (:q m)])
(defn arities ([m] (:one m)) ([m n] (assoc m :two n)))
(defn in-atom [state] (swap! state assoc :last 1) (:first @state))
(defn others [xs] (map (fn [x] (:id x)) xs))
(defn aliased [m] [(::u/k m) (::own m)])
(defn no-maps [x] (inc x))
(defn cased [x] (case x (:a :b) 1 2))
(defn kwargs [x & {:keys [deep] :or {deep 1}}] [x deep])
(defn per-lang [m] #?(:clj (:jvm m) :cljs (:js m)))
(defn js-names [m] #?(:cljs (clj->js (assoc m :n (js-keys m))) :clj m))
(defn js-unlisted [] #?(:cljs (cljs.core/no-such-fn) :clj nil))
(def as-value (fn [m] (:v m)))
(defmulti dispatched :type)
(defmethod dispatched [:a :b] [m] (:mm m))
(defn built [a] (cond-> {} a (assoc :a a)))
