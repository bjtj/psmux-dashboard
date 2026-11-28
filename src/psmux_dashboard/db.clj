(ns psmux-dashboard.db
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [next.jdbc :as jdbc]
            [next.jdbc.result-set :as rs]
            [psmux-dashboard.auth :as auth])
  (:import [java.net URI URISyntaxException]))

(def options {:builder-fn rs/as-unqualified-lower-maps})

(defn query [ds sql] (jdbc/execute! ds sql options))

(defn one [ds sql] (jdbc/execute-one! ds sql options))

(defn init! [url]
  (let [ds (jdbc/get-datasource {:jdbcUrl url})]
    (doseq [sql (str/split (slurp (io/resource "schema.sql")) #";")
            :when (not (str/blank? sql))]
      (jdbc/execute! ds [sql]))
    ds))

(defn user-by-name [ds username]
  (one ds ["SELECT * FROM app_users WHERE username = ?" username]))

(defn user-by-id [ds id]
  (one ds ["SELECT id, username, role FROM app_users WHERE id = ?" id]))

(defn users [ds]
  (query ds ["SELECT id, username, role FROM app_users ORDER BY id"]))

(defn create-user! [ds username password role]
  (auth/validate-account! username password role)
  (jdbc/execute! ds ["INSERT INTO app_users (username, password_hash, role) VALUES (?, ?, ?)"
                     username (auth/hash-password password) role]))

(defn bootstrap! [ds username password]
  (when (zero? (:n (one ds ["SELECT COUNT(*) AS n FROM app_users"])))
    (when (or (str/blank? username) (str/blank? password))
      (throw (ex-info "Set DASHBOARD_ADMIN_USER and DASHBOARD_ADMIN_PASSWORD for first startup."
                      {})))
    (create-user! ds username password "admin")))

(defn services [ds] (query ds ["SELECT * FROM services ORDER BY id"]))

(defn service [ds id] (one ds ["SELECT * FROM services WHERE id = ?" id]))

(defn- valid-service-url? [value]
  (try
    (let [uri (URI. value)]
      (and (contains? #{"http" "https"} (some-> (.getScheme uri) str/lower-case))
           (not (str/blank? (.getHost uri)))
           (or (= -1 (.getPort uri)) (<= 1 (.getPort uri) 65535))))
    (catch URISyntaxException _ false)))

(defn- optional-url [value]
  (when-not (str/blank? value) (str/trim value)))

(defn validate-service! [service]
  (let [url (:service_url service)]
    (when (and (not (str/blank? url))
               (or (> (count url) 2048) (not (valid-service-url? url))))
      (throw (ex-info "Service URL must be a valid HTTP or HTTPS URL (up to 2048 characters)."
                      {:status 400}))))
  (doseq [[k maximum] [[:name 100] [:working_dir 2048] [:start_command 8192]]]
    (when (or (str/blank? (get service k)) (> (count (get service k)) maximum))
      (throw (ex-info "Complete all required service fields within their length limits." {:status
                                                                                          400}))))
  (when-not (contains? #{"command" "interrupt"} (:stop_mode service))
    (throw (ex-info "Select a stop mode." {:status 400})))
  (doseq [k [:stop_command :health_command]]
    (when (> (count (get service k)) 8192)
      (throw (ex-info "Commands must not exceed 8192 characters." {:status 400}))))
  (when (and (= "command" (:stop_mode service)) (str/blank? (:stop_command service)))
    (throw (ex-info "A stop command is required for command mode." {:status 400})))
  (let [directory (io/file (:working_dir service))]
    (when-not (and (.isAbsolute directory) (.isDirectory directory))
      (throw (ex-info "The working directory must be an existing absolute directory." {:status
                                                                                       400}))))
  service)

(defn create-service! [ds service]
  (let [service (-> service
                    (update :stop_mode #(if (str/blank? %) "interrupt" %))
                    (update :stop_command #(when-not (str/blank? %) %))
                    (update :health_command #(when-not (str/blank? %) %))
                    (update :service_url optional-url))]
    (validate-service! service)
    (jdbc/execute! ds [(str "INSERT INTO services (name, working_dir, start_command, "
                            "stop_mode, stop_command, health_command, service_url) "
                            "VALUES (?, ?, ?, ?, ?, ?, ?)")
                       (:name service) (:working_dir service) (:start_command service)
                       (:stop_mode service) (:stop_command service) (:health_command service)
                       (:service_url service)])))

(defn update-service! [ds id record]
  (let [record (-> record
                   (update :stop_command #(when-not (str/blank? %) %))
                   (update :health_command #(when-not (str/blank? %) %))
                   (update :service_url optional-url))]
    (validate-service! record)
    (jdbc/execute! ds
                   [(str "UPDATE services SET name = ?, working_dir = ?, start_command = ?, "
                         "stop_mode = ?, stop_command = ?, health_command = ?, service_url = ? "
                         "WHERE id = ?")
                    (:name record) (:working_dir record) (:start_command record)
                    (:stop_mode record) (:stop_command record) (:health_command record)
                    (:service_url record) id])))
