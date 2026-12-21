(ns photo-api.test.writes
  "Contract tests for the non-GET API routes.

  Defines the contract: methods, paths, JSON bodies, status codes and the
  resulting database state."
  (:require [clojure.test :refer :all]
            [image-lib.images :as images]
            [image-lib.keywords :as keywords]
            [image-lib.preferences :as prefs]
            [next.jdbc :as jdbc]
            [photo-api.db.core :as db]
            [photo-api.routes.helpers.build :as build]
            [photo-api.routes.helpers.open :as open]
            [photo-api.test.client :as client]
            [photo-api.test.fixtures :as fixtures]))

(use-fixtures :once fixtures/with-temporary-database)

(def ^:private photo-1 "202401test_project0001")
(def ^:private photo-2 "202401test_project0002")

(defn- image [id]
  (images/find-image db/db db/image-collection id))

(defn- keyword [kw]
  (keywords/find-keyword db/db db/keyword-collection kw))

(defn- keyword-parent [kw]
  (keywords/parent db/db db/keyword-collection kw))

(defn- keyword-parents [kw]
  (keywords/find-parents db/db db/keyword-collection kw))

(defn- preference [pref]
  (prefs/preference db/db db/preference-collection pref))

(defn- exec!
  "Set up a precondition directly in the database, so one contract test does
  not depend on another API route."
  [sql params]
  (jdbc/execute-one! db/db (into [sql] params)))

;;; Image fields

(deftest test-rating-write
  (testing "PUT /api/photos/:year/:month/:project/:photo/rating"
    (let [response (client/call :put "/api/photos/2024/01/test_project/0001/rating"
                                {:rating 5})]
      (is (= 204 (:status response)))
      (is (= 5.0 (:Rating (image photo-1))))))

  (testing "a rating outside 0-5 is rejected"
    (let [response (client/call :put "/api/photos/2024/01/test_project/0001/rating"
                                {:rating 9})]
      (is (= 400 (:status response)))
      (is (= 5.0 (:Rating (image photo-1))))))

  (testing "a missing rating body is rejected"
    (let [response (client/call :put "/api/photos/2024/01/test_project/0001/rating" {})]
      (is (= 400 (:status response)))))

  (testing "a rating for a missing photo is 404"
    (let [response (client/call :put "/api/photos/2024/01/test_project/9999/rating"
                                {:rating 4})]
      (is (= 404 (:status response))))))

(deftest test-title-write
  (testing "PUT /api/photos/:year/:month/:project/:photo/title"
    (let [response (client/call :put "/api/photos/2024/01/test_project/0001/title"
                                {:title "A new title"})]
      (is (= 204 (:status response)))
      (is (= "A new title" (:Object-Name (image photo-1))))))

  (testing "a missing title body is rejected"
    (let [response (client/call :put "/api/photos/2024/01/test_project/0001/title" {})]
      (is (= 400 (:status response))))))

(deftest test-caption-write
  (testing "PUT /api/photos/:year/:month/:project/:photo/caption"
    (let [response (client/call :put "/api/photos/2024/01/test_project/0001/caption"
                                {:caption "A new caption"})]
      (is (= 204 (:status response)))
      (is (= "A new caption" (:Caption-Abstract (image photo-1))))))

  (testing "a missing caption body is rejected"
    (let [response (client/call :put "/api/photos/2024/01/test_project/0001/caption" {})]
      (is (= 400 (:status response))))))

;;; Keywords on photos

(deftest test-photo-keyword-writes
  (testing "PUT /api/photos/keywords adds a keyword to several photos"
    (let [response (client/call :put "/api/photos/keywords"
                                {:keyword "Animals" :photos [photo-1 photo-2]})]
      (is (= 204 (:status response)))
      (is (contains? (set (:Keywords (image photo-1))) "Animals"))
      (is (contains? (set (:Keywords (image photo-2))) "Animals"))))

  (testing "PUT /api/photos/keywords is idempotent"
    (client/call :put "/api/photos/keywords" {:keyword "Animals" :photos [photo-1]})
    (client/call :put "/api/photos/keywords" {:keyword "Animals" :photos [photo-1]})
    (is (= 1 (count (filter #{"Animals"} (:Keywords (image photo-1)))))))

  (testing "DELETE /api/photos/keywords/:keyword removes it from the listed photos"
    (client/call :put "/api/photos/keywords" {:keyword "Corals" :photos [photo-1 photo-2]})
    (let [response (client/call :delete "/api/photos/keywords/Corals"
                                {:photos [photo-1]})]
      (is (= 204 (:status response)))
      (is (not (contains? (set (:Keywords (image photo-1))) "Corals")))
      (is (contains? (set (:Keywords (image photo-2))) "Corals"))))

  (testing "DELETE /api/photos/keywords/:keyword is idempotent"
    (let [response (client/call :delete "/api/photos/keywords/NoSuchKeyword"
                                {:photos [photo-1]})]
      (is (= 204 (:status response))))))

;;; Keyword tree

(deftest test-keyword-add
  (testing "POST /api/keywords creates a keyword under a parent"
    (let [response (client/call :post "/api/keywords"
                                {:keyword "TempAdd" :parent "Animals"})]
      (is (= 204 (:status response)))
      (is (= "TempAdd" (:_id (keyword "TempAdd"))))
      (is (= "Animals" (keyword-parent "TempAdd")))))

  (testing "adding the same keyword twice is idempotent"
    (client/call :post "/api/keywords" {:keyword "TempAdd" :parent "Animals"})
    (let [response (client/call :post "/api/keywords"
                                {:keyword "TempAdd" :parent "Animals"})]
      (is (= 204 (:status response)))
      (is (= 1 (count (keyword-parents "TempAdd"))))))

  (testing "adding under a missing parent is rejected and creates nothing"
    (let [response (client/call :post "/api/keywords"
                                {:keyword "TempOrphan" :parent "NoSuchParent"})]
      (is (= 404 (:status response)))
      (is (nil? (keyword "TempOrphan")))))

  (testing "blank or whitespace-only keyword names are rejected"
    (doseq [blank ["" "   " "\t\n"]]
      (let [response (client/call :post "/api/keywords"
                                  {:keyword blank :parent "Animals"})]
        (is (= 400 (:status response)))
        (is (nil? (keyword blank)))))))

(deftest test-keyword-delete
  (testing "DELETE /api/keywords/:keyword deletes a leaf"
    (client/call :post "/api/keywords" {:keyword "TempDelete" :parent "Animals"})
    (let [response (client/call :delete "/api/keywords/TempDelete")]
      (is (= 204 (:status response)))
      (is (nil? (keyword "TempDelete")))))

  (testing "deleting a keyword with children is 409"
    (let [response (client/call :delete "/api/keywords/Animals")]
      (is (= 409 (:status response)))
      (is (some? (keyword "Animals")))))

  (testing "deleting a missing keyword is idempotent"
    (let [response (client/call :delete "/api/keywords/NoSuchKeyword")]
      (is (= 204 (:status response))))))

(deftest test-keyword-rename
  (client/call :post "/api/keywords" {:keyword "TempRename" :parent "Animals"})
  (exec! "insert or ignore into image_keywords (image_id, keyword) values (?, ?)"
         [photo-2 "TempRename"])

  (testing "PATCH /api/keywords/:keyword with name renames in the tree and in photos"
    (let [response (client/call :patch "/api/keywords/TempRename"
                                {:name "TempRenamed"})]
      (is (= 204 (:status response)))
      (is (nil? (keyword "TempRename")))
      (is (= "TempRenamed" (:_id (keyword "TempRenamed"))))
      (is (= "Animals" (keyword-parent "TempRenamed")))
      (is (contains? (set (:Keywords (image photo-2))) "TempRenamed"))))

  (testing "renaming to an existing keyword is 409"
    (client/call :post "/api/keywords" {:keyword "TempA" :parent "Animals"})
    (client/call :post "/api/keywords" {:keyword "TempB" :parent "Animals"})
    (let [response (client/call :patch "/api/keywords/TempA" {:name "TempB"})]
      (is (= 409 (:status response)))
      (is (some? (keyword "TempA")))
      (is (some? (keyword "TempB")))))

  (testing "blank or whitespace-only rename names are rejected"
    (doseq [blank ["" "   " "\t\n"]]
      (let [response (client/call :patch "/api/keywords/TempRenamed" {:name blank})]
        (is (= 400 (:status response)))
        (is (some? (keyword "TempRenamed")))))))

(deftest test-keyword-move
  (client/call :post "/api/keywords" {:keyword "TempMove" :parent "Animals"})

  (testing "PATCH /api/keywords/:keyword with parent moves the keyword"
    (let [response (client/call :patch "/api/keywords/TempMove" {:parent "Corals"})]
      (is (= 204 (:status response)))
      (is (= "Corals" (keyword-parent "TempMove")))))

  (testing "moving to a missing parent is 400"
    (let [response (client/call :patch "/api/keywords/TempMove"
                                {:parent "NoSuchParent"})]
      (is (= 400 (:status response)))
      (is (= "Corals" (keyword-parent "TempMove")))))

  (testing "PATCH rejects both name and parent"
    (let [response (client/call :patch "/api/keywords/TempMove"
                                {:name "TempMoved" :parent "Animals"})]
      (is (= 400 (:status response)))))

  (testing "PATCH rejects an empty body"
    (let [response (client/call :patch "/api/keywords/TempMove" {})]
      (is (= 400 (:status response))))))

(deftest test-keyword-merge
  (client/call :post "/api/keywords" {:keyword "TempDispose" :parent "Animals"})
  (client/call :post "/api/keywords" {:keyword "TempKeep" :parent "Corals"})
  (exec! "insert or ignore into image_keywords (image_id, keyword) values (?, ?)"
         [photo-1 "TempDispose"])

  (testing "POST /api/keywords/:keyword/merge moves photos and deletes the disposed keyword"
    (let [response (client/call :post "/api/keywords/TempDispose/merge"
                                {:keep "TempKeep"})]
      (is (= 204 (:status response)))
      (is (nil? (keyword "TempDispose")))
      (is (some? (keyword "TempKeep")))
      (is (contains? (set (:Keywords (image photo-1))) "TempKeep"))
      (is (not (contains? (set (:Keywords (image photo-1))) "TempDispose")))))

  (testing "merging a missing keyword is 404"
    (let [response (client/call :post "/api/keywords/NoSuchKeyword/merge"
                                {:keep "TempKeep"})]
      (is (= 404 (:status response))))))

(deftest test-keyword-maintenance
  (testing "POST /api/keywords/missing creates keywords found only on photos"
    (exec! "insert or ignore into image_keywords (image_id, keyword) values (?, ?)"
           [photo-1 "TempOrphaned"])
    (let [response (client/call :post "/api/keywords/missing")]
      (is (= 204 (:status response)))
      (is (some? (keyword "TempOrphaned")))))

  (testing "DELETE /api/keywords/unused removes unused leaf keywords"
    (exec! "insert or ignore into keywords (name) values (?)" ["TempUnused"])
    (let [response (client/call :delete "/api/keywords/unused")]
      (is (= 204 (:status response)))
      (is (nil? (keyword "TempUnused"))))))

;;; Sample selection and pure best reads

(deftest test-keyword-sample
  (testing "PUT /api/keywords/:keyword/sample stores the sample"
    (client/call :post "/api/keywords" {:keyword "TempSample" :parent "Animals"})
    (let [response (client/call :put "/api/keywords/TempSample/sample"
                                {:sample "2024/01/test_project/0001"})]
      (is (= 204 (:status response)))
      (is (= "2024/01/test_project/0001" (:sample (keyword "TempSample"))))))

  (testing "a sample for a missing keyword is 404"
    (let [response (client/call :put "/api/keywords/NoSuchKeyword/sample"
                                {:sample "2024/01/test_project/0001"})]
      (is (= 404 (:status response))))))

(deftest test-best-does-not-write
  (testing "GET /api/keywords/:keyword/best does not persist a sample"
    (exec! "update keywords set sample = null where name = ?" ["Fish"])
    (let [response (client/get-json "/api/keywords/Fish/best")]
      (is (= 200 (:status response)))
      (is (nil? (:sample (keyword "Fish"))))))

  (testing "GET /api/keywords/:keyword/best/map does not persist a sample"
    (exec! "update keywords set sample = null where name = ?" ["Fish"])
    (let [response (client/get-json "/api/keywords/Fish/best/map")]
      (is (= 200 (:status response)))
      (is (nil? (:sample (keyword "Fish")))))))

;;; Preferences

(deftest test-preference-write
  (testing "PUT /api/preferences/:pref stores the value"
    (let [response (client/call :put "/api/preferences/window-title"
                                {:value "Test Title"})]
      (is (= 204 (:status response)))
      (is (= "Test Title" (preference "window-title")))))

  (testing "PUT /api/preferences/:pref overwrites an existing value"
    (client/call :put "/api/preferences/external-viewer" {:value "/usr/bin/open"})
    (is (= "/usr/bin/open" (preference "external-viewer")))))

;;; External side effects

(deftest test-open-write
  (let [calls (atom [])]
    (with-redefs [open/open-files (fn [size files]
                                    (swap! calls conj [size files])
                                    "opened")]
      (testing "POST /api/open calls the viewer helper with structured arguments"
        (let [response (client/call :post "/api/open"
                                    {:size "medium"
                                     :files ["2024/01/test_project/0001"]})]
          (is (= 200 (:status response)))
          (is (= [["medium" ["2024/01/test_project/0001"]]] @calls)))))))

(deftest test-open-project-write
  (let [calls (atom [])]
    (with-redefs [open/open-project (fn [year month project]
                                      (swap! calls conj [year month project])
                                      "opened")]
      (testing "POST /api/open/project calls the project helper"
        (let [response (client/call :post "/api/open/project"
                                    {:year "2024" :month "01" :project "test_project"})]
          (is (= 200 (:status response)))
          (is (= [["2024" "01" "test_project"]] @calls)))))))

(deftest test-build-write
  (let [calls (atom [])]
    (with-redefs [build/build-json (fn [divecentre filename files]
                                     (swap! calls conj [divecentre filename files])
                                     "built")]
      (testing "POST /api/build/json calls the build helper with structured arguments"
        (let [response (client/call :post "/api/build/json"
                                    {:divecentre "Test Centre"
                                     :filename "album"
                                     :files ["2024/01/test_project/0001"]})]
          (is (= 200 (:status response)))
          (is (= [["Test Centre" "album" ["2024/01/test_project/0001"]]]
                 @calls)))))))
