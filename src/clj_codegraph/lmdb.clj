(ns clj-codegraph.lmdb
  "Keeps databases on macOS out of each other's way.

  LMDB there locks writes with System V semaphores. Their key is made from the lock
  file's device and the last 16 bits of its inode number, so two unrelated databases
  can get the same semaphores. The one that closes first deletes them, and then every
  write to the other fails with \"Invalid argument\" until it is opened again.
  A new database therefore gets a lock file whose key nobody uses.
  See docs/design/notes.md, \"A test run can break the daemon's database connection\"."
  (:require [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [taoensso.trove :as log])
  (:import [java.io File]
           [java.nio.file Files LinkOption]))

(def mac? (str/starts-with? (System/getProperty "os.name") "Mac"))

(defn- unix-attr [^File f k]
  (Files/getAttribute (.toPath f) (str "unix:" k) (make-array LinkOption 0)))

(defn sem-key
  "The semaphore key LMDB uses for a lock file, as ipcs prints it: ftok(file, 'M')."
  [f]
  (let [f (io/file f)]
    (format "0x4d%02x%04x" (bit-and (long (unix-attr f "dev")) 0xff) (bit-and (long (unix-attr f "ino")) 0xffff))))

(defn keys-in-use
  "The keys of all System V semaphores on this computer, whichever program made them."
  []
  (set (re-seq #"0x[0-9a-f]{8}" (:out (shell/sh "ipcs" "-s")))))

(defn new-lock-file!
  "Create dir/lock.mdb with a key for which (taken? key) is false. Files with a taken key
  are kept until the end, because a deleted file's inode could come right back."
  [dir taken?]
  (let [lock (io/file dir "lock.mdb")]
    (loop [set-aside []]
      (.createNewFile lock)
      (if (and (taken? (sem-key lock)) (< (count set-aside) 20))
        (let [f (io/file dir (str "lock.mdb.taken-" (count set-aside)))]
          (.renameTo lock f)
          (recur (conj set-aside f)))
        (run! #(.delete ^File %) set-aside)))))

(defn prepare!
  "Call before opening the database in dir. Does something only for a new database on
  macOS. If it fails, LMDB makes its own lock file, as before. Returns dir."
  [dir]
  (when (and mac? (not (.exists (io/file dir "lock.mdb"))))
    (try
      (.mkdirs (io/file dir))
      (new-lock-file! dir (keys-in-use))
      (catch Exception e
        (log/log! {:level :warn :id ::prepare-failed :data {:dir (str dir) :error (ex-message e)}}))))
  dir)
