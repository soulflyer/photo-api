(ns photo-api.test.handler
  "Read-only route tests against a temporary SQLite database.

  Write contracts live in `photo-api.test.writes`; CORS in
  `photo-api.test.cors`."
  (:require [clojure.test :refer :all]
            [photo-api.test.client :as client]
            [photo-api.test.fixtures :as fixtures]))

(use-fixtures :once fixtures/with-temporary-database)

(deftest test-app
  (testing "main route"
    (let [response (client/call :get "/")]
      (is (= 200 (:status response)))))

  (testing "not-found route"
    (let [response (client/call :get "/invalid")]
      (is (= 404 (:status response))))))

(deftest test-health
  (testing "GET /health"
    (let [{:keys [status json]} (client/get-json "/health")]
      (is (= 200 status))
      (is (= {:status "ok"} json)))))

(deftest test-project-reads
  (testing "GET /api/projects"
    (let [{:keys [status json]} (client/get-json "/api/projects")]
      (is (= 200 status))
      (is (= ["2024/01/test_project"] json))))

  (testing "GET /api/project/:year/:month/:project"
    (let [{:keys [status json]} (client/get-json "/api/project/2024/01/test_project")]
      (is (= 200 status))
      (is (= #{"202401test_project0001" "202401test_project0002"}
             (set (map :_id json)))))))

(deftest test-photo-reads
  (testing "GET /api/photos/:year"
    (let [{:keys [status json]} (client/get-json "/api/photos/2024")]
      (is (= 200 status))
      (is (= 2 (count json)))))

  (testing "GET /api/photos/:year/:month/:project"
    (let [{:keys [status json]} (client/get-json "/api/photos/2024/01/test_project")]
      (is (= 200 status))
      (is (= #{"202401test_project0001" "202401test_project0002"}
             (set (map :_id json))))))

  (testing "GET /api/photos/:year/:month/:project/:version"
    (let [{:keys [status json]} (client/get-json "/api/photos/2024/01/test_project/0001")]
      (is (= 200 status))
      (is (= "202401test_project0001" (:_id json)))
      (is (= "2024" (:Year json)))
      (is (= "test_project" (:Project json)))
      (is (= 3.0 (:Rating json)))
      (is (= "Fish one" (:Object-Name json)))
      (is (= ["Fish"] (:Keywords json))))))

(deftest test-keyword-reads
  (testing "GET /api/keywords/:keyword"
    (let [{:keys [status json]} (client/get-json "/api/keywords/Fish")]
      (is (= 200 status))
      (is (= "Fish" (:_id json)))
      (is (= [] (:sub json)))))

  (testing "GET /api/keywords/:keyword/children"
    (let [{:keys [status json]} (client/get-json "/api/keywords/Animals/children")]
      (is (= 200 status))
      (is (contains? (set json) "Fish"))))

  (testing "GET /api/keywords/:keyword/path"
    (let [{:keys [status json]} (client/get-json "/api/keywords/Fish/path")]
      (is (= 200 status))
      (is (= ["Animals" "Fish"] json)))))

(deftest test-preference-reads
  (testing "GET /api/preferences/:pref"
    (let [{:keys [status json]} (client/get-json "/api/preferences/external-viewer")]
      (is (= 200 status))
      (is (= "/bin/true" json)))))
