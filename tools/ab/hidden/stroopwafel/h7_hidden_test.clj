(ns stroopwafel.h7-hidden-test
  "Hidden test for A/B task H7 (docs/design/harder-tasks.md): copied into a run's clone after the
  session. Every body here is a single pattern, so it doesn't matter whether an implementation
  reports each pattern match or only matches that are part of a complete one; repeated calls and
  the order of calls aren't judged either."
  (:require [clojure.test :refer [deftest is testing]]
            [stroopwafel.core :as core]))

(def allow-all {:kind :allow :query []})

(defn run-with [token opts]
  (let [calls (atom [])
        with (apply core/evaluate token (mapcat identity (assoc opts :on-match #(swap! calls conj (select-keys % [:pattern :fact])))))]
    {:calls (set @calls) :with with :without (apply core/evaluate token (mapcat identity opts))}))

(defn check-calls [expected {:keys [calls with without]}]
  (is (= without with) "same result with and without the option")
  (is (= expected calls)))

(deftest rule-first-round
  (check-calls #{{:pattern [:user '?u] :fact [:user "a"]}}
               (run-with {:blocks [{:facts [[:user "a"] [:other "x"]]
                                    :rules [{:id :r :head [:known '?u] :body [[:user '?u]]}]}]}
                         {:authorizer {:policies [allow-all]}})))

(deftest rule-later-round
  (testing "a rule that only matches a fact derived by a later rule: the semi-naive path"
    (check-calls #{{:pattern [:b '?u] :fact [:b "a"]} {:pattern [:a '?u] :fact [:a "a"]}}
                 (run-with {:blocks [{:facts [[:a "a"]]
                                      :rules [{:id :second :head [:c '?u] :body [[:b '?u]]}
                                              {:id :first :head [:b '?u] :body [[:a '?u]]}]}]}
                           {:authorizer {:policies [allow-all]}}))))

(deftest authorizer-rule
  (check-calls #{{:pattern [:user '?u] :fact [:user "a"]}}
               (run-with {:blocks [{:facts [[:user "a"]]}]}
                         {:authorizer {:rules [{:id :r :head [:known '?u] :body [[:user '?u]]}]
                                       :policies [allow-all]}})))

(deftest block-check
  (check-calls #{{:pattern [:user '?u] :fact [:user "a"]}}
               (run-with {:blocks [{:facts [[:user "a"] [:other "x"]]
                                    :checks [{:id :c :query [[:user '?u]]}]}]}
                         {:authorizer {:policies [allow-all]}})))

(deftest authorizer-check
  (check-calls #{{:pattern [:user '?u] :fact [:user "a"]}}
               (run-with {:blocks [{:facts [[:user "a"]]}]}
                         {:authorizer {:checks [{:id :c :query [[:user '?u]]}] :policies [allow-all]}})))

(deftest failing-reject-check
  (let [r (run-with {:blocks [{:facts [[:banned "a"]]}]}
                    {:authorizer {:checks [{:id :c :kind :reject :query [[:banned '?u]]}] :policies [allow-all]}})]
    (is (false? (:valid? (:with r))))
    (check-calls #{{:pattern [:banned '?u] :fact [:banned "a"]}} r)))

(deftest policy
  (check-calls #{{:pattern [:user "a"] :fact [:user "a"]}}
               (run-with {:blocks [{:facts [[:user "a"] [:other "x"]]}]}
                         {:authorizer {:policies [{:kind :allow :query [[:user "a"]]}]}})))

(deftest with-explain
  (check-calls #{{:pattern [:user '?u] :fact [:user "a"]}}
               (run-with {:blocks [{:facts [[:user "a"]]}]}
                         {:explain? true :authorizer {:policies [{:kind :allow :query [[:user '?u]]}]}})))

(deftest no-match-no-call
  (check-calls #{}
               (run-with {:blocks [{:facts [[:user "a"]]}]}
                         {:authorizer {:policies [{:kind :allow :query [[:user "b"]]}]}})))
