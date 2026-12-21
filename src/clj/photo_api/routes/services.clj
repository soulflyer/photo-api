(ns photo-api.routes.services
  (:require [cheshire.core                     :as json]
            [clojure.string                    :as str]
            [compojure.api.sweet               :refer :all]
            [image-lib.images                  :as ilim]
            [image-lib.keywords                :as ilk]
            [image-lib.keywording-sets         :as ilks]
            [image-lib.preferences             :as ilpf]
            [image-lib.projects                :as ilpr]
            [image-lib.write                   :as ilwr]
            [photo-api.config                  :refer [env]]
            [photo-api.db.core                 :as db]
            [photo-api.routes.helpers.build    :as build]
            [photo-api.routes.helpers.keywords :as keywords]
            [photo-api.routes.helpers.open     :as open]
            [photo-api.routes.helpers.photos   :as photo-helpers]
            [photo-api.routes.helpers.projects :as projects]
            [ring.util.codec                   :refer [url-decode]]
            [ring.util.http-response           :refer [bad-request conflict no-content
                                                        not-found ok]]
            [schema.core                       :as s]))

;;; Request bodies

(s/defschema RatingBody
  {:rating s/Num})

(s/defschema TitleBody
  {:title s/Str})

(s/defschema CaptionBody
  {:caption s/Str})

(s/defschema AddPhotosBody
  {:keyword s/Str
   :photos  [s/Str]})

(s/defschema PhotosBody
  {:photos [s/Str]})

(s/defschema AddKeywordBody
  {:keyword s/Str
   :parent  s/Str})

(s/defschema PatchKeywordBody
  {(s/optional-key :name)   s/Str
   (s/optional-key :parent) s/Str})

(s/defschema MergeBody
  {:keep s/Str})

(s/defschema SampleBody
  {:sample s/Str})

(s/defschema PreferenceBody
  {:value s/Str})

(s/defschema OpenBody
  {:size  s/Str
   :files [s/Str]})

(s/defschema OpenProjectBody
  {:year    s/Str
   :month   s/Str
   :project s/Str})

(s/defschema BuildBody
  {:divecentre s/Str
   :filename   s/Str
   :files      [s/Str]})

(s/defschema KeywordingSetBody
  {:name     s/Str
   :keywords [(s/maybe s/Str)]
   (s/optional-key :shortcut) (s/maybe s/Str)})

(s/defschema KeywordingSetNameBody
  {:name s/Str})

(s/defschema RenameKeywordingSetBody
  {:from s/Str
   :to   s/Str})

(s/defschema AssignKeywordingSetSlotBody
  {:name     s/Str
   (s/optional-key :shortcut) (s/maybe s/Str)})

;;; Helpers

(defn- normalize-shortcut [shortcut]
  (some-> shortcut str/trim not-empty))

(defn- valid-shortcut? [shortcut]
  (or (nil? shortcut) (= 1 (count shortcut))))

(defn- photo-id [year month project photo]
  (str year month project photo))

(defn- photo-exists? [id]
  (some? (ilim/find-image db/db db/image-collection id)))

(defn- write-photo-field
  "Run `write-fn` against <id> when the photo exists."
  [year month project photo write-fn]
  (let [id (photo-id year month project photo)]
    (if (photo-exists? id)
      (do (write-fn id) (no-content))
      (not-found (str "Photo not found: " id)))))

(defn- validate-rating [rating]
  (when-not (<= 0 rating 5)
    (bad-request "Rating must be between 0 and 5")))

(defapi service-routes
  {:swagger {:ui "/swagger-ui"
             :spec "/swagger.json"
             :data
             {:info
              {:version "0.2.0"
               ;; Switch to correct title before lein uberjar
               ;; TODO Automate this so swagger page always shows dev or prod version. This may not be
               ;; possible, it looks like the routes are defined before the env service is started.
               :title "Photo API"
               ;; :title (:title env)
               :description "Access a SQLite database containing details of photos"}}}}

  (context "/api" []
    :tags ["projects"]
    (GET "/projects" []
      :return s/Str
      :summary "returns all projects"
      (ok (json/generate-string (ilpr/all-projects db/db "images"))))

    (context "/project" []
      :tags ["projects"]
      (GET "/:yr/:mo/:pr" [yr mo pr]
        :return s/Str
        :summary "returns all picture details for a project."
        (ok (json/generate-string (ilpr/project-images db/db "images" yr mo pr))))
      (GET "/maps" []
        :return s/Str
        :summary "returns a JSON map of the projects tree"
        (ok (json/generate-string (projects/project-map (ilpr/all-projects db/db "images"))))))

    (context "/photos" []
      :tags ["photos"]
      (context "/keyword" []
        (GET "/:keyword" [keyword]
          :return s/Str
          :summary "returns all the photos containing <keyword>"
          (ok
            (json/generate-string
              (ilim/find-images
                db/db
                db/image-collection
                :Keywords
                keyword))))
        (GET "/all/:keyword" [keyword]
          :return s/Str
          :summary "returns all the photos containing <keyword> and children of <keyword>"
          (ok
            (json/generate-string
              (ilim/find-all-images
                db/db
                db/image-collection
                db/keyword-collection
                keyword)))))

      ;; Batch keyword writes. Single-photo operations send a one-element
      ;; photos array.
      (PUT "/keywords" []
        :body [body AddPhotosBody]
        :summary "adds a keyword to the listed photos"
        (let [{:keys [keyword photos]} body
              missing (photo-helpers/missing-photos photos)]
          (if (seq missing)
            (not-found (str "Photos not found: " (str/join ", " missing)))
            (do
              (photo-helpers/add-keyword-to-photos keyword photos)
              (no-content)))))

      (DELETE "/keywords/:keyword" [keyword]
        :body [body PhotosBody]
        :summary "removes a keyword from the listed photos"
        (photo-helpers/remove-keyword-from-photos keyword (:photos body))
        (no-content))

      ;; Image field writes
      (PUT "/:year/:month/:project/:photo/rating" [year month project photo]
        :body [body RatingBody]
        :summary "sets the rating of a photo"
        (if-let [error (validate-rating (:rating body))]
          error
          (write-photo-field year month project photo
                             #(ilwr/write-rating db/db db/image-collection % (:rating body)))))

      (PUT "/:year/:month/:project/:photo/title" [year month project photo]
        :body [body TitleBody]
        :summary "sets the title of a photo"
        (write-photo-field year month project photo
                           #(ilwr/write-title db/db db/image-collection % (:title body))))

      (PUT "/:year/:month/:project/:photo/caption" [year month project photo]
        :body [body CaptionBody]
        :summary "sets the caption of a photo"
        (write-photo-field year month project photo
                           #(ilwr/write-caption db/db db/image-collection % (:caption body))))

      ;; Compatibility aliases for the old GET writes. Remove once the
      ;; frontend has been rebuilt and verified.
      (context "/write" []
        (GET "/rating/:year/:month/:project/:photo/:rating"
            [year month project photo rating]
          :return s/Str
          :summary "adds a rating to a photo"
          (let [id (str year month project photo)]
            (ok (str (ilwr/write-rating db/db db/image-collection id rating)))))
        (GET "/title/:year/:month/:project/:photo/:title"
            [year month project photo title]
          :return s/Str
          :summary "adds a title to a photo"
          (let [id (str year month project photo)]
            (ok (str (ilwr/write-title db/db db/image-collection id title)))))
        (GET "/caption/:year/:month/:project/:photo/:caption"
            [year month project photo caption]
          :return s/Str
          :summary "adds a caption to a photo"
          (let [id (str year month project photo)]
            (ok (str (ilwr/write-caption db/db db/image-collection id caption))))))
      (context "/add/keyword" []
        (GET "/:keyword/:photos" [keyword photos]
          :return s/Str
          :summary "adds a keyword to some photos, specified as a string containing the ids"
          (ok (photo-helpers/add-keyword keyword photos)))
        (GET "/:keyword/:year/:month/:project/:photo" [keyword year month project photo]
          :return s/Str
          :summary "adds a keyword to a specified photo"
          (ok (photo-helpers/add-keyword keyword year month project photo))))

      (context "/delete/keyword" []
        (GET "/:kw/:year/:month/:project/:photo" [kw year month project photo]
          :return s/Str
          :summary "deletes a keyword from a photo"
          (ok (photo-helpers/delete-keyword kw year month project photo)))
        (GET "/:kw/:photos" [kw photos]
          :return s/Str
          :summary "deletes a keyword from some photos"
          (ok (photo-helpers/delete-keyword-from-photos kw photos))))

      (GET "/:year/:month/:project/:version" [year month project version]
        :return s/Str
        :summary "returns the details for a picture."
        (ok (json/generate-string
              (ilim/find-image db/db "images" (str year month project version)))))
      (GET "/:year/:month/:project" [year month project]
        :return s/Str
        :summary "returns all picture details for a project."
        (ok (json/generate-string (ilim/images db/db "images" year month project))))
      (GET "/:year/:month" [year month]
        :return s/Str
        :summary "returns all picture details for a month."
        (ok (json/generate-string (ilim/images db/db "images" year month))))
      (GET "/:year" [year]
        :return s/Str
        :summary "returns all picture details for a year."
        (ok (json/generate-string (ilim/images db/db "images" year)))))

    (context "/keywords" []
      :tags ["keywords"]

      ;; Static keyword routes must precede /:keyword for the methods where
      ;; both patterns exist.
      (POST "/missing" []
        :summary "Adds any keywords found in photos but not already in the db"
        (keywords/add-missing!)
        (no-content))

      (DELETE "/unused" []
        :summary "CAUTION! Deletes all the keywords that are not in any photos."
        (keywords/delete-unused!)
        (no-content))

      (POST "/" []
        :body [body AddKeywordBody]
        :summary "adds <keyword> as a child of <parent>"
        (let [{:keys [keyword parent]} body]
          (cond
            (str/blank? keyword)
            (bad-request "Keyword must not be blank")

            (not (keywords/exists? parent))
            (not-found (str "Parent keyword not found: " parent))

            :else
            (do
              (keywords/add! parent keyword)
              (no-content)))))

      (PUT "/:keyword/sample" [keyword]
        :body [body SampleBody]
        :summary "Adds a sample picture to a keyword"
        (if (keywords/exists? keyword)
          (do
            (keywords/add-sample! keyword (:sample body))
            (no-content))
          (not-found (str "Keyword not found: " keyword))))

      (POST "/:keyword/merge" [keyword]
        :body [body MergeBody]
        :summary "merges 2 keywords, keeping the second"
        (let [keep (:keep body)]
          (if (and (keywords/exists? keyword) (keywords/exists? keep))
            (do
              (keywords/merge! keyword keep)
              (no-content))
            (not-found "One or both keywords not found"))))

      (PATCH "/:keyword" [keyword]
        :body [body PatchKeywordBody]
        :summary "renames or moves a keyword"
        (let [{:keys [name parent]} body]
          (cond
            (and (some? name) (str/blank? name))
            (bad-request "Keyword name must not be blank")

            (not (keywords/exists? keyword))
            (not-found (str "Keyword not found: " keyword))

            (and name parent)
            (bad-request "Specify only one of name or parent")

            (and (nil? name) (nil? parent))
            (bad-request "Specify name or parent")

            (and name (not= name keyword) (keywords/exists? name))
            (conflict (str "Keyword already exists: " name))

            name
            (do
              (keywords/rename! keyword name)
              (no-content))

            parent
            (if (keywords/exists? parent)
              (do
                (keywords/move! keyword (keywords/parent keyword) parent)
                (no-content))
              (bad-request (str "Parent keyword not found: " parent))))))

      (DELETE "/:keyword" [keyword]
        :summary "deletes a keyword, but only if it has no children"
        (cond
          (not (keywords/exists? keyword))
          (no-content)

          (keywords/has-children? keyword)
          (conflict (str "Keyword has children: " keyword))

          :else
          (do
            (keywords/delete! keyword)
            (no-content))))

      ;; Reads
      (GET "/:keyword" [keyword]
        :return s/Str
        :summary "returns a keyword object"
        (ok (json/generate-string (keywords/keyword keyword))))
      (GET "/:keyword/children" [keyword]
        :return s/Str
        :summary "returns the sub keywords of <kw>"
        (ok (json/generate-string (keywords/children keyword))))
      (GET "/:keyword/path" [keyword]
        :return s/Str
        :summary "returns the path to <keyword> as a vector"
        (ok (str (json/generate-string (ilk/keyword-path db/db db/keyword-collection keyword)))))
      (GET "/:keyword/best" [keyword]
        :return s/Str
        :summary "returns the selected, or best, image for <keyword>"
        (ok (keywords/best keyword)))
      (GET "/:keyword/best/map" [keyword]
        :return s/Str
        :summary "returns a map representing the selected, or best image for <keyword>"
        (ok (json/generate-string (keywords/best-map keyword))))
      (GET "/:keyword/best/all" [keyword]
        :return s/Str
        :summary "returns a list of the best image for a keyword and all sub keywords"
        (ok (json/generate-string (keywords/all-best keyword))))
      (GET "/all/" []
        :return s/Str
        :summary "returns all the keywords in the keyword-collection"
        (ok (json/generate-string (keywords/all))))
      (GET "/used/" []
        :return s/Str
        :summary "returns all keywords found in the image-collection"
        (ok (json/generate-string (keywords/used))))
      (GET "/unused/" []
        :return s/Str
        :summary "Returns a list of keywords that are in the db but not in any photos"
        (ok (json/generate-string (keywords/unused))))
      (GET "/map/" []
        :return s/Str
        :summary "returns a nested map of all the keywords"
        (ok (json/generate-string (keywords/dictionary "Root"))))

      ;; Compatibility aliases for the old GET writes. Remove once the
      ;; frontend has been rebuilt and verified.
      (GET "/add/:parent/:keyword" [parent keyword]
        :return s/Str
        :summary "adds <keyword> as child of <parent>"
        (if (str/blank? keyword)
          (bad-request "Keyword must not be blank")
          (ok (str (keywords/add! parent keyword)))))
      (GET "/delete/:keyword" [keyword]
        :return s/Str
        :summary "deletes a keyword, but only if it has no children"
        (ok (str (keywords/delete! keyword))))
      (GET "/move/:keyword/:old-parent/:new-parent" [keyword old-parent new-parent]
        :return s/Str
        :summary "Moves a keyword from old-parent to new-parent"
        (ok (str (keywords/move! keyword old-parent new-parent))))
      (GET "/rename/:old-name/:new-name" [old-name new-name]
        :return s/Str
        :summary "Renames a keyword in the db and in all pictures"
        (ok (str (keywords/rename! old-name new-name))))
      (GET "/merge/:dispose/:keep" [dispose keep]
        :return s/Str
        :summary "merges 2 keywords, keeping the second"
        (ok (str (keywords/merge! dispose keep))))
      (GET "/add/missing/" []
        :return s/Str
        :summary "Adds any keywords found in photos but not in already in the db"
        (ok (keywords/add-missing!)))
      (GET "/delete/unused/" []
        :return s/Str
        :summary "CAUTION! Deletes all the keywords that are not in any photos."
        (ok (keywords/delete-unused!)))
      (GET "/:kw/sample/:sample" [kw sample]
        :return s/Str
        :summary "Adds a sample picture to a keyword"
        (ok (keywords/add-sample! kw sample))))

    (context "/keywording-sets" []
      :tags ["keywording-sets"]
      (GET "/" []
        :return s/Str
        :summary "returns all stored keywording-sets"
        (ok (json/generate-string (ilks/all-sets db/db))))

      (PUT "/" []
        :body [body KeywordingSetBody]
        :summary "creates or replaces a keywording-set"
        (let [name     (str/trim (:name body))
              shortcut (normalize-shortcut (:shortcut body))]
          (cond
            (str/blank? name)
            (bad-request "Set name must not be blank")

            (not (valid-shortcut? shortcut))
            (bad-request "Shortcut must be a single character or nil")

            :else
            (let [keywords (try
                             (ilks/normalize-slots (:keywords body))
                             (catch clojure.lang.ExceptionInfo e
                               (if (= :duplicate-keyword (:type (ex-data e)))
                                 ::duplicate
                                 (throw e))))]
              (if (= ::duplicate keywords)
                (bad-request "Keyword must not appear in more than one slot")
                (do
                  (ilks/set! db/db name keywords shortcut)
                  (no-content)))))))

      (DELETE "/" []
        :body [body KeywordingSetNameBody]
        :summary "deletes a keywording-set"
        (let [name (str/trim (:name body))]
          (if (str/blank? name)
            (bad-request "Set name must not be blank")
            (do
              (ilks/delete! db/db name)
              (no-content)))))

      (POST "/rename" []
        :body [body RenameKeywordingSetBody]
        :summary "renames a keywording-set, preserving keywords and shortcut"
        (let [from (str/trim (:from body))
              to   (str/trim (:to body))]
          (if (or (str/blank? from) (str/blank? to))
            (bad-request "Set names must not be blank")
            (case (ilks/rename! db/db from to)
              :ok        (no-content)
              :not-found (not-found (str "Keywording-set not found: " from))
              :conflict  (conflict (str "Keywording-set already exists: " to))))))

      (PUT "/slot" []
        :body [body AssignKeywordingSetSlotBody]
        :summary "assigns or clears a keywording-set's shortcut slot"
        (let [name     (str/trim (:name body))
              shortcut (normalize-shortcut (:shortcut body))]
          (cond
            (str/blank? name)
            (bad-request "Set name must not be blank")

            (not (valid-shortcut? shortcut))
            (bad-request "Shortcut must be a single character or nil")

            :else
            (case (ilks/assign-slot! db/db name shortcut)
              :ok        (no-content)
              :not-found (not-found (str "Keywording-set not found: " name)))))))

    (context "/preferences" []
      :tags ["preferences"]
      (GET "/:pref" [pref]
        :return s/Str
        :summary "Get a stored preference."
        (ok (ilpf/preference db/db "preferences" pref)))

      (PUT "/:pref" [pref]
        :body [body PreferenceBody]
        :summary "Set a preference."
        (ilpf/preference! db/db "preferences" pref (:value body))
        (no-content))

      ;; Compatibility alias for the old GET write. Remove once the frontend
      ;; has been rebuilt and verified.
      (GET "/set/:pref/:value" [pref value]
        :return s/Str
        :summary "Set a preference."
        (ok (str (ilpf/preference! db/db "preferences" pref value)))))

    (context "/open" []
      :tags ["open"]
      (POST "/" []
        :body [body OpenBody]
        :summary "Opens a list of files in an external viewer."
        (ok (open/open-files (:size body) (:files body))))

      (POST "/project" []
        :body [body OpenProjectBody]
        :summary "Open a project in external program."
        (ok (open/open-project (:year body) (:month body) (:project body))))

      ;; Compatibility aliases for the old GET side-effecting routes.
      (GET "/:size/:filelist" [size filelist]
        :return s/Str
        :summary "Opens a list (space separated url-encoded) of files in an external viewer."
        (ok (open/open-files size (str/split (url-decode filelist) #" "))))
      (GET "/project/:yr/:mo/:pr" [yr mo pr]
        :return s/Str
        :summary "Open a project in external program."
        (ok (open/open-project yr mo pr))))

    (context "/build" []
      :tags ["build"]
      (POST "/json" []
        :body [body BuildBody]
        :summary "creates a JSON file containing the listed pics."
        (ok (build/build-json (:divecentre body) (:filename body) (:files body))))

      ;; Compatibility alias for the old GET side-effecting route.
      (GET "/json/:divecentre/:filename/:filelist" [divecentre filename filelist]
        :return s/Str
        :summary "creates a JSON file containing the pics in filelist."
        (ok (build/build-json divecentre filename
                              (str/split (url-decode filelist) #" ")))))))
