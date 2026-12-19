(ns clj-codegraph.test-util
  "Temporary git repos and databases for tests."
  (:require [clojure.java.io :as io]
            [clojure.java.shell :as sh])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn temp-dir [prefix]
  (str (Files/createTempDirectory prefix (make-array FileAttribute 0))))

(defn delete-tree [dir]
  (doseq [f (reverse (file-seq (io/file dir)))] (io/delete-file f true)))

(defn git! [dir & args]
  (let [{:keys [exit err out]} (apply sh/sh "git" "-c" "user.name=test" "-c" "user.email=test@example.invalid"
                                      "-c" "commit.gpgsign=false" (concat args [:dir dir]))]
    (when-not (zero? exit) (throw (ex-info (str "git failed: " err) {:args args})))
    out))

(defn fixture-repo
  "A fresh git repo with the fixture files committed. Returns its path."
  []
  (let [dir (temp-dir "cg-fixture")
        src (io/file "test-resources/fixture-repo")]
    (doseq [f (file-seq src) :when (.isFile f)]
      (let [rel (subs (.getPath f) (inc (count (.getPath src))))
            dest (io/file dir rel)]
        (io/make-parents dest)
        (io/copy f dest)))
    (git! dir "init" "-q")
    (git! dir "add" "-A")
    (git! dir "commit" "-q" "-m" "fixture")
    dir))
