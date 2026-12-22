(ns photo-api.snapshot
  "Create, restore and inspect consistent SQLite snapshots.

  Snapshots are used by Hình Ảnh to move the photo database between
  machines. They are written with `VACUUM INTO`, verified with
  `PRAGMA integrity_check`, and installed with an atomic rename. Restoring a
  snapshot also preserves the replaced live database as `<db>.previous`.

  These functions do not start the API or any mount state, so they are safe
  to use from a short-lived CLI process."
  (:require [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.tools.cli :refer [parse-opts]]
            [next.jdbc :as jdbc]
            [next.jdbc.result-set :as rs])
  (:import (java.io File)
           (java.nio.channels FileChannel)
           (java.nio.file AtomicMoveNotSupportedException Files
                          StandardCopyOption)
           (java.time Instant)
           (java.util UUID)))

(def ^:private metadata-table "snapshot_meta")

(defn expand-home
  "Expand a leading ~/ to the current user's home directory."
  [path]
  (if (and (string? path) (str/starts-with? path "~/"))
    (str (System/getProperty "user.home") (subs path 1))
    path))

(defn- absolute-file [path]
  (.getAbsoluteFile (io/file (expand-home path))))

(defn- datasource [path]
  (jdbc/get-datasource
    {:jdbcUrl (str "jdbc:sqlite:" path
                   "?busy_timeout=5000"
                   "&foreign_keys=on")}))

(defn- sql-string [s]
  (str "'" (str/replace (str s) "'" "''") "'"))

(defn- delete-quietly! [^File file]
  (try
    (Files/deleteIfExists (.toPath file))
    (catch Throwable _ nil)))

(defn- delete-sidecars! [^File file]
  (delete-quietly! (io/file (str (.getAbsolutePath file) "-wal")))
  (delete-quietly! (io/file (str (.getAbsolutePath file) "-shm"))))

(defn- force-file! [^File file]
  (with-open [channel (FileChannel/open (.toPath file)
                                        (into-array java.nio.file.OpenOption
                                                    [java.nio.file.StandardOpenOption/READ
                                                     java.nio.file.StandardOpenOption/WRITE]))]
    (.force channel true)))

(defn- move-into-place!
  "Move temp to target, replacing an existing file where the filesystem allows
  an atomic rename. Falls back to a normal replace on filesystems that do not
  support atomic moves."
  [^File temp ^File target]
  (let [temp-path (.toPath temp)
        target-path (.toPath target)]
    (try
      (Files/move temp-path target-path
                  (into-array java.nio.file.CopyOption
                              [StandardCopyOption/ATOMIC_MOVE
                               StandardCopyOption/REPLACE_EXISTING]))
      (catch AtomicMoveNotSupportedException _
        (Files/move temp-path target-path
                    (into-array java.nio.file.CopyOption
                                [StandardCopyOption/REPLACE_EXISTING]))))))

(defn- integrity-ok? [path]
  (with-open [conn (jdbc/get-connection (datasource path))]
    (= "ok"
       (-> (jdbc/execute-one! conn ["PRAGMA integrity_check"]) vals first))))

(defn- set-delete-journal! [path]
  (with-open [conn (jdbc/get-connection (datasource path))]
    (jdbc/execute-one! conn ["PRAGMA journal_mode=DELETE"])))

(defn- vacuum-into!
  "Write a consistent copy of `source` to `target`. The target must not exist."
  [source target]
  (with-open [conn (jdbc/get-connection (datasource source))]
    (jdbc/execute-one! conn
                       [(str "VACUUM INTO " (sql-string target))])))

(defn- write-metadata! [path metadata]
  (with-open [conn (jdbc/get-connection (datasource path))]
    (jdbc/execute-one!
      conn
      [(str "CREATE TABLE IF NOT EXISTS " metadata-table
            " (snapshot_id TEXT PRIMARY KEY,"
            "  parent_id TEXT,"
            "  hostname TEXT,"
            "  written_at TEXT,"
            "  app_version TEXT,"
            "  schema_version TEXT)")])
    (jdbc/execute-one! conn [(str "DELETE FROM " metadata-table)])
    (jdbc/execute-one!
      conn
      [(str "INSERT INTO " metadata-table
            " (snapshot_id, parent_id, hostname, written_at, app_version, schema_version)"
            " VALUES (?, ?, ?, ?, ?, ?)")
       (:snapshot-id metadata)
       (:parent-id metadata)
       (:hostname metadata)
       (:written-at metadata)
       (:app-version metadata)
       (:schema-version metadata)])))

(defn- metadata-map [row]
  (when row
    {:snapshot-id (:snapshot-id row)
     :parent-id (:parent-id row)
     :hostname (:hostname row)
     :written-at (:written-at row)
     :app-version (:app-version row)
     :schema-version (:schema-version row)}))

(defn read-metadata
  "Read the embedded snapshot metadata, or nil when the database is not a
  Hình Ảnh snapshot."
  [path]
  (try
    (with-open [conn (jdbc/get-connection (datasource path))]
      (metadata-map
        (jdbc/execute-one!
          conn
          [(str "SELECT snapshot_id, parent_id, hostname, written_at,"
                " app_version, schema_version FROM " metadata-table " LIMIT 1")]
          {:builder-fn rs/as-unqualified-kebab-maps})))
    (catch Throwable _ nil)))

(defn snapshot-info
  "Return information about a snapshot file. Falls back to filesystem data
  when the file has no embedded metadata."
  [path]
  (let [file (absolute-file path)]
    (when (.isFile file)
      (let [metadata (read-metadata (.getAbsolutePath file))
            mtime (.lastModified file)
            size (.length file)]
        (merge metadata
               {:path (.getAbsolutePath file)
                :bytes size
                :mtime-ms mtime
                :written-at (or (:written-at metadata)
                                (.toString (Instant/ofEpochMilli mtime)))
                :identity (or (:snapshot-id metadata)
                              (str "stat:" size ":" mtime))})))))

(defn list-snapshot-info
  "Return snapshot-info maps for every *.db file directly inside `dir`."
  [dir]
  (let [directory (absolute-file dir)]
    (if (.isDirectory directory)
      (->> (.listFiles directory)
           (filter (fn [^File file]
                     (and (.isFile file)
                          (str/ends-with? (.getName file) ".db")
                          (not (str/starts-with? (.getName file) ".")))))
           (sort-by (fn [^File file] (.getName file)))
           (mapv (fn [^File file] (snapshot-info (.getAbsolutePath file))))
           (remove nil?)
           vec)
      [])))

(defn- new-temp-file [^File target label]
  (let [parent (.getParentFile target)
        temp (io/file parent (str "." (.getName target) "." label "-"
                                  (System/nanoTime)))]
    temp))

(defn create-snapshot!
  "Create a consistent snapshot of `db-path` at `out-path`.

  `metadata` may contain :snapshot-id, :parent-id, :hostname, :written-at,
  :app-version and :schema-version. Missing identity and time values are
  generated. Returns the snapshot info map."
  ([db-path out-path] (create-snapshot! db-path out-path {}))
  ([db-path out-path metadata]
   (let [db (absolute-file db-path)
         out (absolute-file out-path)
         parent (.getParentFile out)]
     (when-not (.isFile db)
       (throw (ex-info (str "Database not found: " (.getAbsolutePath db))
                       {:path (.getAbsolutePath db)})))
     (when-not (or (nil? parent) (.isDirectory parent) (.mkdirs parent))
       (throw (ex-info (str "Could not create snapshot directory "
                            (.getAbsolutePath parent))
                       {:path (.getAbsolutePath parent)})))
     (let [temp (new-temp-file out "tmp")
           final-metadata (merge metadata
                                 {:snapshot-id (or (:snapshot-id metadata)
                                                   (str (UUID/randomUUID)))
                                  :written-at (or (:written-at metadata)
                                                  (.toString (Instant/now)))})]
       (try
         (delete-quietly! temp)
         (vacuum-into! (.getAbsolutePath db) (.getAbsolutePath temp))
         (set-delete-journal! (.getAbsolutePath temp))
         (write-metadata! (.getAbsolutePath temp) final-metadata)
         (when-not (integrity-ok? (.getAbsolutePath temp))
           (throw (ex-info "Snapshot failed SQLite integrity check"
                           {:path (.getAbsolutePath temp)})))
         (force-file! temp)
         (move-into-place! temp out)
         (snapshot-info (.getAbsolutePath out))
         (catch Throwable t
           (delete-quietly! temp)
           (delete-sidecars! temp)
           (throw t)))))))

(defn- preserve-previous!
  "Keep the current live database as `<db>.previous`.

  Prefer a consistent snapshot (which includes committed WAL pages); fall
  back to a raw copy only if that fails."
  [^File db ^File previous]
  (when (.isFile db)
    (let [temp (new-temp-file previous "previous")]
      (try
        (delete-quietly! temp)
        (vacuum-into! (.getAbsolutePath db) (.getAbsolutePath temp))
        (set-delete-journal! (.getAbsolutePath temp))
        (force-file! temp)
        (move-into-place! temp previous)
        (catch Throwable _
          (delete-quietly! temp)
          ;; Best effort only: the live DB may be corrupt, but keeping a copy
          ;; is still better than losing it when the snapshot is installed.
          (try
            (Files/copy (.toPath db) (.toPath previous)
                        (into-array java.nio.file.CopyOption
                                    [StandardCopyOption/REPLACE_EXISTING]))
            (catch Throwable _ nil)))))))

(defn restore-snapshot!
  "Replace `db-path` with the snapshot at `snapshot-path`.

  The current live database is preserved as `<db>.previous`, and any live
  `-wal`/`-shm` files are removed. The API must not be running against the
  database while this runs."
  [db-path snapshot-path]
  (let [snapshot (absolute-file snapshot-path)
        db (absolute-file db-path)
        parent (.getParentFile db)
        previous (io/file (str (.getAbsolutePath db) ".previous"))
        temp (new-temp-file db "restore")]
    (when-not (.isFile snapshot)
      (throw (ex-info (str "Snapshot not found: " (.getAbsolutePath snapshot))
                      {:path (.getAbsolutePath snapshot)})))
    (when-not (integrity-ok? (.getAbsolutePath snapshot))
      (throw (ex-info "Snapshot failed SQLite integrity check"
                      {:path (.getAbsolutePath snapshot)})))
    (when-not (or (nil? parent) (.isDirectory parent) (.mkdirs parent))
      (throw (ex-info (str "Could not create database directory "
                           (.getAbsolutePath parent))
                      {:path (.getAbsolutePath parent)})))
    (try
      (delete-quietly! temp)
      (delete-sidecars! temp)
      (Files/copy (.toPath snapshot) (.toPath temp)
                  (into-array java.nio.file.CopyOption
                              [StandardCopyOption/REPLACE_EXISTING]))
      (force-file! temp)
      (preserve-previous! db previous)
      (delete-sidecars! db)
      (move-into-place! temp db)
      (snapshot-info (.getAbsolutePath db))
      (catch Throwable t
        (delete-quietly! temp)
        (delete-sidecars! temp)
        (throw t)))))

(def snapshot-cli-options
  [["-d" "--db PATH" "Live SQLite database"]
   ["-o" "--out PATH" "Snapshot output path"]
   ["-p" "--parent-id ID" "Snapshot this one continues from"]
   ["-n" "--snapshot-id ID" "Snapshot identity (generated when omitted)"]
   ["-H" "--hostname NAME" "Machine that wrote the snapshot"]
   ["-w" "--written-at TIME" "ISO-8601 write time (generated when omitted)"]
   ["-a" "--app-version VERSION" "Hình Ảnh version"]
   ["-s" "--schema-version VERSION" "Database schema version"]
   ["-h" "--help"]])

(def restore-cli-options
  [["-d" "--db PATH" "Live SQLite database to replace"]
   ["-i" "--in PATH" "Snapshot to restore"]
   ["-h" "--help"]])

(def info-cli-options
  [["-d" "--db PATH" "Snapshot file"]
   ["-D" "--dir DIR" "Directory containing snapshots"]
   ["-h" "--help"]])

(defn- fail [message summary]
  (binding [*out* *err*]
    (println "Error:" message)
    (when summary
      (println)
      (println summary)))
  (System/exit 1))

(defn- parse-cli [args options]
  (let [{:keys [options arguments errors summary]} (parse-opts args options)]
    (cond
      (:help options) (do (println summary) (System/exit 0))
      (seq errors) (fail (str/join "; " errors) summary)
      (seq arguments) (fail (str "Unexpected arguments: " (str/join " " arguments))
                            summary)
      :else options)))

(defn- require-option [options key description]
  (or (get options key)
      (fail (str "Missing required option " description) nil)))

(defn run-snapshot [args]
  (let [options (parse-cli args snapshot-cli-options)
        db (require-option options :db "--db PATH")
        out (require-option options :out "--out PATH")
        result (create-snapshot!
                 db out
                 {:snapshot-id (:snapshot-id options)
                  :parent-id (:parent-id options)
                  :hostname (:hostname options)
                  :written-at (:written-at options)
                  :app-version (:app-version options)
                  :schema-version (:schema-version options)})]
    (println (json/generate-string result))
    result))

(defn run-restore [args]
  (let [options (parse-cli args restore-cli-options)
        db (require-option options :db "--db PATH")
        snapshot (require-option options :in "--in PATH")
        result (restore-snapshot! db snapshot)]
    (println (json/generate-string result))
    result))

(defn run-info [args]
  (let [options (parse-cli args info-cli-options)
        result (cond
                 (:db options) (or (snapshot-info (:db options))
                                   (fail (str "Snapshot not found: " (:db options)) nil))
                 (:dir options) (list-snapshot-info (:dir options))
                 :else (fail "Provide --db PATH or --dir DIR" nil))]
    (println (json/generate-string result))
    result))

(defn -main [& args]
  (try
    (case (first args)
      "snapshot" (run-snapshot (rest args))
      "restore" (run-restore (rest args))
      "info" (run-info (rest args))
      (fail (str "Unknown snapshot command: " (first args)) nil))
    (catch Throwable t
      (binding [*out* *err*]
        (println "Snapshot command failed:" (.getMessage t))
        (when-let [cause (.getCause t)]
          (println "Cause:" (.getMessage cause))))
      (System/exit 1))
    (finally
      ;; Clojure's agent send-off pool uses non-daemon threads; without this
      ;; a short CLI process lingers for the default 60 second timeout.
      (shutdown-agents))))
