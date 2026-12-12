(ns photo-api.test.handler
  "Route tests against a temporary SQLite database.

  This is the place to add API route tests. The fixture quarantines the live
  database; see `photo-api.test.fixtures`."
  (:require [cheshire.core :as json]
            [clojure.test :refer :all]
            [photo-api.handler :as handler]
            [photo-api.test.fixtures :as fixtures]
            [ring.mock.request :as mock]))

(use-fixtures :once fixtures/with-temporary-database)

(defn- body-str [response]
  (let [body (:body response)]
    (if (string? body) body (slurp body))))

(defn- parse-json [s]
  (try
    (json/parse-string s true)
    (catch Exception _ nil)))

(defn- unwrap-json
  "The API returns already-serialised JSON strings, so the response body is a
  JSON string containing JSON. Parse it and unwrap one encoded layer."
  [body]
  (let [value (parse-json body)]
    (if (string? value)
      (or (parse-json value) value)
      value)))

(defn- json-response
  "Issue a GET, returning the response with `:body` as a string and `:json`
  as the parsed body (nil when the body is not JSON)."
  [uri]
  (let [response (handler/app (mock/request :get uri))
        body     (body-str response)]
    (assoc response
           :body body
           :json (unwrap-json body))))

(deftest test-app
  (testing "main route"
    (let [response (handler/app (mock/request :get "/"))]
      (is (= 200 (:status response)))))

  (testing "not-found route"
    (let [response (handler/app (mock/request :get "/invalid"))]
      (is (= 404 (:status response))))))

(deftest test-project-reads
  (testing "GET /api/projects"
    (let [{:keys [status json]} (json-response "/api/projects")]
      (is (= 200 status))
      (is (= ["2024/01/test_project"] json))))

  (testing "GET /api/project/:year/:month/:project"
    (let [{:keys [status json]} (json-response "/api/project/2024/01/test_project")]
      (is (= 200 status))
      (is (= #{"202401test_project0001" "202401test_project0002"}
             (set (map :_id json)))))))

(deftest test-photo-reads
  (testing "GET /api/photos/:year"
    (let [{:keys [status json]} (json-response "/api/photos/2024")]
      (is (= 200 status))
      (is (= 2 (count json)))))

  (testing "GET /api/photos/:year/:month/:project"
    (let [{:keys [status json]} (json-response "/api/photos/2024/01/test_project")]
      (is (= 200 status))
      (is (= #{"202401test_project0001" "202401test_project0002"}
             (set (map :_id json))))))

  (testing "GET /api/photos/:year/:month/:project/:version"
    (let [{:keys [status json]} (json-response "/api/photos/2024/01/test_project/0001")]
      (is (= 200 status))
      (is (= "202401test_project0001" (:_id json)))
      (is (= "2024" (:Year json)))
      (is (= "test_project" (:Project json)))
      (is (= 3.0 (:Rating json)))
      (is (= "Fish one" (:Object-Name json)))
      (is (= ["Fish"] (:Keywords json))))))

(deftest test-keyword-reads
  (testing "GET /api/keywords/:keyword"
    (let [{:keys [status json]} (json-response "/api/keywords/Fish")]
      (is (= 200 status))
      (is (= "Fish" (:_id json)))
      (is (= [] (:sub json)))))

  (testing "GET /api/keywords/:keyword/children"
    (let [{:keys [status json]} (json-response "/api/keywords/Animals/children")]
      (is (= 200 status))
      (is (contains? (set json) "Fish"))))

  (testing "GET /api/keywords/:keyword/path"
    (let [{:keys [status json]} (json-response "/api/keywords/Fish/path")]
      (is (= 200 status))
      (is (= ["Animals" "Fish"] json)))))

(deftest test-preference-reads
  (testing "GET /api/preferences/:pref"
    (let [{:keys [status json]} (json-response "/api/preferences/external-viewer")]
      (is (= 200 status))
      (is (= "/bin/true" json)))))
