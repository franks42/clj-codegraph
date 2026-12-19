(ns fx.plat
  (:require [fx.util :as u]))
(defn now [] #?(:clj (System/currentTimeMillis) :cljs (js/Date.now)))
(defn both [x] (u/helper x))
(defn only-clj [] #?(:clj (slurp "f") :cljs nil))
