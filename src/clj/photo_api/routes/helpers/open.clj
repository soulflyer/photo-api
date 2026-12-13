(ns photo-api.routes.helpers.open
  (:require [photo-api.db.core :as db]
            [clojure.string :as str]
            [clojure.java.shell :refer [sh]]))

(def viewer 
  (if (sh "which" "open")
    "open"
    "xdg-open"))

(defn open-project [year month project]
  (let [path (str (db/medium-dir db/db db/preference-collection)
                  "/"
                  year "/" month "/" project)
        files (str/split (:out (sh "ls" path)) #"\n")
        paths (reduce #(str %1 " " %2) (map #(str path "/" %) files))]
    (sh "xargs" viewer :in paths)
    (str "Opening " paths " with " viewer ":")))

(defn open-files
  "Open a list of files, given as relative pathnames without the .jpg
  extension, in an external viewer."
  [size files]
  ;;TODO size is ignored and always opens medium
  (let [path  (db/medium-dir db/db db/preference-collection)
        paths (str/join " " (map #(str path "/" % ".jpg") files))]
    (sh "sh" "-c" (str viewer " " paths))
    (str "Opening " paths)))
