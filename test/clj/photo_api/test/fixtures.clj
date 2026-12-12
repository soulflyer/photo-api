(ns photo-api.test.fixtures
  "Test fixture that builds a temporary SQLite database.

  The API's `db` state is a mount state whose path comes from configuration,
  so the fixture creates a throwaway database, applies the image-lib
  migrations, seeds a small dataset, and starts mount with a `:database-path`
  override. The live `~/Pictures/photos.db` is never touched."
  (:require [clojure.java.io :as io]
            [image-lib.migrate :as migrate]
            [mount.core :as mount]
            [next.jdbc :as jdbc]
            [photo-api.config :as config]
            [photo-api.db.core :as db]
            ;; Requiring the handler registers the env, db and app mount
            ;; states. It does not start them.
            [photo-api.handler :as handler]))

(def ^:private state (atom nil))

(def ^:private app-states
  "Only the states the route tests need. Starting every registered state also
  starts the HTTP server and nREPL from photo-api.core, which the tests do not
  want."
  [#'config/env #'db/db #'handler/init-app #'handler/app])

(defn- temp-path []
  (let [file (java.io.File/createTempFile "photo-api-test-" ".db")]
    ;; Migratus wants to create the file itself, so remove the placeholder.
    (.delete file)
    (.getAbsolutePath file)))

(defn- delete-files! [path]
  (doseq [suffix ["" "-wal" "-shm"]
          :let [file (io/file (str path suffix))]
          :when (.exists file)]
    (.delete file)))

(def ^:private seed-sql
  [;; Keyword tree: Root -> Animals -> Fish
   ;;                   Root -> Corals
   ["insert into keywords (name) values (?)" ["Root"]]
   ["insert into keywords (name) values (?)" ["Animals"]]
   ["insert into keywords (name) values (?)" ["Fish"]]
   ["insert into keywords (name) values (?)" ["Corals"]]
   ["insert into keyword_parents (parent, child) values (?, ?)" ["Root" "Animals"]]
   ["insert into keyword_parents (parent, child) values (?, ?)" ["Animals" "Fish"]]
   ["insert into keyword_parents (parent, child) values (?, ?)" ["Root" "Corals"]]

   ;; Two photos in one project.
   ["insert into images (id, year, month, project, version, rating, object_name, caption)
     values (?, ?, ?, ?, ?, ?, ?, ?)"
    ["202401test_project0001" "2024" "01" "test_project" "0001" 3.0 "Fish one" "A fish"]]
   ["insert into images (id, year, month, project, version, rating, object_name, caption)
     values (?, ?, ?, ?, ?, ?, ?, ?)"
    ["202401test_project0002" "2024" "01" "test_project" "0002" 4.5 "Coral one" "A coral"]]

   ["insert into image_keywords (image_id, keyword) values (?, ?)"
    ["202401test_project0001" "Fish"]]
   ["insert into image_keywords (image_id, keyword) values (?, ?)"
    ["202401test_project0002" "Corals"]]

   ["insert into image_metadata (image_id, field, value) values (?, ?, ?)"
    ["202401test_project0001" "Location" "Blue Planet"]]

   ;; Preferences used by the open/build helpers.
   ["insert into preferences (name, path) values (?, ?)" ["external-viewer" "/bin/true"]]
   ["insert into preferences (name, path) values (?, ?)" ["medium-directory" "/tmp/photo-api-test/medium"]]
   ["insert into preferences (name, path) values (?, ?)" ["large-directory" "/tmp/photo-api-test/large"]]
   ["insert into preferences (name, path) values (?, ?)" ["json-directory" "/tmp/photo-api-test/json"]]
   ["insert into preferences (name, path) values (?, ?)" ["zip-directory" "/tmp/photo-api-test/zip"]]])

(defn- seed! [path]
  (with-open [conn (jdbc/get-connection
                     (jdbc/get-datasource {:dbtype "sqlite" :dbname path}))]
    (jdbc/execute-one! conn ["PRAGMA foreign_keys=ON"])
    (doseq [[sql params] seed-sql]
      (jdbc/execute-one! conn (into [sql] params)))))

(defn with-temporary-database
  "`use-fixtures :once` fixture.

  Creates, migrates and seeds a temporary database, starts mount pointed at
  it, runs the tests, then stops mount and removes the database."
  [f]
  (let [path (temp-path)]
    (try
      (migrate/migrate! {:dbtype "sqlite" :dbname path})
      (seed! path)
      (reset! state {:path path})
      (apply mount/start-with-args {:database-path path} app-states)
      (f)
      (finally
        (try
          (apply mount/stop app-states)
          (catch Exception _))
        (delete-files! path)
        (reset! state nil)))))

(defn database-path []
  (:path @state))
