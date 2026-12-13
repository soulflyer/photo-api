(ns photo-api.routes.helpers.photos
  (:require [clojure.string    :as str]
            [ring.util.codec   :refer [url-decode]]
            [image-lib.core    :as ilc]
            [image-lib.images  :as ili]
            [photo-api.db.core :as db]))

(defn add-keyword
  "add <keyword> to the keywords field of the db entry for photo or photos.
  Compatibility helper for the old GET routes: the photo list is a
  space-separated string."
  ([keyword year month project photo]
   (ilc/add-keyword-to-photo db/db db/image-collection keyword
                             (str year month project photo))
   (str "adding " keyword " to " photo))
  ([keyword photos]
   (let [files (str/split (url-decode photos) #" ")]
     (doall (map #(ilc/add-keyword-to-photo db/db db/image-collection keyword %) files))
     (str "adding " keyword " to " (count files) " photos. " (first files)))))

(defn add-keyword-to-photos
  "Add <keyword> to each photo id in <photos>."
  [keyword photos]
  (doseq [photo photos]
    (ilc/add-keyword-to-photo db/db db/image-collection keyword photo))
  (count photos))

(defn delete-keyword
  "remove <keyword> from the photo given"
  [keyword year month project photo]
  (let [id (str year month project photo)]
    (ilc/remove-keyword-from-photo db/db db/image-collection keyword id)
    (str "Deleted " keyword " from " id)))

(defn delete-keyword-from-photos
  "remove <keyword> from the set of photos given. Compatibility helper for
  the old GET route: the photo list is a space-separated string."
  [kw photos]
  (let [files (str/split (url-decode photos) #" ")]
    (doall (map #(ilc/remove-keyword-from-photo db/db db/image-collection kw %) files))
    (str "removing " kw)))

(defn remove-keyword-from-photos
  "Remove <keyword> from each photo id in <photos>."
  [keyword photos]
  (doseq [photo photos]
    (ilc/remove-keyword-from-photo db/db db/image-collection keyword photo))
  (count photos))

(defn missing-photos
  "Return the photo ids that do not exist in the images table."
  [photos]
  (vec (remove #(some? (ili/find-image db/db db/image-collection %)) photos)))
