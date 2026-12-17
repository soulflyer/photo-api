(ns photo-api.export
  "Export the public, read-only gallery data.

  Reads the SQLite database directly (without starting mount components or
  the web server) and writes the same JSON payloads the API returns for
  reads, after applying the publication policy. Output is written to a
  temporary directory and swapped into place only when the whole export
  succeeds."
  (:require [cheshire.core :as json]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.tools.cli :refer [parse-opts]]
            [next.jdbc :as jdbc]
            [next.jdbc.result-set :as rs])
  (:import (java.io File)
           (java.math BigInteger)
           (java.nio.file Files StandardCopyOption)
           (java.security MessageDigest)
           (java.text Normalizer Normalizer$Form)
           (java.time Instant ZoneOffset)
           (java.time.format DateTimeFormatter)
           (java.util Locale)))

(def default-policy
  {:exclude-image-keywords ["People" "Taken by" "22 West View"]
   :min-rating 3
   :publish-captions? true
   :publish-titles? true
   :publish-ratings? true
   :publish-dimensions? true
   :indexable? true})

(def default-image-base "https://soulflyer.co.uk/photos")

(def ^:private row-opts
  {:builder-fn rs/as-unqualified-kebab-maps})

(def cli-options
  [["-d" "--db PATH" "SQLite database (default ~/Pictures/photos.db)"]
   ["-o" "--out DIR" "Output directory (for example gallery/data)"]
   ["-p" "--policy PATH" "Publication policy EDN file (defaults to built-in policy)"]
   ["-r" "--min-rating N" "Minimum rating, inclusive"
    :parse-fn #(Long/parseLong %)
    :validate [#(<= 0 %) "must be zero or greater"]]
   ["-b" "--image-base URL" "Base URL for the photo files"]
   ["-h" "--help"]])

(defn- fail
  ([message] (fail message nil))
  ([message summary]
   (binding [*out* *err*]
     (println "Error:" message)
     (when summary
       (println)
       (println summary)))
   (System/exit 1)))

(defn- expand-home [path]
  (if (str/starts-with? path "~/")
    (str (System/getProperty "user.home") (subs path 1))
    path))

(defn- require-file [path description]
  (let [file (io/file (expand-home path))]
    (when-not (.isFile file)
      (throw (ex-info (str description " not found: " (.getAbsolutePath file)) {:path path})))
    (.getAbsoluteFile file)))

(defn- require-dir [path description]
  (let [file (io/file path)]
    (when-not (.exists file)
      (throw (ex-info (str description " not found: " (.getAbsolutePath file)) {:path path})))
    (.getAbsoluteFile file)))

(defn- load-policy [options]
  (let [file-policy (if-let [path (:policy options)]
                      (let [file (require-file path "Policy file")]
                        (try
                          (edn/read-string (slurp file))
                          (catch Exception e
                            (throw (ex-info (str "Could not read policy file " (.getAbsolutePath file) ": "
                                                 (.getMessage e))
                                            {:path path} e)))))
                      {})
        _ (when-not (map? file-policy)
            (throw (ex-info "Policy file must contain an EDN map" {:path (:policy options)})))
        policy (merge default-policy file-policy)
        policy (cond-> policy
                 (some? (:min-rating options)) (assoc :min-rating (:min-rating options)))]
    (when-not (and (number? (:min-rating policy))
                   (sequential? (:exclude-image-keywords policy))
                   (every? string? (:exclude-image-keywords policy)))
      (throw (ex-info "Policy must provide numeric :min-rating and a vector of string :exclude-image-keywords"
                      {:policy policy})))
    (doseq [k [:publish-captions? :publish-titles? :publish-ratings?
               :publish-dimensions? :indexable?]]
      (when-not (boolean? (get policy k))
        (throw (ex-info (str "Policy " k " must be true or false") {:policy policy}))))
    policy))

(defn- read-db [^File db-file]
  (let [ds (jdbc/get-datasource
             {:jdbcUrl (str "jdbc:sqlite:" (.getAbsolutePath db-file)
                            "?busy_timeout=5000&foreign_keys=on")})]
    {:keywords (jdbc/execute! ds ["select name, sample from keywords order by rowid"] row-opts)
     :keyword-parents (jdbc/execute! ds ["select parent, child from keyword_parents order by rowid"] row-opts)
     :images (jdbc/execute! ds ["select id, year, month, project, version, rating, object_name, caption
                                 from images order by rowid"] row-opts)
     :image-keywords (jdbc/execute! ds ["select image_id, keyword from image_keywords order by rowid"] row-opts)
     :image-metadata (jdbc/execute! ds ["select image_id, field, value from image_metadata
                                         where field in ('Image-Width', 'Image-Height')
                                         order by rowid"] row-opts)}))

(defn- sha1-hex [s]
  (let [digest (MessageDigest/getInstance "SHA-1")
        bytes  (.digest digest (.getBytes (str s) "UTF-8"))]
    (format "%040x" (BigInteger. 1 bytes))))

(defn- keyword-file-id [keyword]
  (str "k" (subs (sha1-hex keyword) 0 12)))

(defn- sample->id
  "Mirror the API's path->id: remove slashes and any suffix after the last dot."
  [sample]
  (let [joined (str/replace sample "/" "")
        dot    (str/last-index-of joined ".")]
    (if (and dot (pos? dot))
      (subs joined 0 dot)
      joined)))

(defn- path-key [pic]
  [(:year pic) (:month pic) (:project pic) (:version pic)])

(defn- keyword-closure
  "All names reachable from the given roots in the keyword graph, including the roots."
  [children roots]
  (loop [stack (vec roots)
         seen  #{}]
    (if-let [kw (peek stack)]
      (if (contains? seen kw)
        (recur (pop stack) seen)
        (recur (into (pop stack) (get children kw)) (conj seen kw)))
      seen)))

(defn- keyword-norm
  "Normalize a keyword for matching case or Unicode-normalization variants."
  [keyword]
  (-> (Normalizer/normalize (str keyword) Normalizer$Form/NFC)
      (.toLowerCase Locale/ROOT)))

(defn- canonical-keyword-fn
  "Resolve image keyword spellings to the exact keyword-table name where a
  case or Unicode-normalization variant exists. Exact names always win."
  [keyword-names]
  (let [by-norm (reduce (fn [m kw]
                          (update m (keyword-norm kw) (fnil conj []) kw))
                        {} keyword-names)]
    (fn [kw]
      (if (contains? keyword-names kw)
        kw
        (let [matches (get by-norm (keyword-norm kw))]
          (if (= 1 (count matches))
            (first matches)
            kw))))))

(defn- reachable-keywords
  "Keywords reachable from Root, matching the API dictionary tree."
  [children]
  (keyword-closure children ["Root"]))

(defn- build-tree
  "Build the nested keyword map, merging the kept keyword graph with sample/best
  choices. Multi-parent keywords appear under each parent like the API's
  dictionary response."
  [root children kept sample-for best-for]
  (letfn [(node [kw]
            (let [kids (->> (get children kw)
                            (filter kept)
                            sort)
                  m    (cond-> {"name" kw}
                         (sample-for kw) (assoc "sample" (sample-for kw))
                         (seq kids)      (assoc "children" (mapv node kids)))]
              m))]
    (node root)))

(defn- compact-image [pic policy]
  (let [{:keys [id year month project version rating width height
                object-name caption keywords]} pic]
    (cond-> (assoc (sorted-map)
                   "_id" id
                   "Year" year
                   "Month" month
                   "Project" project
                   "Version" version
                   "Keywords" keywords)
      (:publish-ratings? policy) (assoc "Rating" rating)
      (and (:publish-dimensions? policy) (some? width))
      (assoc "Image-Width" width)
      (and (:publish-dimensions? policy) (some? height))
      (assoc "Image-Height" height)
      (and (:publish-titles? policy) (some? object-name))
      (assoc "Object-Name" object-name)
      (and (:publish-captions? policy) (some? caption))
      (assoc "Caption-Abstract" caption))))

(defn- write-json! [^File file data]
  (when-let [parent (.getParentFile file)]
    (when-not (or (.isDirectory parent) (.mkdirs parent))
      (throw (ex-info (str "Could not create directory " (.getAbsolutePath parent)) {}))))
  (with-open [w (io/writer file :encoding "UTF-8")]
    (json/generate-stream data w)))

(defn- delete-tree! [^File file]
  (when (.exists file)
    (when (.isDirectory file)
      (doseq [child (.listFiles file)]
        (delete-tree! child)))
    (when-not (.delete file)
      (throw (ex-info (str "Could not delete " (.getAbsolutePath file)) {})))))

(defn- move-dir! [^File from ^File to]
  (Files/move (.toPath from) (.toPath to)
              (into-array StandardCopyOption [StandardCopyOption/ATOMIC_MOVE])))

(defn- swap-into-place! [^File tmp ^File out]
  (let [parent  (.getParentFile out)
        backup  (io/file parent (str "." (.getName out) ".old-" (System/nanoTime)))]
    (when (.exists backup)
      (delete-tree! backup))
    (when (.exists out)
      (move-dir! out backup))
    (try
      (move-dir! tmp out)
      (catch Throwable t
        (when (.exists backup)
          (try
            (move-dir! backup out)
            (catch Throwable _)))
        (throw t)))
    (delete-tree! backup)))

(defn- assert-public! [kept-images excluded-closure kept-keywords tree]
  (when (empty? kept-images)
    (throw (ex-info "No images survived the publication policy" {})))
  (doseq [pic kept-images]
    (when-not (and (number? (:rating pic)) (>= (:rating pic) (:min-rating pic)))
      (throw (ex-info "Exported image failed the rating cutoff" {:image (:id pic)})))
    (when (some excluded-closure (:keywords pic))
      (throw (ex-info "Exported image contains an excluded keyword"
                      {:image (:id pic) :keywords (:keywords pic)}))))
  (when (some excluded-closure kept-keywords)
    (throw (ex-info "Excluded keyword survived in the keyword set"
                    {:keywords (filter excluded-closure kept-keywords)})))
  (letfn [(walk [node]
            (when (excluded-closure (:name node))
              (throw (ex-info "Excluded keyword survived in the keyword tree"
                              {:keyword (:name node)})))
            (doseq [child (:children node)]
              (walk child)))]
    (walk tree)))

(defn- build-export [raw-db policy image-base]
  (let [excluded-roots (vec (:exclude-image-keywords policy))
        keyword-names  (set (map :name (:keywords raw-db)))
        missing-roots  (remove keyword-names excluded-roots)
        _              (when (seq missing-roots)
                         (throw (ex-info (str "Exclusion roots not found in keywords table: "
                                              (str/join ", " missing-roots))
                                         {:missing missing-roots})))
        children       (reduce (fn [m {:keys [parent child]}]
                                 (update m parent (fnil conj []) child))
                               {} (:keyword-parents raw-db))
        _              (when-not (contains? keyword-names "Root")
                         (throw (ex-info "Keyword tree has no Root entry" {})))
        excluded       (keyword-closure children excluded-roots)
        reachable      (reachable-keywords children)
        all-kept-keywords (vec (sort (remove excluded reachable)))
        all-kept-set      (set all-kept-keywords)
        canonical-kw   (canonical-keyword-fn keyword-names)
        image-keywords (mapv #(update % :keyword canonical-kw) (:image-keywords raw-db))
        direct         (reduce (fn [m {:keys [image-id keyword]}]
                                 (if (contains? all-kept-set keyword)
                                   (update m keyword (fnil conj #{}) image-id)
                                   m))
                               {} image-keywords)
        raw-keywords   (reduce (fn [m {:keys [image-id keyword]}]
                                 (update m image-id (fnil conj []) keyword))
                               {} image-keywords)
        metadata       (reduce (fn [m {:keys [image-id field value]}]
                                 (case field
                                   "Image-Width"  (assoc-in m [image-id :width] value)
                                   "Image-Height" (assoc-in m [image-id :height] value)
                                   m))
                               {} (:image-metadata raw-db))
        samples        (reduce (fn [m {:keys [name sample]}]
                                 (if (some? sample) (assoc m name sample) m))
                               {} (:keywords raw-db))
        kept-images    (reduce
                         (fn [out {:keys [id year month project version rating
                                          object-name caption]}]
                           (let [kws      (->> (get raw-keywords id [])
                                               (remove excluded)
                                               vec)
                                 meta     (get metadata id)
                                 keep?    (and (number? rating)
                                               (>= rating (:min-rating policy))
                                               (not-any? excluded (get raw-keywords id)))]
                             (if keep?
                               (conj out {:id id
                                          :year year
                                          :month month
                                          :project project
                                          :version version
                                          :rating rating
                                          :object-name object-name
                                          :caption caption
                                          :width (:width meta)
                                          :height (:height meta)
                                          :keywords kws
                                          :path (str year "/" month "/" project "/" version)
                                          :compact (compact-image
                                                     {:id id :year year :month month
                                                      :project project :version version
                                                      :rating rating :width (:width meta)
                                                      :height (:height meta)
                                                      :object-name object-name :caption caption
                                                      :keywords kws}
                                                     policy)})
                               out)))
                         [] (:images raw-db))
        kept-ids       (set (map :id kept-images))
        image-by-id    (into {} (map (juxt :id identity)) kept-images)
        keyword-closures (into {}
                               (map (fn [kw]
                                      [kw (keyword-closure children [kw])]))
                               all-kept-keywords)
        keyword-images (into {}
                             (map (fn [kw]
                                    (let [ids (reduce
                                                (fn [acc child]
                                                  (into acc (get direct child #{})))
                                                #{}
                                                (get keyword-closures kw))]
                                      [kw (->> ids
                                               (keep image-by-id)
                                               (sort-by path-key)
                                               vec)])))
                             all-kept-keywords)
        ;; Keywords with no pictures anywhere in their subtree would only add
        ;; empty entries to the public tree, so drop them before building the
        ;; index and the per-keyword files.
        kept-keywords  (->> all-kept-keywords
                            (filter #(seq (get keyword-images %)))
                            vec)
        kept-set       (set kept-keywords)
        best-images    (into {}
                             (map (fn [kw]
                                    (let [stored (get samples kw)
                                          stored-id (some-> stored sample->id)
                                          stored-img (get image-by-id stored-id)
                                          candidate (or stored-img
                                                        (last (sort-by (juxt :rating :path)
                                                                       (get keyword-images kw))))]
                                      [kw candidate]))
                             kept-keywords))
        sample-for     (into {}
                             (map (fn [kw]
                                    (let [stored (get samples kw)
                                          stored-img (get image-by-id (some-> stored sample->id))
                                          best (get best-images kw)]
                                      [kw (cond
                                            stored-img stored
                                            best (:path best)
                                            :else nil)])))
                             kept-keywords)
        best-for       (into {} (map (fn [kw] [kw (some-> (get best-images kw) :compact)]))
                             kept-keywords)
        tree           (build-tree "Root" children kept-set sample-for best-for)
        keyword-ids    (into {}
                             (map (fn [kw] [kw (keyword-file-id kw)]))
                             kept-keywords)
        _              (when-not (= (count keyword-ids) (count (set (vals keyword-ids))))
                         (throw (ex-info "Duplicate keyword file ids" {})))
        project-groups (group-by (juxt :year :month :project) kept-images)
        project-images (into {}
                             (map (fn [[k pics]]
                                    (let [[year month project] k]
                                      [k (mapv :compact (sort-by path-key pics))])))
                             project-groups)
        years          (->> project-groups
                            keys
                            (map first)
                            set
                            sort)
        projects-json  {"years"
                        (mapv (fn [year]
                                (let [months (->> project-groups
                                                  keys
                                                  (filter #(= year (first %)))
                                                  (map second)
                                                  set
                                                  sort)]
                                  {"year" year
                                   "months"
                                   (mapv (fn [month]
                                           (let [projects (->> project-groups
                                                               keys
                                                               (filter #(and (= year (first %))
                                                                             (= month (second %))))
                                                               (map #(nth % 2))
                                                               sort
                                                               vec)]
                                             {"month" month
                                              "projects" projects}))
                                         months)}))
                              years)}
        keyword-index  (into (sorted-map) keyword-ids)
        counts         {:images (count kept-images)
                        :projects (count project-groups)
                        :keywords (count kept-keywords)}
        exported-at    (.format DateTimeFormatter/ISO_INSTANT (Instant/now))
        version-ts     (.format (.withZone (DateTimeFormatter/ofPattern "yyyy-MM-dd'T'HH-mm-ss'Z'")
                                           ZoneOffset/UTC)
                                (Instant/now))
        version        (str version-ts "-" (subs (sha1-hex version-ts) 0 6))
        manifest       (sorted-map
                         "version" version
                         "exported-at" exported-at
                         "image-base" image-base
                         "counts" (sorted-map "images" (:images counts)
                                              "projects" (:projects counts)
                                              "keywords" (:keywords counts))
                         "policy" (sorted-map
                                    "exclude-image-keywords" excluded-roots
                                    "min-rating" (:min-rating policy)
                                    "publish-captions?" (:publish-captions? policy)
                                    "publish-titles?" (:publish-titles? policy)
                                    "publish-ratings?" (:publish-ratings? policy)
                                    "publish-dimensions?" (:publish-dimensions? policy)
                                    "indexable?" (:indexable? policy)))]
    (assert-public! (map #(assoc % :min-rating (:min-rating policy)) kept-images)
                    excluded kept-keywords tree)
    (doseq [pic kept-images]
      (when (or (str/includes? (:project pic) "/")
                (str/includes? (:month pic) "/")
                (str/includes? (:year pic) "/"))
        (throw (ex-info "Path segment contains a slash" {:image (:id pic)}))))
    {:policy policy
     :manifest manifest
     :projects projects-json
     :tree tree
     :keyword-index keyword-index
     :keyword-ids keyword-ids
     :project-images project-images
     :keyword-images (into {} (map (fn [[kw pics]] [kw (mapv :compact pics)]))
                           keyword-images)
     :best-for best-for
     :counts counts}))

(defn- write-export! [^File dir built]
  (let [{:keys [keyword-ids project-images keyword-images best-for]} built]
    (write-json! (io/file dir "projects.json") (:projects built))
    (write-json! (io/file dir "keywords.json") (:tree built))
    (write-json! (io/file dir "keyword-index.json") (:keyword-index built))
    (write-json! (io/file dir "manifest.json") (:manifest built))
    (doseq [[[year month project] pics] project-images]
      (write-json! (io/file dir "photos" year month (str project ".json")) pics))
    (doseq [[kw id] keyword-ids]
      (write-json! (io/file dir "keyword-photos" (str id ".json"))
                   (get (:keyword-images built) kw []))
      (write-json! (io/file dir "keywords" id "best.json")
                   (get best-for kw)))))

(defn- run-export! [options]
  (let [db-file   (require-file (or (:db options) "~/Pictures/photos.db") "Database")
        policy    (load-policy options)
        image-base (or (:image-base options) default-image-base)
        out       (if (:out options)
                    (io/file (:out options))
                    (throw (ex-info "Output directory is required (--out DIR)" {})))
        out       (.getAbsoluteFile out)
        parent    (.getParentFile out)
        tmp       (io/file parent (str "." (.getName out) ".tmp-" (System/nanoTime)))
        raw-db    (read-db db-file)
        built     (build-export raw-db policy image-base)]
    (when-not (.mkdirs tmp)
      (throw (ex-info (str "Could not create temporary directory " (.getAbsolutePath tmp)) {})))
    (try
      (write-export! tmp built)
      (swap-into-place! tmp out)
      (catch Throwable t
        (try (delete-tree! tmp) (catch Throwable _))
        (throw t)))
    (assoc built :out (.getAbsolutePath out))))

(defn -main [& args]
  (let [{:keys [options arguments errors summary]} (parse-opts args cli-options)
        valid? (and (not (:help options))
                    (empty? errors)
                    (empty? arguments)
                    (:out options))]
    (cond
      (:help options)
      (println summary)

      (not valid?)
      (fail (str/join "; " (concat errors
                                  (when (seq arguments)
                                    [(str "Unexpected arguments: " (str/join " " arguments))])
                                  (when-not (:out options)
                                    ["Missing required option --out DIR"])))
            summary)

      :else
      (try
        (let [{:keys [counts out manifest]} (run-export! options)]
          (println (format "Exported %d images, %d projects and %d keywords to %s"
                           (:images counts) (:projects counts) (:keywords counts) out))
          (println (str "Version: " (get manifest "version"))))
        (catch Throwable t
          (binding [*out* *err*]
            (println "Export failed:" (.getMessage t))
            (when-let [cause (.getCause t)]
              (println "Cause:" (.getMessage cause))))
          (System/exit 1))))))
