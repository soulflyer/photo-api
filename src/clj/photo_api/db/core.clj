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
  "Path to the SQLite database, from :database-path or the default."
  []
  (expand-home (or (get env :database-path) default-database-path)))

(defn- datasource
  "A DataSource for the SQLite database.

  A new connection is opened per operation; the URL settings make SQLite
  enable foreign keys, wait for a busy writer, and use WAL so readers are
  not blocked by the API's writes."
  [path]
  (jdbc/get-datasource
    {:jdbcUrl (str "jdbc:sqlite:" path
                   "?journal_mode=WAL"
                   "&busy_timeout=5000"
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
           (datasource path))
  :stop nil)
