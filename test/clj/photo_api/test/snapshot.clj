(ns photo-api.test.snapshot
  "Tests for the SQLite snapshot transport used by Hình Ảnh."
  (:require [clojure.java.io :as io]
            [clojure.test :refer :all]
            [next.jdbc :as jdbc]
            [photo-api.snapshot :as snapshot])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

(defn- temp-dir []
  (.toFile (Files/createTempDirectory
             "photo-api-snapshot-test-"
             (into-array FileAttribute []))))

(defn- delete-tree! [file]
  (when (.exists ^java.io.File file)
    (doseq [child (.listFiles ^java.io.File file)]
      (delete-tree! child))
    (.delete ^java.io.File file)))

(defn- db-path [dir name]
  (.getAbsolutePath (io/file dir name)))

(defn- open-db [path]
  (jdbc/get-connection (jdbc/get-datasource {:dbtype "sqlite" :dbname path})))

(defn- close-quietly! [conn]
  (try (.close conn) (catch Throwable _ nil)))

(defn- create-wal-db! [path]
  (let [conn (open-db path)]
    (jdbc/execute-one! conn ["PRAGMA journal_mode=WAL"])
    (jdbc/execute-one! conn ["CREATE TABLE items (id INTEGER PRIMARY KEY, name TEXT)"])
    (jdbc/execute-one! conn ["INSERT INTO items (name) VALUES ('one')"])
    conn))

(defn- rows [path]
  (with-open [conn (open-db path)]
    (->> (jdbc/execute! conn ["SELECT name FROM items ORDER BY id"])
         (mapv :items/name))))

(defn- with-temp-dir [f]
  (let [dir (temp-dir)]
    (try
      (f dir)
      (finally
        (delete-tree! dir)))))

(deftest test-snapshot-includes-committed-wal-data
  (with-temp-dir
    (fn [dir]
      (let [db (db-path dir "live.db")
            out (db-path dir "photos-latest.db")
            conn (create-wal-db! db)]
        (try
          ;; The connection stays open, so the insert is committed in the WAL
          ;; and not necessarily checkpointed into live.db yet.
          (let [info (snapshot/create-snapshot!
                       db out
                       {:snapshot-id "snap-1"
                        :parent-id "snap-0"
                        :hostname "test-host"
                        :written-at "2026-01-02T03:04:05Z"
                        :app-version "0.2.0"
                        :schema-version "20261219000000"})]
            (is (= "snap-1" (:identity info)))
            (is (= ["one"] (rows out)))
            (is (not (.exists (io/file (str out "-wal")))))
            (is (not (.exists (io/file (str out "-shm"))))))
          (finally
            (close-quietly! conn)))))))

(deftest test-snapshot-metadata-round-trips
  (with-temp-dir
    (fn [dir]
      (let [db (db-path dir "live.db")
            out (db-path dir "photos-latest.db")
            conn (create-wal-db! db)]
        (try
          (snapshot/create-snapshot!
            db out
            {:snapshot-id "snap-2"
             :parent-id "snap-1"
             :hostname "test-host"
             :written-at "2026-01-02T03:04:05Z"
             :app-version "0.2.0"
             :schema-version "20261219000000"})
          (let [info (snapshot/snapshot-info out)]
            (is (= "snap-2" (:snapshot-id info)))
            (is (= "snap-1" (:parent-id info)))
            (is (= "test-host" (:hostname info)))
            (is (= "2026-01-02T03:04:05Z" (:written-at info)))
            (is (= "0.2.0" (:app-version info)))
            (is (= "20261219000000" (:schema-version info)))
            (is (= "snap-2" (:identity info))))
          (is (= "delete"
                 (with-open [conn (open-db out)]
                   (-> (jdbc/execute-one! conn ["PRAGMA journal_mode"])
                       vals first))))
          (finally
            (close-quietly! conn)))))))

(deftest test-restore-replaces-live-db-and-preserves-previous
  (with-temp-dir
    (fn [dir]
      (let [db (db-path dir "live.db")
            out (db-path dir "photos-latest.db")
            conn (create-wal-db! db)]
        (try
          (snapshot/create-snapshot! db out {:snapshot-id "snap-base"})
          (jdbc/execute-one! conn ["INSERT INTO items (name) VALUES ('later')"])
          (finally
            (close-quietly! conn)))
        ;; Stale sidecars must not survive a restore.
        (spit (str db "-wal") "stale")
        (spit (str db "-shm") "stale")
        (snapshot/restore-snapshot! db out)
        (is (= ["one"] (rows db)))
        (is (= ["one" "later"] (rows (str db ".previous"))))
        (is (not (.exists (io/file (str db "-wal")))))
        (is (not (.exists (io/file (str db "-shm")))))))))

(deftest test-failed-snapshot-leaves-existing-target-intact
  (with-temp-dir
    (fn [dir]
      (let [out (db-path dir "photos-latest.db")]
        (spit out "old snapshot")
        (is (thrown? Exception
                     (snapshot/create-snapshot!
                       (db-path dir "missing.db") out)))
        (is (= "old snapshot" (slurp out)))))))

(deftest test-snapshot-info-falls-back-to-file-data
  (with-temp-dir
    (fn [dir]
      (let [db (db-path dir "plain.db")
            conn (create-wal-db! db)]
        (close-quietly! conn)
        (let [info (snapshot/snapshot-info db)]
          (is (re-find #"^stat:" (:identity info)))
          (is (nil? (:snapshot-id info)))
          (is (= 1 (count (snapshot/list-snapshot-info dir)))))))))
