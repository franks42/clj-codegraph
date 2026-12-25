;; Evidence for the walk "How two keys make one secret" (docs/design/walk-trial/).
;; Runs X25519 in memory with throwaway keys and prints as EDN whether each claim in the
;; walk holds, and which functions of the X-Wing rebuild it went through. Never prints keys.
;; "Can't be computed" is only as strong as what is tried here: every X25519 combination of
;; the keys the attacker has. That nothing else works is the assumption X25519 rests on.
;;
;; Usage, in the directory of hybrid-flightdeck-noise (writes nothing):
;;   bb ../clj-codegraph/tools/walks/dh.clj
(require '[clojure.pprint :as pp] '[nacljc.core :as na] '[hfn.xwing-rebuild :as xw])

(defn pair [] (let [sk (na/random-bytes 32)] {:priv sk :pub (na/x25519-public-key sk)}))
(defn dh [mine theirs] (vec (na/x25519 (:priv mine) (:pub theirs))))
(def alice (pair)) (def bob (pair)) (def mallory (pair))
(def eph-alice (pair)) (def eph-alice-2 (pair)) (def eph-bob (pair))

(def static (dh alice bob))
(def eph (dh eph-alice bob))
(def both-eph (dh eph-alice eph-bob))

(defn found?
  "Does any combination of these private keys and all public keys seen give the secret?"
  [secret privates publics]
  (boolean (some #{secret} (for [a privates p publics] (dh a p)))))
(def seen "every public key, long-term or recorded on the network" [alice bob eph-alice eph-bob])

(defn pow-mod [b e m] (reduce (fn [x _] (mod (* x b) m)) 1 (range e)))

;; the X25519 half of a box: which key pair is in it, and does DH open it?
(def order (atom []))
(doseq [v [#'xw/encapsulate-with #'xw/decapsulate] :let [f @v s (symbol v)]]
  (alter-var-root v (constantly (fn [& args] (swap! order #(if (some #{s} %) % (conj % s))) (apply f args)))))
(defn tail [bs n] (vec (take-last n bs)))
(def seed (na/random-bytes 32))
(def box-pair (pair))
(def box (xw/encapsulate-with (xw/public-key seed) [(na/random-bytes 32) (:priv box-pair)]))
(def opened (xw/decapsulate seed (:ciphertext box)))
(def sodium-opened (na/xwing-decapsulate seed (:ciphertext box)))
(def seed-x25519-pub (byte-array (tail (xw/public-key seed) 32)))

(def claims
  (array-map
   "toy numbers: 5^6 mod 23 = 8, 5^15 mod 23 = 19, and both sides get 2"
   (= [8 19 2 2] [(pow-mod 5 6 23) (pow-mod 5 15 23) (pow-mod 19 6 23) (pow-mod 8 15 23)])
   "long-term keys: both sides compute the same secret" (= static (dh bob alice))
   "a public key that wasn't computed from the private key gives two different secrets"
   (not= (dh alice bob) (dh bob (assoc alice :pub (:pub mallory))))
   "long-term keys: the same secret every time" (= static (dh alice bob) (dh bob alice))
   "Alice ephemeral: both sides compute the same secret" (= eph (dh bob eph-alice))
   "Alice ephemeral: another pair gives another secret" (not= eph (dh eph-alice-2 bob))
   "long-term keys: priv-key-alice alone finds the secret, and so does priv-key-bob"
   (and (found? static [alice] seen) (found? static [bob] seen))
   "Alice ephemeral: priv-key-alice doesn't find the secret" (not (found? eph [alice] seen))
   "Alice ephemeral: priv-key-bob finds it from a recording" (found? eph [bob] seen)
   "both ephemeral: both sides compute the same secret" (= both-eph (dh eph-bob eph-alice))
   "both ephemeral: both long-term private keys together don't find it" (not (found? both-eph [alice bob] seen))
   "a stranger with pub-key-bob gets a secret with Bob in the same way" (= (dh mallory bob) (dh bob mallory))
   "a box ends with the public half of the pair made for it" (= (vec (:pub box-pair)) (tail (:ciphertext box) 32))
   "the pair made for a box and the box owner's pair give the same X25519 secret"
   (let [expanded (xw/expand seed) [_ x-sk] (xw/expanded-parts expanded)
         theirs (vec (na/x25519 (:priv box-pair) seed-x25519-pub))
         ours (xw/x25519 x-sk (:pub box-pair))
         h1 (xw/sha3-256 (byte-array theirs)) h2 (xw/sha3-256 ours)]
     (xw/destroy! ours) (xw/destroy! expanded) (= (vec h1) (vec h2)))
   "libsodium and the rebuild get the same secret from the box"
   (let [h #(vec (xw/sha3-256 %))] (= (h (:shared-secret box)) (h opened) (h sodium-opened)))))

(pp/pprint {:claims claims :order @order})
(when-not (every? true? (vals claims)) (System/exit 1))
