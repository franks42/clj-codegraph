(ns audit
  "False-pure audit: pure-view vars whose source contains effect-suggesting tokens."
  (:require [effects :as fx]
            [handcheck :as hc]
            [clojure.string :as str]))

(def suspicious
  [#"@\w" #"\(\S+!" #"\(\.\S" #"\(\S+\.\s" #"System/" #"Thread" #"\bbinding\b" #"\bfuture\b" #"\bslurp\b" #"\bspit\b"
   #"\bprintln\b" #"\bderef\b" #"\beval\b" #"\brequire\b" #"\bsh\b" #"\bshell\b" #"/exists" #"Runtime"])

(defn -main [repo & paths]
  (let [{:keys [m res]} (fx/run repo paths)
        defs (->> (get-in m [:a :var-definitions])
                  (remove #((:test-ns? m) (:ns %)))
                  (remove #((:macro? m) (fx/vfqn (:file->ns m) (:filename %) (:ns %) (:name %)))))
        pure (filter #(= :pure (fx/view (get-in res [[:var (fx/vfqn (:file->ns m) (:filename %) (:ns %) (:name %))] :effects]))) defs)
        hits (for [d pure
                   :let [src (hc/source-of d)
                         ;; drop docstrings/comments crudely: only lines not starting with ; or "
                         code (str/join "\n" (remove #(re-find #"^\s*(;|\")" %) (str/split-lines src)))
                         found (filter #(re-find % code) suspicious)]
                   :when (seq found)]
               [d found])]
    (println "pure vars:" (count pure) "| with suspicious tokens:" (count hits))
    (doseq [[d found] hits]
      (println (format "\n### %s/%s  tokens=%s" (:ns d) (:name d) (vec (map str found))))
      (println (hc/source-of d)))))
