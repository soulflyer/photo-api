(ns photo-api.middleware
  (:require [cheshire.generate            :as cheshire]
            [clojure.tools.logging        :as log]
            [cognitect.transit            :as transit]
            [immutant.web.middleware      :refer [wrap-session]]
            [muuntaja.core                :as muuntaja]
            [muuntaja.format.json         :as json]
            [muuntaja.format.transit      :as transit-format]
            [muuntaja.middleware          :refer [wrap-format wrap-params]]
            [photo-api.config             :refer [env]]
            [photo-api.env                :refer [defaults]]
            [photo-api.layout             :refer [*app-context* error-page]]
            [ring.middleware.anti-forgery :refer [wrap-anti-forgery]]
            [ring.middleware.cors         :refer [wrap-cors]]
            [ring.middleware.defaults     :refer [site-defaults wrap-defaults]]
            [ring.middleware.flash        :refer [wrap-flash]]
            [ring.middleware.webjars      :refer [wrap-webjars]])
  (:import [javax.servlet ServletContext]
           [org.joda.time ReadableInstant]))

(defn wrap-context [handler]
  (fn [request]
    (binding [*app-context*
              (if-let [context (:servlet-context request)]
                ;; If we're not inside a servlet environment
                ;; (for example when using mock requests), then
                ;; .getContextPath might not exist
                (try (.getContextPath ^ServletContext context)
                     (catch IllegalArgumentException _ context))
                ;; if the context is not specified in the request
                ;; we check if one has been specified in the environment
                ;; instead
                (:app-context env))]
      (handler request))))

(defn wrap-internal-error [handler]
  (fn [req]
    (try
      (handler req)
      (catch Throwable t
        (log/error t (.getMessage t))
        (error-page {:status 500
                     :title "Something very bad has happened!"
                     :message "We've dispatched a team of highly trained gnomes to take care of the problem."})))))

(defn wrap-csrf [handler]
  (wrap-anti-forgery
    handler
    {:error-response
     (error-page
       {:status 403
        :title "Invalid anti-forgery token"})}))

(def joda-time-writer
  (transit/write-handler
    (constantly "m")
    (fn [v] (-> ^ReadableInstant v .getMillis))
    (fn [v] (-> ^ReadableInstant v .getMillis .toString))))

(cheshire/add-encoder
  org.joda.time.DateTime
  (fn [c jsonGenerator]
    (.writeString jsonGenerator (-> ^ReadableInstant c .getMillis .toString))))

(def restful-format-options
  (update
    muuntaja/default-options
    :formats
    merge
    {"application/json"
     json/format

     "application/transit+json"
     {:decoder [(partial transit-format/decoder :json)]
      :encoder [#(transit-format/encoder
                   :json
                   (merge
                     %
                     {:handlers {org.joda.time.DateTime joda-time-writer}}))]}}))

(defn wrap-formats [handler]
  (let [wrapped (-> handler wrap-params (wrap-format restful-format-options))]
    (fn [request]
      ;; disable wrap-formats for websockets
      ;; since they're not compatible with this middleware
      ((if (:websocket? request) handler wrapped) request))))

(defn wrap-base [handler]
  (-> ((:middleware defaults) handler)
      wrap-webjars
      wrap-flash
      (wrap-session {:cookie-attrs {:http-only true}})
      (wrap-defaults
        (-> site-defaults
            (assoc-in [:security :anti-forgery] false)
            (dissoc :session)))
      wrap-context
      wrap-internal-error
      ;; Outermost, so preflight requests are answered before routing and
      ;; error responses also carry the CORS headers. The Electron renderer
      ;; runs from file:// and sends Origin: null; figwheel uses localhost.
      (wrap-cors
        :access-control-allow-origin [#"\Anull\z" #"http://localhost:\d+"]
        :access-control-allow-methods [:get :post :put :patch :delete :options]
        :access-control-allow-headers ["Content-Type" "Accept"]
        :access-control-max-age 86400)))
