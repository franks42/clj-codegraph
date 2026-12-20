(ns fx.typed
  (:require [malli.core :as m]))

(defn ^String greet [^String who] (str "hi " who))

(defn add [a b] (+ (inc a) b))

(defn clamp
  ([x] (clamp x 0 10))
  ([x lo hi] {:pre [(<= lo hi)]} (max lo (min hi x))))

(defn sq {:malli/schema [:=> [:cat :int] :int]} [n] (* n n))

(defn half [n] (/ n 2))
(m/=> half [:=> [:cat number?] number?])
