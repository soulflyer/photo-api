(ns photo-api.core
  (:require [clojure.tools.cli     :refer [parse-opts]]
            [clojure.tools.logging :as log]
            [luminus.http-server   :as http]
            [mount.core            :as mount]
            [photo-api.config      :refer [env]]
            [photo-api.handler     :as handler]
            [photo-api.nrepl       :as nrepl]
            [photo-api.snapshot    :as snapshot])
  (:import [java.lang ProcessHandle])
  (:gen-class))

(def cli-options
  [["-p" "--port PORT" "Port number"
    :parse-fn #(Integer/parseInt %)]
   ["-d" "--database-path PATH" "SQLite database path"]])

(mount/defstate ^{:on-reload :noop} http-server
  :start
  (http/start
    (-> env
        (assoc  :handler #'handler/app)
        (update :io-threads #(or % (* 2 (.availableProcessors (Runtime/getRuntime)))))
        (update :port #(or (-> env :options :port) %))))
  :stop
  (http/stop http-server))

(mount/defstate ^{:on-reload :noop} repl-server
  :start
  (when (env :nrepl-port)
    (nrepl/start {:bind (env :nrepl-bind)
                  :port (env :nrepl-port)}))
  :stop
  (when repl-server
    (nrepl/stop repl-server)))

(defn stop-app []
  (doseq [component (:stopped (mount/stop))]
    (log/info component "stopped"))
  (shutdown-agents))

(defn- start-parent-watchdog!
  "Exit when the process that launched us disappears.

  hinh-anh sets PHOTO_API_PARENT_PID when it spawns the API, so a server left
  behind by a crashed desktop app exits by itself instead of orphaning the
  port. Unset by default, which keeps manual and REPL use unchanged."
  []
  (when-let [pid (some-> (System/getenv "PHOTO_API_PARENT_PID")
                         (Long/parseLong))]
    (when-let [parent (.orElse (ProcessHandle/of pid) nil)]
      (doto (Thread.
              (fn []
                (while (.isAlive parent)
                  (Thread/sleep 1000))
                (log/info "Parent process" pid "exited, stopping photo-api")
                (System/exit 0)))
        (.setDaemon true)
        (.setName "photo-api-parent-watchdog")
        (.start)))))

(defn start-app [args]
  (doseq [component (-> args
                        (parse-opts cli-options)
                        mount/start-with-args
                        :started)]
    (log/info component "started"))
  (.addShutdownHook (Runtime/getRuntime) (Thread. stop-app))
  (start-parent-watchdog!))

(defn -main [& args]
  (case (first args)
    "snapshot" (apply snapshot/-main "snapshot" (rest args))
    "restore" (apply snapshot/-main "restore" (rest args))
    "snapshot-info" (apply snapshot/-main "info" (rest args))
    (start-app args)))
