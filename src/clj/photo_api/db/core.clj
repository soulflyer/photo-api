(ns photo-api.db.core
  (:require [clojure.string        :as str]
            [image-lib.migrate     :as migrate]
            [image-lib.preferences :refer [preference]]
            [mount.core            :refer [defstate]]
            [next.jdbc             :as jdbc]
            [photo-api.config      :refer [env]]))

(def keyword-collection       "keywords")
(def preference-collection "preferences")
(def image-collection           "images")

(def default-database-path
  (str (System/getProperty "user.home") "/Pictures/photos.db"))

(defn expand-home
  "Expand a leading ~/ to the current user's home directory."
  [path]
  (if (and (string? path) (str/starts-with? path "~/"))
    (str (System/getProperty "user.home") (subs path 1))
    path))

(defn database-path
  "Path to the SQLite database, from --database-path, :database-path or the
  default."
  []
  (expand-home (or (get-in env [:options :database-path])
                   (get env :database-path)
                   default-database-path)))

(defn- datasource
  "A DataSource for the SQLite database.

  A new connection is opened per operation; the URL settings make SQLite
  enable foreign keys and wait for a busy writer. WAL is enabled once at
  startup rather than per connection: concurrent first connections racing
  to change the journal mode can fail with SQLITE_BUSY."
  [path]
  (jdbc/get-datasource
    {:jdbcUrl (str "jdbc:sqlite:" path
                   "?busy_timeout=5000"
                   "&foreign_keys=on")}))

(defn external-viewer [db prefs]
  (preference db prefs "external-viewer"))

(defn medium-dir [db prefs]
  (preference db prefs "medium-directory"))

(defn large-dir [db prefs]
  (preference db prefs "large-directory"))

(defn json-dir [db prefs]
  (preference db prefs "json-directory"))

(defn zip-dir [db prefs]
  (preference db prefs "zip-directory"))

(defstate db
  :start (let [path (database-path)]
           ;; Apply pending image-lib migrations so a packaged/desktop
           ;; install upgrades its SQLite database on API startup.
           (migrate/migrate! {:dbtype "sqlite" :dbname path})
           ;; Switch to WAL with one connection before the pool of
           ;; per-request connections opens, so readers are not blocked by
           ;; the API's writes and startup does not race on the mode change.
           (with-open [conn (jdbc/get-connection
                              (jdbc/get-datasource {:dbtype "sqlite"
                                                    :dbname path}))]
             (jdbc/execute-one! conn ["PRAGMA journal_mode=WAL"]))
           (datasource path))
  :stop nil)
