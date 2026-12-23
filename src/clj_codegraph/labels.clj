(ns clj-codegraph.labels
  "The data dictionary (resources/labels.edn): what every label we show means."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]))

(def groups (delay (edn/read-string (slurp (io/resource "labels.edn")))))

(def ^:private by-id (delay (into {} (map (juxt :id identity)) (mapcat :labels @groups))))

(defn label [id] (get @by-id id))

(defn label-name [id] (or (:name (label id)) (str id)))

(defn explain
  "The definition in one text, for a hover: what it means, what it doesn't, an example."
  [id]
  (when-let [{:keys [means eg] no :not} (label id)]
    (str/join "\n" (remove nil? [means no (when eg (str "Example: " eg))]))))

(defn anchor [id] (str/replace (subs (str id) 1) #"[^\w-]" "-"))
