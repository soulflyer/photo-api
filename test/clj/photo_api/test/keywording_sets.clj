(ns photo-api.test.keywording-sets
  "Contract tests for the /api/keywording-sets routes."
  (:require [clojure.test :refer :all]
            [next.jdbc :as jdbc]
            [photo-api.db.core :as db]
            [photo-api.test.client :as client]
            [photo-api.test.fixtures :as fixtures]))

(use-fixtures :once fixtures/with-temporary-database)

(defn- reset-sets!
  "Tests in this namespace share one temporary database, so start each test
  from an empty keywording-set table."
  []
  (jdbc/execute! db/db ["delete from keywording_sets"]))

(defn- get-sets []
  (client/get-json "/api/keywording-sets"))

(deftest test-keywording-set-crud
  (reset-sets!)
  (testing "GET returns an empty list initially"
    (let [{:keys [status json]} (get-sets)]
      (is (= 200 status))
      (is (= [] json))))

  (testing "PUT creates a set, trimming and preserving slot positions"
    (let [response (client/call :put "/api/keywording-sets"
                                {:name "Tools"
                                 :keywords [" plane " nil "chisel" ""]
                                 :shortcut "h"})]
      (is (= 204 (:status response)))
      (let [{:keys [status json]} (get-sets)]
        (is (= 200 status))
        (is (= [{:name "Tools" :shortcut "h" :keywords ["plane" nil "chisel"]}]
               json)))))

  (testing "PUT with an existing name replaces its keywords and keeps the shortcut"
    (let [response (client/call :put "/api/keywording-sets"
                                {:name "Tools" :keywords ["saw"]})]
      (is (= 204 (:status response)))
      (is (= [{:name "Tools" :shortcut "h" :keywords ["saw"]}]
             (:json (get-sets))))))

  (testing "PUT rejects duplicate keywords in different slots"
    (is (= 400 (:status (client/call :put "/api/keywording-sets"
                                     {:name "Dup" :keywords ["saw" nil " saw "]}))))
    (is (= [{:name "Tools" :shortcut "h" :keywords ["saw"]}]
           (:json (get-sets)))))

  (testing "PUT rejects a blank name and an over-long shortcut"
    (is (= 400 (:status (client/call :put "/api/keywording-sets"
                                     {:name "  " :keywords ["saw"]}))))
    (is (= 400 (:status (client/call :put "/api/keywording-sets"
                                     {:name "Bad" :keywords ["saw"] :shortcut "hh"})))))

  (testing "DELETE removes the set"
    (let [response (client/call :delete "/api/keywording-sets" {:name "Tools"})]
      (is (= 204 (:status response)))
      (is (= [] (:json (get-sets)))))))

(deftest test-keywording-set-slot
  (reset-sets!)
  (client/call :put "/api/keywording-sets"
               {:name "Tools" :keywords ["chisel"] :shortcut "h"})
  (client/call :put "/api/keywording-sets"
               {:name "Wood" :keywords ["plank"]})

  (testing "PUT with a shortcut creates and assigns the set in one step, displacing the occupant"
    (let [response (client/call :put "/api/keywording-sets"
                                {:name "Paper" :keywords [nil "origami"] :shortcut "h"})]
      (is (= 204 (:status response)))
      (let [sets (into {} (map (juxt :name identity) (:json (get-sets))))]
        (is (nil? (:shortcut (get sets "Tools"))))
        (is (= "h" (:shortcut (get sets "Paper"))))
        (is (= [nil "origami"] (:keywords (get sets "Paper")))))))

  (testing "PUT slot moves a set into a slot"
    (let [response (client/call :put "/api/keywording-sets/slot"
                                {:name "Wood" :shortcut "h"})]
      (is (= 204 (:status response)))
      (let [sets (into {} (map (juxt :name identity) (:json (get-sets))))]
        (is (nil? (:shortcut (get sets "Tools"))))
        (is (= "h" (:shortcut (get sets "Wood")))))))

  (testing "PUT slot with nil or omitted shortcut unassigns the set"
    (let [response (client/call :put "/api/keywording-sets/slot"
                                {:name "Wood" :shortcut nil})]
      (is (= 204 (:status response)))
      (is (nil? (:shortcut (first (:json (get-sets)))))))
    (client/call :put "/api/keywording-sets/slot"
                 {:name "Wood" :shortcut "h"})
    (let [response (client/call :put "/api/keywording-sets/slot"
                                {:name "Wood"})]
      (is (= 204 (:status response)))
      (is (nil? (:shortcut (first (:json (get-sets))))))))

  (testing "PUT slot for a missing set is 404"
    (is (= 404 (:status (client/call :put "/api/keywording-sets/slot"
                                     {:name "Missing" :shortcut "h"}))))))

(deftest test-keywording-set-rename
  (reset-sets!)
  (client/call :put "/api/keywording-sets"
               {:name "Tools" :keywords ["chisel" nil "plane"] :shortcut "h"})
  (client/call :put "/api/keywording-sets"
               {:name "Wood" :keywords ["plank"] :shortcut "j"})

  (testing "POST rename preserves keywords, gaps and shortcut"
    (let [response (client/call :post "/api/keywording-sets/rename"
                                {:from "Tools" :to "Workshop"})]
      (is (= 204 (:status response)))
      (is (= [{:name "Wood" :shortcut "j" :keywords ["plank"]}
              {:name "Workshop" :shortcut "h" :keywords ["chisel" nil "plane"]}]
             (:json (get-sets))))))

  (testing "renaming onto an existing set is a conflict"
    (let [response (client/call :post "/api/keywording-sets/rename"
                                {:from "Workshop" :to "Wood"})]
      (is (= 409 (:status response)))
      (is (= [{:name "Wood" :shortcut "j" :keywords ["plank"]}
              {:name "Workshop" :shortcut "h" :keywords ["chisel" nil "plane"]}]
             (:json (get-sets))))))

  (testing "renaming a missing set is 404"
    (is (= 404 (:status (client/call :post "/api/keywording-sets/rename"
                                     {:from "Missing" :to "Other"}))))))
