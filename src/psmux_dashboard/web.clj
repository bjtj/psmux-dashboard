(ns psmux-dashboard.web
  (:require [clojure.string :as str]
            [psmux-dashboard.auth :as auth]
            [psmux-dashboard.db :as db]
            [psmux-dashboard.directories :as directories]
            [psmux-dashboard.logs :as logs]
            [psmux-dashboard.jobs :as jobs]
            [psmux-dashboard.service :as service]
            [psmux-dashboard.views :as views]
            [reitit.ring :as ring]
            [ring.middleware.defaults :refer [wrap-defaults site-defaults]]
            [ring.middleware.session.memory :refer [memory-store]]
            [ring.util.response :as response])
  (:import [java.sql SQLException]
           [java.util.concurrent Callable Executors Future]))

(defn page [body]
  {:status 200
   :headers {"Content-Type" "text/html; charset=utf-8" "Cache-Control" "no-store"}
   :body body})

(defn redirect [url] (response/redirect url 303))

(defn- notice [url message] (assoc (redirect url) :flash message))

(defn- require-user [ds handler admin-only?]
  (fn [request]
    (if-let [user (when-let [id (get-in request [:session :user-id])] (db/user-by-id ds id))]
      (if (and admin-only? (not (views/admin? user)))
        (assoc (page "Administrator access required.") :status 403)
        (handler (assoc request :user user)))
      (if (= "true" (get-in request [:headers "hx-request"]))
        {:status 200 :headers {"HX-Redirect" "/login" "Cache-Control" "no-store"} :body ""}
        (redirect "/login")))))

(defn- pending-services [ds config]
  (mapv (fn [record]
          (assoc record :job (jobs/snapshot config (:id record))
                 :status {:session :loading
                          :health (if (str/blank? (:health_command record))
                                    :not-configured :loading)}))
        (db/services ds)))

(defn- service-state [config record]
  (let [job (jobs/snapshot config (:id record))
        status (if (jobs/busy? job)
                 {:session :unknown :health :unknown}
                 (service/status config record))]
    ;; Keep the version from before the check so a newer action rejects stale results.
    (assoc record :status status :job job)))

(defn- service-states [ds config]
  (let [records (db/services ds)]
    (if (empty? records)
      []
      ;; Request-owned workers finish before returning, including during development reloads.
      (with-open [executor (Executors/newFixedThreadPool (min 4 (count records)))]
        (let [tasks (mapv (fn [record]
                            (let [check (bound-fn [] (service-state config record))]
                              (reify Callable (call [_] (check)))))
                          records)]
          (mapv #(.get ^Future %) (.invokeAll executor tasks)))))))

(defn- mutation [url f]
  (try (f)
       (catch clojure.lang.ExceptionInfo e
         (if (:status (ex-data e)) (notice url (.getMessage e)) (throw e)))
       (catch SQLException e
         (if (= "23505" (.getSQLState e))
           (notice url "This name is already in use.") (throw e)))))

(defn- edit-service [ds config request]
  (let [id (parse-long (get-in request [:path-params :id]))
        record (when id (db/service ds id))]
    (if-not record
      (assoc (page (views/html (views/notice "Service not found." true))) :status 404)
      (if (= :get (:request-method request))
        (page (views/html (views/edit-service-form record nil)))
        (let [values (into {:id id}
                           (for [key [:name :working_dir :start_command :stop_mode
                                      :stop_command :health_command :service_url]]
                             [key (str/trim (or (get (:params request) (name key)) ""))]))
              values (if (= "interrupt" (:stop_mode values))
                       (assoc values :stop_command nil)
                       values)
              failure #(page (views/html (views/edit-service-form values %)))]
          (try
            (jobs/with-idle! config id #(db/update-service! ds id values))
            {:status 204 :headers {"HX-Trigger" "serviceUpdated"} :body ""}
            (catch clojure.lang.ExceptionInfo e
              (if (:status (ex-data e)) (failure (.getMessage e)) (throw e)))
            (catch SQLException e
              (if (= "23505" (.getSQLState e))
                (failure "This name is already in use.")
                (throw e)))))))))

(defn- add-account [ds request]
  (let [{:strs [username password role]} (:params request)
        values {:username username :role role}
        failure #(page (views/html (views/account-form values %)))]
    (if (= "true" (get-in request [:headers "hx-request"]))
      (try
        (db/create-user! ds username password role)
        {:status 200 :headers {"HX-Redirect" "/users"}
         :flash "Account created." :body ""}
        (catch clojure.lang.ExceptionInfo e
          (if (:status (ex-data e)) (failure (.getMessage e)) (throw e)))
        (catch SQLException e
          (if (= "23505" (.getSQLState e))
            (failure "This name is already in use.") (throw e))))
      (mutation "/users" #(do (db/create-user! ds username password role)
                              (notice "/users" "Account created."))))))

(defn routes [ds config]
  (let [protect #(require-user ds % false)
        admin #(require-user ds % true)
        dummy-hash (auth/hash-password "unused-placeholder-password")]
    (ring/ring-handler
     (ring/router
      [["/login" {:get (fn [_] (page (views/login nil)))
                  :post (fn [request]
                          (let [{:strs [username password]} (:params request)
                                user (db/user-by-name ds username)
                                valid? (auth/valid-password?
                                        (or password "")
                                        (or (:password_hash user) dummy-hash))]
                            (if (and user valid?)
                              (assoc (redirect "/") :session (with-meta {:user-id (:id user)}
                                                               {:recreate true}))
                              (assoc (page (views/login "Invalid username or password.")) :status
                                     401))))}]
       ["/logout" {:post (fn [_] (assoc (redirect "/login") :session nil))}]
       ["/" {:get (protect (fn [r] (page (views/dashboard (:user r) (pending-services ds config)
                                                          (:flash r)))))}]
       ["/directories"
        {:get (admin (fn [r]
                       (page (views/html
                              (views/directory-browser
                               (try (directories/browse (or (get-in r [:params "path"])
                                                            (get-in r [:params "working_dir"])))
                                    (catch clojure.lang.ExceptionInfo e
                                      {:error (.getMessage e)})))))))}]
       ["/service-status"
        {:get (protect
               (fn [r]
                 (page (views/html
                        (views/service-status-updates (:user r) (service-states ds config))))))}]
       ["/services"
        {:get (protect
               (fn [r]
                 (page (views/html (views/service-list (:user r) (pending-services ds config))))))
         :post (admin (fn [r]
                        (mutation
                         "/"
                         #(do
                            (db/create-service!
                             ds
                             (into {}
                                   (for [k [:name :working_dir :start_command
                                            :stop_mode :stop_command :health_command :service_url]]
                                     [k (str/trim (or (get (:params r) (name k)) ""))])))
                            (notice "/" "Service added.")))))}]
       ["/services/:id/logs/content"
        {:get (admin
               (fn [r]
                 (let [id (parse-long (get-in r [:path-params :id]))]
                   (if-not (and id (db/service ds id))
                     (assoc (page "Service not found.") :status 404)
                     (try
                       {:status 200 :headers {"Content-Type" "text/plain; charset=utf-8"
                                             "Cache-Control" "no-store"}
                        :body (logs/tail config id)}
                       (catch java.io.IOException _
                         {:status 503 :headers {"Content-Type" "text/plain; charset=utf-8"
                                               "Cache-Control" "no-store"}
                          :body "Logs are temporarily unavailable. Retrying shortly."}))))))}]
       ["/services/:id/settings/edit"
        {:get (admin #(edit-service ds config %))
         :post (admin #(edit-service ds config %))}]
       ["/services/:id/control/state"
        {:get (admin
               (fn [r]
                 (let [id (parse-long (get-in r [:path-params :id]))
                       record (when id (db/service ds id))]
                   (if-not record
                     (assoc (page "Service not found.") :status 404)
                     (let [job (jobs/snapshot config id)
                           record (assoc record :job job
                                         :status (or (:status job)
                                                     (when-not (jobs/busy? job)
                                                       (service/status config record))))]
                       (page (views/html (views/control-update record))))))))}]
       ["/services/:id/:action"
        {:post (admin
                (fn [r]
                  (let [id (parse-long (get-in r [:path-params :id]))]
                    (try
                      (when-not (and id (pos? id))
                        (throw (ex-info "Service not found." {:status 404})))
                      (let [job (jobs/submit! config id (get-in r [:path-params :action])
                                              #(db/service ds id))]
                        (assoc (page (views/html
                                      (views/service-controls {:id id :job job}))) :status 202))
                      (catch clojure.lang.ExceptionInfo e
                        (if-let [status (:status (ex-data e))]
                          (assoc (page (views/html (views/notice (.getMessage e) true)))
                                 :status status)
                          (throw e)))))))}]
       ["/users" {:get (admin (fn [r] (page (views/users-page (:user r) (db/users ds) (:flash r)))))
                  :post (admin #(add-account ds %))}]])
     (ring/routes (ring/create-resource-handler {:path "/" :root "public"})
                  (ring/create-default-handler)))))

(defn app [ds config]
  (let [handler (wrap-defaults (routes ds config)
                               (-> site-defaults
                                   (assoc-in [:session :store] (or (:session-store config)
                                                                   (memory-store)))
                                   (assoc-in [:params :keywordize] false)
                                   (assoc-in [:session :cookie-attrs :same-site] :strict)
                                   (assoc-in [:session :cookie-attrs :http-only] true)
                                   (assoc-in [:session :cookie-attrs :secure] (:secure-cookie?
                                                                               config))
                                   (assoc-in [:session :cookie-attrs :max-age] 28800)))]
    (fn [request]
      (try (handler request)
           (catch Exception e
             (binding [*out* *err*] (println "Request failed:" (.getName (class e))))
             (assoc (page "Request failed. Check the server configuration.") :status 500))))))
