(defproject com.github.soulflyer/photo-api "0.2.0"

  :description "API for getting data from the SQLite photos database"
  :url "https://github.com/soulflyer/photo-api"
  :license {:name "Eclipse Public License"
            :url "https://www.eclipse.org/legal/epl-v10.html"}
  :scm {:name "git"
        :url "https://github.com/soulflyer/photo-api"
        :connection "scm:git:git://github.com/soulflyer/photo-api.git"
        :developerConnection "scm:git:ssh://git@github.com/soulflyer/photo-api.git"}

  :dependencies [[cheshire "6.2.0"]
                 [clj-time "0.15.2"]
                 ;; [com.google.guava/guava "23.0"]
                 [com.github.seancorfield/next.jdbc "1.4.72"]
                 [compojure "1.7.2"]
                 [cprop "0.1.21"]
                 [funcool/struct "1.4.0"]
                 [luminus-immutant "0.2.5"]
                 [luminus-nrepl "0.1.7"]
                 [luminus/ring-ttl-session "0.3.3"]
                 [markdown-clj "1.12.9"]
                 ;; Without specifying snakeyaml, markdown-clj throws an error
                 ;; and stops the repl from starting.
                 [org.yaml/snakeyaml "2.2"]
                 [metosin/compojure-api "1.1.14"]
                 [metosin/muuntaja "0.6.11"]
                 [metosin/ring-http-response "0.9.5"]
                 [mount "0.1.24"]
                 [nrepl "1.7.0"]
                 [org.clojure/clojure "1.12.5"]
                 [org.clojure/tools.cli "1.4.256"]
                 [org.clojure/tools.logging "1.3.1"]
                 [org.clojure/data.json "2.5.2"]
                 [org.webjars.bower/tether "1.4.7"]
                 [org.webjars/bootstrap "5.3.8"]
                 [org.webjars/font-awesome "7.3.0"]
                 [org.webjars/jquery "4.0.0"]
                 [ring-webjars "0.3.1"]
                 [ring/ring-codec "1.3.0"]
                 [ring/ring-core "1.15.5"]
                 [ring/ring-defaults "0.7.1"]
                 [ring-cors "0.1.13"]
                 [selmer "1.13.5"]
                 [image-lib "0.5.0"]
                 [org.xerial/sqlite-jdbc "3.49.1.0"]
                 ;; Undertow 2.3.x runs on this JBoss stack. List the whole
                 ;; stack explicitly: the Debian-packaged Leiningen does not
                 ;; resolve dependencies whose versions come from a parent
                 ;; POM's <dependencyManagement>, which left smallrye-common
                 ;; off the classpath and caused
                 ;; NoClassDefFoundError: io/smallrye/common/net/CidrAddressTable.
                 ;; Use the pre-smallrye 1.x/3.5.x line so nothing else is
                 ;; silently required at runtime.
                 [io.undertow/undertow-core "2.3.18.Final"]
                 [org.jboss.xnio/xnio-api "3.8.16.Final"]
                 [org.jboss.xnio/xnio-nio "3.8.16.Final"]
                 [org.wildfly.common/wildfly-common "1.6.0.Final"]
                 [org.jboss.threads/jboss-threads "3.5.0.Final"]
                 [org.wildfly.client/wildfly-client-config "1.0.1.Final"]
                 [org.jboss.logging/jboss-logging "3.4.3.Final"]]

  :min-lein-version "2.0.0"

  :jvm-opts ["-server" "-Dconf=.lein-env"]
  :source-paths ["src/clj"]
  :test-paths ["test/clj"]
  :resource-paths ["resources"]
  :target-path "target/%s/"
  :main ^:skip-aot photo-api.core
  :aliases {"public-export" ["run" "-m" "photo-api.export"]}

  :plugins [[lein-cprop "1.0.3"]
            [lein-immutant "2.1.0"]]


  :profiles
  {:repl {:plugins [[cider/cider-nrepl "0.21.0"]]}
   :production {:source-paths ["env/prod/clj"]
                :resource-paths ["env/prod/resources"]}
   :uberjar [:production {:omit-source true
                          :aot :all
                          :uberjar-name "photo-api.jar"}]

   :dev           {:dependencies [[expectations "2.2.0-rc3"]
                                  [prone "2021-04-23"]
                                  [ring/ring-mock "0.6.2"]
                                  [ring/ring-devel "1.15.5"]
                                  [pjstadig/humane-test-output "0.11.0"]]
                   :plugins      [[com.jakemccrary/lein-test-refresh "0.19.0"]]
                   :source-paths ["env/dev/clj"]
                   :resource-paths ["env/dev/resources"]
                   :repl-options {:init-ns user
                                  :timeout 240000}
                   :injections [(require 'pjstadig.humane-test-output)
                                (pjstadig.humane-test-output/activate!)]}
   :test          {:resource-paths ["env/test/resources"]}})
