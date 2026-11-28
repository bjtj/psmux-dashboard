(ns psmux-dashboard.core
  (:require [psmux-dashboard.config :as configuration]
            [psmux-dashboard.db :as db]
            [psmux-dashboard.web :as web]
            [ring.adapter.jetty :as jetty]))

(defn config []
  @configuration/settings)

(defn create-context! [config]
  (let [ds (db/init! (:database-url config))]
    (db/bootstrap! ds (:admin-user config) (:admin-password config))
    {:config config :ds ds}))

(defn start! []
  (let [{:keys [config ds] :as context} (create-context! (config))]
    (println (str "psmux dashboard: http://" (:host config) ":" (:port config)))
    (assoc context :server (jetty/run-jetty (web/app ds config)
                                            {:host (:host config) :port (:port config) :join?
                                             false}))))

(defn stop! [system]
  (when-let [server (:server system)] (.stop ^org.eclipse.jetty.server.Server server)))

(defn -main [& _]
  (let [system (start!)]
    (try (.join ^org.eclipse.jetty.server.Server (:server system))
         (finally (stop! system)))))
