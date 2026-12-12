(ns photo-api.test.cors
  "CORS contract tests.

  The Electron renderer runs from `file://`, so it sends `Origin: null`. Any
  non-GET request with a JSON body triggers a preflight. Until `ring-cors` is
  wired into the handler these tests fail with 404 and no CORS headers."
  (:require [clojure.test :refer :all]
            [photo-api.handler :as handler]
            [photo-api.test.client :as client]
            [photo-api.test.fixtures :as fixtures]
            [ring.mock.request :as mock]))

(use-fixtures :once fixtures/with-temporary-database)

(deftest test-preflight
  (testing "OPTIONS preflight for a PUT with a JSON body is allowed"
    (let [request  (-> (mock/request :options "/api/photos/2024/01/test_project/0001/rating")
                       (mock/header "Origin" "null")
                       (mock/header "Access-Control-Request-Method" "PUT")
                       (mock/header "Access-Control-Request-Headers" "content-type"))
          response (handler/app request)
          methods  (client/header response "Access-Control-Allow-Methods")
          headers  (client/header response "Access-Control-Allow-Headers")]
      (is (= 200 (:status response)))
      (is (= "null" (client/header response "Access-Control-Allow-Origin")))
      (is (and methods (re-find #"PUT" methods)))
      (is (and headers (re-find #"(?i)content-type" headers))))))

(deftest test-cors-headers-on-normal-requests
  (testing "a GET from the Electron origin carries the allow-origin header"
    (let [request  (-> (mock/request :get "/api/projects")
                       (mock/header "Origin" "null"))
          response (handler/app request)]
      (is (= 200 (:status response)))
      (is (= "null" (client/header response "Access-Control-Allow-Origin"))))))
