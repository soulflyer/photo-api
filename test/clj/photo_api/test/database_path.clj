(ns photo-api.test.database-path
  (:require [clojure.test :refer :all]
            [photo-api.config :as config]
            [photo-api.db.core :as db]))

(deftest test-database-path-uses-cli-option
  (with-redefs [config/env {:options {:database-path "/tmp/cli-photos.db"}}]
    (is (= "/tmp/cli-photos.db" (db/database-path)))))

(deftest test-database-path-falls-back-to-default
  (with-redefs [config/env {}]
    (is (= (str (System/getProperty "user.home") "/Pictures/photos.db")
           (db/database-path)))))
