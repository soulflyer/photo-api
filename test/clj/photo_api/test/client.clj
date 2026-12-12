(ns photo-api.test.client
  "Small helpers for calling the API through ring-mock."
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [photo-api.handler :as handler]
            [ring.mock.request :as mock]))

(defn body-str [response]
  (let [body (:body response)]
    (if (string? body) body (slurp body))))

(defn parse-json [s]
  (try
    (json/parse-string s true)
    (catch Exception _ nil)))

(defn unwrap-json
  "The API returns already-serialised JSON strings, so the response body is a
  JSON string containing JSON. Parse it and unwrap one encoded layer."
  [body]
  (let [value (parse-json body)]
    (if (string? value)
      (or (parse-json value) value)
      value)))

(defn call
  "Invoke the app handler for `method` and `uri`, optionally sending `body`
  as JSON."
  ([method uri]
   (handler/app (mock/request method uri)))
  ([method uri body]
   (handler/app (mock/json-body (mock/request method uri) body))))

(defn response
  "Like `call`, but also returns `:body` as a string and `:json` parsed from
  the body (nil when the body is not JSON)."
  ([method uri]
   (response method uri nil))
  ([method uri body]
   (let [response (call method uri body)
         body     (body-str response)]
     (assoc response
            :body body
            :json (unwrap-json body)))))

(defn get-json [uri]
  (response :get uri))

(defn header
  "Case-insensitive response header lookup."
  [response name]
  (let [name (str/lower-case name)]
    (some (fn [[k v]] (when (= name (str/lower-case k)) v))
          (:headers response))))
