;; Evidence for the walks through hybrid-flightdeck-noise (docs/design/walk-trial/).
;; Runs the handshake in memory, with throwaway keys, and prints as EDN:
;;   - for each side, its state after every operation: a fingerprint of the transcript
;;     hash h, and which key it has. Keys themselves are never printed; two sides have
;;     the same key if it encrypts a fixed message to the same bytes;
;;   - the functions of hfn.core it went through;
;;   - whether each claim in the walks holds.
;;
;; Usage, in the project's directory (it runs the project's code, and writes nothing):
;;   bb ../clj-codegraph/tools/walks/kknoss.clj
(require '[clojure.pprint :as pp] '[hfn.core :as h] '[hfn.flightdeck :as fd] '[nacljc.core :as na])

(defn hex [bs] (apply str (map #(format "%02x" %) bs)))
(defn utf8 [s] (.getBytes ^String s "UTF-8"))
(defn text [bs] (String. ^bytes bs "UTF-8"))
(defn failure "The :type of what (f) throws, or nil." [f]
  (try (f) nil (catch clojure.lang.ExceptionInfo e (:type (ex-data e)))))

(def who (atom nil))      ; whose turn it is
(def states (atom {}))    ; side → [{:op :h :k}]
(def order (atom []))     ; functions, first call first

(defn- same-key-mark [k]
  (let [bo (fd/bo k)] (try (hex (fd/encrypt! bo (byte-array 4) nil)) (finally (fd/destroy! bo)))))

(def ^:private raw-hash @#'h/get-hash)
(defn- note! [op sym]
  (swap! states update @who (fnil conj [])
         {:op op :h (subs (hex (raw-hash sym)) 0 6) :k (some-> (:k @sym) same-key-mark)}))

(doseq [[nm v] (ns-interns 'hfn.core)
        :when (and (fn? @v) (not (:macro (meta v))))
        :let [f @v]]
  (alter-var-root v (constantly
                     (fn [& args]
                       (when @who (swap! order #(if (some #{(symbol "hfn.core" (str nm))} %) % (conj % (symbol "hfn.core" (str nm))))))
                       (let [r (apply f args)]
                         (when (and @who ('#{mix-hash! mix-key!} nm)) (note! (keyword (subs (str nm) 0 (dec (count (str nm))))) (first args)))
                         r)))))

(defmacro as [side & body] `(do (reset! who ~side) (try ~@body (finally (reset! who nil)))))

(defn numbered
  "Give the keys numbers in the order in which they first appear, Bob's first: 1, 2, 3."
  [m]
  (let [ks (vec (distinct (keep :k (mapcat val (sort-by #(not= :bob (key %)) m)))))]
    (update-vals m (fn [xs] (mapv (fn [{:keys [k] :as x}] (cond-> (dissoc x :k) k (assoc :key (inc (.indexOf ks k))))) xs)))))

(defn recorded! [f]
  (reset! states {}) (reset! order [])
  (let [r (f)] (assoc r :order @order :states (numbered @states))))

(def alice (h/keypair)) (def bob (h/keypair)) (def mallory (h/keypair))
(defn initiator [me peer] (h/init :initiator (assoc me :peer-pk (:pk peer))))
(defn responder [me peer] (h/init :responder (assoc me :peer-pk (:pk peer))))
(defn split-noted! [side hs]
  (as side (let [s (h/split! hs)]
             (swap! states update side conj {:op :split :h (subs (hex (:h s)) 0 6) :session true}) s)))

(def handshake
  (recorded!
   #(let [a (as :alice (initiator alice bob)) b (as :bob (responder bob alice))
          m1 (as :alice (h/write-message1! a (utf8 "pay the plumber 100")))
          p1 (as :bob (h/read-message1! b m1))
          m2 (as :bob (h/write-message2! b (utf8 "hello Alice")))
          p2 (as :alice (h/read-message2! a m2))
          sa (split-noted! :alice a) sb (split-noted! :bob b)
          t1 (as :alice (h/session-encrypt! sa (utf8 "yes, it's me")))
          t  (as :bob (h/session-decrypt! sb t1))]
      {:m1 m1 :m2 m2 :read [(text p1) (text p2) (text t)]})))

(def forged-order "Alice says: pay Mallory 1000")
(def forgery
  (recorded!
   #(let [m (as :mallory (h/init :initiator {:pk (:pk alice) :sk (byte-array 32) :peer-pk (:pk bob)}))
          b (as :bob (responder bob alice))
          m1 (as :mallory (h/write-message1! m (utf8 forged-order)))
          p1 (as :bob (h/read-message1! b m1))
          m2 (as :bob (h/write-message2! b (utf8 "hello Alice")))
          failed (as :mallory (failure (fn [] (h/read-message2! m m2))))
          no-split (failure (fn [] (h/split! m)))
          sb (split-noted! :bob b)
          guess (as :bob (failure (fn [] (h/session-decrypt! sb (na/random-bytes 50)))))]
      {:read (text p1) :failed failed :no-split no-split :guess guess})))

(defn flip [bs i] (let [out (aclone ^bytes bs)] (aset-byte out i (unchecked-byte (bit-xor 1 (aget out i)))) out))
(defn replace-at [bs i part] (let [out (aclone ^bytes bs)] (System/arraycopy part 0 out i (alength ^bytes part)) out))
(def auth-failed ::fd/auth-failed)
(def ops (fn [run side] (mapv #(dissoc % :op) (get-in run [:states side]))))

(defn get-hash* [sym] (subs (hex (raw-hash sym)) 0 6))
(def claims
  (let [{:keys [m1 m2]} handshake
        a (ops handshake :alice) b (ops handshake :bob) m (ops forgery :mallory) fb (ops forgery :bob)
        ss (fn [ct] (let [x (na/xwing-decapsulate (:sk bob) ct)]
                      (try (same-key-mark x) (finally (na/secret-destroy! x)))))
        {ct :ciphertext s0 :shared-secret} (na/xwing-encapsulate (:pk bob))]
    (array-map
     "both sides go through the same 12 states, and split to the same session"
     (and (= 13 (count a)) (= a b) (= ["pay the plumber 100" "hello Alice" "yes, it's me"] (:read handshake)))
     "three different keys, one after each exchange"
     (= [nil 1 2 3] (distinct (map :key (butlast a))))
     "sizes: message 1 is 2368 bytes plus payload, message 2 is 2304 plus payload"
     (= [(+ 2368 19) (+ 2304 11)] [(count m1) (count m2)])
     "starting takes only public keys: Mallory gets the same fingerprint as Bob"
     (= (take 3 m) (take 3 fb))
     "Bob accepts a forged message 1, and shares keys 1 and 2 with Mallory"
     (and (= forged-order (:read forgery)) (= (take 10 m) (take 10 fb)) (= [1 2] (distinct (keep :key (take 10 fb)))))
     "Mallory can't get key 3, read message 2, get session keys, or guess a message"
     (and (not= (:key (nth m 10)) (:key (nth fb 10)))
          (= [auth-failed ::h/out-of-order auth-failed] ((juxt :failed :no-split :guess) forgery)))
     "somebody without Bob's secret key can't read message 1"
     (= auth-failed (failure #(h/read-message1! (h/init :responder {:pk (:pk bob) :sk (byte-array 32) :peer-pk (:pk alice)}) m1)))
     "a recorded message 1 is accepted again"
     (= "pay the plumber 100" (text (h/read-message1! (responder bob alice) m1)))
     "both long-term keys and a recording aren't enough for message 2: it takes the one-time key"
     (let [spy (initiator alice bob)] (h/write-message1! spy (utf8 "x")) (= auth-failed (failure #(h/read-message2! spy m2))))
     "a one-time key of Mallory's plus Alice's long-term key does open message 2"
     (let [x (initiator alice bob) y (responder bob alice)]
       (h/read-message1! y (h/write-message1! x (utf8 "x")))
       (= "hi" (text (h/read-message2! x (h/write-message2! y (utf8 "hi"))))))
     "Mallory swaps the one-time key in message 1, the box for Bob, or the sealed text: Bob refuses"
     (let [own (:pk (h/keypair)), box (:ciphertext (na/xwing-encapsulate (:pk bob)))]
       (= (repeat 3 auth-failed)
          (map #(failure (fn [] (h/read-message1! (responder bob alice) %)))
               [(replace-at m1 0 own) (replace-at m1 1216 box) (flip m1 2340)])))
     "Mallory swaps either box in message 2, the sealed text, or sends an old message 2: Alice refuses"
     (let [box (fn [who] (:ciphertext (na/xwing-encapsulate (:pk who))))
           refused? (fn [change]
                      (let [x (initiator alice bob) y (responder bob alice)]
                        (h/read-message1! y (h/write-message1! x (utf8 "x")))
                        (failure (fn [] (h/read-message2! x (change (h/write-message2! y (utf8 "hi"))))))))]
       (= (repeat 4 auth-failed)
          (map refused? [#(replace-at % 0 (box alice)) #(replace-at % 1120 (box alice)) #(flip % 2280) (constantly m2)])))
     "Mallory writes a whole message 2 without secret-1: Alice refuses. With secret-1 it would work"
     (let [attempt (fn [secret-1-of] ; a fresh conversation, and an answer made for exactly that one
                     (let [x (initiator alice bob) m1 (h/write-message1! x (utf8 "x")) sym (#'h/init-symmetric)
                           part (fn [from to] (java.util.Arrays/copyOfRange ^bytes m1 (int from) (int to)))
                           eph-pk (part 0 1216) box-1 (part 1216 2336)
                           box-2 (na/xwing-encapsulate eph-pk) box-3 (na/xwing-encapsulate (:pk alice))
                           m2 (try
                                (doseq [k [(:pk alice) (:pk bob)]] (#'h/mix-hash! sym k :premsg))
                                (doseq [p [eph-pk box-1]] (#'h/mix-hash! sym p :msg))
                                (#'h/mix-key! sym (secret-1-of box-1))
                                (doseq [p [(part 2336 (count m1)) (:ciphertext box-2)]] (#'h/mix-hash! sym p :msg))
                                (#'h/mix-key! sym (:shared-secret box-2))
                                (let [c3 (#'h/encrypt-and-hash! sym (:ciphertext box-3))]
                                  (#'h/mix-key! sym (:shared-secret box-3))
                                  (#'h/concat-bytes (:ciphertext box-2) c3 (#'h/encrypt-and-hash! sym (utf8 "I'm Bob"))))
                                (finally (#'h/wipe-symmetric! sym)))]
                       (try (text (h/read-message2! x m2)) (catch clojure.lang.ExceptionInfo e (:type (ex-data e))))))]
       (= ["I'm Bob" auth-failed auth-failed]
          [(attempt #(na/xwing-decapsulate (:sk bob) %))
           (attempt (fn [_] (na/random-bytes 32)))
           (attempt #(na/xwing-decapsulate (:sk mallory) %))]))
     "Mallory changes or repeats Alice's last message: Bob refuses, and the real one still works"
     (let [x (initiator alice bob) y (responder bob alice)
           _ (h/read-message1! y (h/write-message1! x (utf8 "x")))
           _ (h/read-message2! x (h/write-message2! y (utf8 "hi")))
           sx (h/split! x) sy (h/split! y) t (h/session-encrypt! sx (utf8 "me"))]
       (= [auth-failed "me" auth-failed]
          [(failure #(h/session-decrypt! sy (flip t 0))) (text (h/session-decrypt! sy t)) (failure #(h/session-decrypt! sy t))]))
     "a lost or damaged message stops only its own direction, and sending the same one again repairs it"
     (let [x (initiator alice bob) y (responder bob alice)
           _ (h/read-message1! y (h/write-message1! x (utf8 "x")))
           _ (h/read-message2! x (h/write-message2! y (utf8 "hi")))
           sx (h/split! x) sy (h/split! y)
           [t1 t2 t3] (mapv #(h/session-encrypt! sx (utf8 %)) ["one" "two" "three"])
           open (fn [s t] (try (text (h/session-decrypt! s t)) (catch clojure.lang.ExceptionInfo e (:type (ex-data e)))))]
       (= ["one" auth-failed auth-failed "hello" "two" "three"]
          [(open sy t1) (open sy t3) (open sy (flip t2 0)) (open sx (h/session-encrypt! sy (utf8 "hello"))) (open sy t2) (open sy t3)]))
     "a text sealed again instead of the lost message doesn't open"
     (let [x (initiator alice bob) y (responder bob alice)
           _ (h/read-message1! y (h/write-message1! x (utf8 "x")))
           _ (h/read-message2! x (h/write-message2! y (utf8 "hi")))
           sx (h/split! x) sy (h/split! y)]
       (h/session-encrypt! sx (utf8 "one"))
       (= auth-failed (failure #(h/session-decrypt! sy (h/session-encrypt! sx (utf8 "one"))))))
     "a damaged handshake message ends that handshake: the good one is refused too, and a new Bob opens it"
     (let [y (responder bob alice)]
       (= [auth-failed ::h/out-of-order "pay the plumber 100"]
          [(failure #(h/read-message1! y (flip m1 5))) (failure #(h/read-message1! y m1)) (text (h/read-message1! (responder bob alice) m1))]))
     "with the wrong public key for Bob, Alice completes the exchange with the wrong person"
     (let [x (initiator alice mallory) y (responder mallory alice)] ; Alice was told that this key is Bob's
       (h/read-message1! y (h/write-message1! x (utf8 "x")))
       (h/read-message2! x (h/write-message2! y (utf8 "it's me, Bob")))
       (= "ok" (text (h/session-decrypt! (h/split! y) (h/session-encrypt! (h/split! x) (utf8 "ok"))))))
     "the last key needs all three secrets: with any one of them different, it's another key"
     (let [last-key (fn [secrets]
                      (let [sym (#'h/init-symmetric)]
                        (try (doseq [s secrets] (#'h/mix-key! sym s)) (same-key-mark (:k @sym))
                             (finally (#'h/wipe-symmetric! sym)))))
           secrets (vec (repeatedly 3 #(na/random-bytes 32)))
           right (last-key secrets)]
       (and (= right (last-key secrets))
            (every? #(not= right (last-key (assoc secrets % (na/random-bytes 32)))) (range 3))))
     "the fingerprint has no secrets in it: a listener gets the same one from the public keys and the messages"
     (let [sym (#'h/init-symmetric) part (fn [bs from to] (java.util.Arrays/copyOfRange ^bytes bs (int from) (int to)))
           before (get-hash* sym)]
       (try
         (doseq [k [(:pk alice) (:pk bob)]] (#'h/mix-hash! sym k :premsg))
         (doseq [[m cuts] [[m1 [0 1216 2336]] [m2 [0 1120 2272]]], [from to] (partition 2 1 (conj cuts (count m)))]
           (#'h/mix-hash! sym (part m from to) :msg))
         (and (not= before (get-hash* sym)) (= (:h (last a)) (get-hash* sym)))
         (finally (#'h/wipe-symmetric! sym))))
     "a Bob who expects somebody else can't open Alice's first letter"
     (= auth-failed (failure #(h/read-message1! (responder bob mallory) m1)))
     "a changed bit in either half of an X-Wing box gives another secret, not an error"
     (let [right (same-key-mark s0)] (and (= right (ss ct)) (not= right (ss (flip ct 10))) (not= right (ss (flip ct 1100)))
                                          (not= (ss (flip ct 10)) (ss (flip ct 1100))))))))

(pp/pprint {:handshake (select-keys handshake [:order :states])
            :forgery (select-keys forgery [:order :states])
            :claims claims})
(System/exit (if (every? true? (vals claims)) 0 1))
