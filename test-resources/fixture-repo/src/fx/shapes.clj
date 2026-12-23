(ns fx.shapes)
(defmulti shape :type)
(defmethod shape :a [m] (:a m))
