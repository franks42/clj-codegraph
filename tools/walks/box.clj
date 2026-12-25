;; Evidence for the walk "What's inside a box" (docs/design/walk-trial/).
;; Opens the project's own rebuild of X-Wing, in memory and with throwaway keys, and prints
;; as EDN whether each claim in the walk holds, and which functions it went through.
;; Never prints keys or secrets. It shows what the parts do, not that X-Wing is secure.
;;
;; Usage, in the directory of hybrid-flightdeck-noise (writes nothing):
;;   bb ../clj-codegraph/tools/walks/box.clj
(require '[clojure.pprint :as pp] '[nacljc.core :as na] '[hfn.xwing-rebuild :as xw])

(def order (atom []))
(doseq [v [#'xw/encapsulate-with #'xw/combine #'xw/decapsulate] :let [f @v s (symbol v)]]
  (alter-var-root v (constantly (fn [& args] (swap! order #(if (some #{s} %) % (conj % s))) (apply f args)))))

(defn mark "Tells two secrets apart without showing them." [x] (vec (xw/sha3-256 x)))
(defn part [bs from to] (java.util.Arrays/copyOfRange ^bytes bs (int from) (int to)))
(defn flip [bs i mask] (let [out (aclone ^bytes bs)] (aset-byte out i (unchecked-byte (bit-xor mask (aget out i)))) out))

;; ML-KEM with one small number in the place of hundreds, on a clock with 97 hours
(def toy {:q 97 :a 31 :private 3 :noise 1})
(def toy-public (let [{:keys [q a private noise]} toy] (mod (+ (* a private) noise) q)))
(defn toy-lock [bit] (let [{:keys [q a]} toy] [(mod (+ (* a 2) 1) q) (mod (+ (* toy-public 2) -1 (* bit 48)) q)]))
(defn toy-open [[u v]] (mod (- v (* (:private toy) u)) (:q toy)))
(defn nearest [x] (if (< 24 x 73) 1 0))

(def seed (na/random-bytes 32))
(def pk (xw/public-key seed))
(def randomness [(na/random-bytes 32) (na/random-bytes 32)])
(def box (xw/encapsulate-with pk randomness))
(def ct (:ciphertext box))
(def secret (mark (:shared-secret box)))
(def without-ct [:ss-mlkem :ss-x25519 :pk-x25519 :label])

(defn both-secrets
  "What Bob calculates from the box, and what Alice did, as marks: [mlkem x25519] each."
  []
  (let [bob (#'xw/with-keys seed (fn [{:keys [mlkem-sk x25519-sk]}]
                                   [(mark (xw/mlkem-decapsulate mlkem-sk (part ct 0 1088)))
                                    (mark (xw/x25519 x25519-sk (part ct 1088 1120)))]))
        alice [(mark (:shared-secret (xw/mlkem-encapsulate (part pk 0 1184) (first randomness))))
               (mark (xw/x25519 (second randomness) (part pk 1184 1216)))]]
    [bob alice]))

(defn mixed
  "secret-1 as mixed by somebody who has Bob's private key for only some of the locks, and guesses the rest."
  [has]
  (#'xw/with-keys seed
                  (fn [{:keys [mlkem-sk x25519-sk]}]
                    (mark (#'xw/combine xw/x-wing
                                        {:ss-mlkem (if (has :mlkem) (xw/mlkem-decapsulate mlkem-sk (part ct 0 1088)) (na/random-bytes 32))
                                         :ss-x25519 (if (has :x25519) (xw/x25519 x25519-sk (part ct 1088 1120)) (na/random-bytes 32))
                                         :ct-x25519 (part ct 1088 1120) :pk-x25519 (part pk 1184 1216) :label @#'xw/label})))))

(def claims
  (array-map
   "toy numbers: public 94, a yes is locked as 63 and 41, and opens as 46; a no opens as 95"
   (= [94 [63 41] 46 95] [toy-public (toy-lock 1) (toy-open (toy-lock 1)) (toy-open (toy-lock 0))])
   "toy numbers: near 48 is yes, near 0 is no" (= [1 0] (map (comp nearest toy-open toy-lock) [1 0]))
   "toy numbers: without the noise, one division gives the private number"
   (= [3] (filter #(= (mod (* 31 3) 97) (mod (* 31 %) 97)) (range 97)))
   "toy numbers: 93 divided by 31 is 3 on the clock, but 94 divided by 31 is 75"
   (= [[3] [75]] (for [public [93 94]] (filter #(= public (mod (* 31 %) 97)) (range 97))))
   "toy numbers: both sides calculate nearly the same number, 91 and 92"
   (= [91 92] [(mod (* toy-public 2) 97) (mod (* (:private toy) (first (toy-lock 1))) 97)])
   "the ML-KEM secret is made from Alice's random bytes and Bob's public key, with a hash"
   (let [sha3 (fn [alg & parts] (let [d (java.security.MessageDigest/getInstance alg)]
                                  (doseq [p parts] (.update d ^bytes p))
                                  (.digest d)))
         mlkem-pk (part pk 0 1184)]
     (= (mark (:shared-secret (xw/mlkem-encapsulate mlkem-pk (first randomness))))
        (mark (part (sha3 "SHA3-512" (first randomness) (sha3 "SHA3-256" mlkem-pk)) 0 32))))
   "a public key is 1184 + 32 bytes, a box 1088 + 32"
   (= [(+ 1184 32) (+ 1088 32)] [(alength ^bytes pk) (alength ^bytes ct)])
   "both sides calculate the same two secrets" (apply = (both-secrets))
   "the two secrets differ from each other and from secret-1" (apply distinct? (conj (first (both-secrets)) secret))
   "both sides mix them into the same secret-1, and so does libsodium"
   (= secret (mark (xw/decapsulate seed ct)) (mark (na/xwing-decapsulate seed ct)))
   "the same ingredients always give the same secret-1" (= secret (mixed #{:mlkem :x25519}) (mixed #{:mlkem :x25519}))
   "somebody with only one of the two secrets gets another secret-1"
   (and (not= secret (mixed #{:mlkem})) (not= secret (mixed #{:x25519})))
   "two boxes for the same key have different secrets"
   (let [[a b] (repeatedly 2 #(xw/encapsulate pk))] (not= (mark (:shared-secret a)) (mark (:shared-secret b))))
   "a changed ML-KEM part gives another secret, not an error"
   (every? #(not= secret (mark (xw/decapsulate seed (flip ct % 1)))) [0 500 1087])
   "X25519 doesn't see the top bit of what was sent: without it in the mix, a changed box gives the same secret"
   (let [changed (flip ct 1119 0x80)]
     (and (= (mark (xw/decapsulate seed ct without-ct)) (mark (xw/decapsulate seed changed without-ct)))
          (not= secret (mark (xw/decapsulate seed changed)))))
   "both private keys come from the same 32 bytes" (= (vec pk) (vec (xw/public-key seed)))))

(pp/pprint {:claims claims :order @order})
(when-not (every? true? (vals claims)) (System/exit 1))
