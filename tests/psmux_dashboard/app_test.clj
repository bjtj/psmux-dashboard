(ns psmux-dashboard.app-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [next.jdbc :as jdbc]
            [psmux-dashboard.auth :as auth]
            [psmux-dashboard.config :as config]
            [psmux-dashboard.db :as db]
            [psmux-dashboard.directories :as directories]
            [psmux-dashboard.logs :as logs]
            [psmux-dashboard.jobs :as jobs]
            [psmux-dashboard.process :as process]
            [psmux-dashboard.service :as service]
            [psmux-dashboard.views :as views]
            [psmux-dashboard.web :as web])
  (:import [java.util UUID]))

(defn database [] (db/init! (str "jdbc:h2:mem:" (UUID/randomUUID) ";DB_CLOSE_DELAY=-1")))
(def example-service {:id 42 :name "demo" :stop_mode "command" :working_dir (System/getProperty
                                                                             "user.dir")
                      :start_command "Write-Output 'started'" :stop_command "exit 0" :health_command
                      "exit 0"})

(def status-values
  {:healthy {:session :active :health :healthy}
   :unhealthy {:session :active :health :unhealthy}
   :running {:session :active :health :not-configured}
   :unmanaged {:session :none :health :not-configured}
   :stopped {:session :none :health :unhealthy}
   :unknown {:session :unknown :health :unknown}
   :external {:session :none :health :healthy}})

(defn response-cookie [response]
  (let [cookies (get-in response [:headers "Set-Cookie"])]
    (first (str/split (if (string? cookies) cookies (first cookies)) #";"))))

(deftest full-login-session-flow
  (let [ds (database)
        _ (db/create-user! ds "admin" "long-password-123" "admin")
        handler (web/app ds (config/build-config {}))
        login (handler {:request-method :get :uri "/login" :headers {}})
        token (second (re-find #"name=\"__anti-forgery-token\"[^>]*value=\"([^\"]+)\"" (:body
                                                                                        login)))
        cookie (response-cookie login)
        body (str "username=admin&password=long-password-123&__anti-forgery-token="
                  (java.net.URLEncoder/encode token "UTF-8"))
        signed-in (handler {:request-method :post :uri "/login"
                            :headers {"cookie" cookie "content-type"
                                      "application/x-www-form-urlencoded"}
                            :body (java.io.ByteArrayInputStream. (.getBytes body "UTF-8"))})
        new-cookie (response-cookie signed-in)]
    (is (= 303 (:status signed-in)))
    (is (= "/" (get-in signed-in [:headers "Location"])))
    (is (not= cookie new-cookie) "Session identifier rotates at login")
    (is (= 200 (:status (handler {:request-method :get :uri "/users" :headers {"cookie"
                                                                               new-cookie}}))))
    (is (= 303 (:status (handler {:request-method :get :uri "/users" :headers {"cookie"
                                                                               cookie}}))))))

(deftest expired-login-form-recovers-with-a-fresh-token
  (let [ds (database)
        _ (db/create-user! ds "admin" "long-password-123" "admin")
        handler (web/app ds (config/build-config {}))
        token-of #(second (re-find
                           #"name=\"__anti-forgery-token\"[^>]*value=\"([^\"]+)\"" (:body %)))
        get-login #(handler {:request-method :get :uri "/login" :headers {"cookie" %}})
        submit (fn [cookie token]
                 (handler {:request-method :post :uri "/login"
                           :headers {"cookie" cookie "content-type"
                                     "application/x-www-form-urlencoded"}
                           :body (java.io.ByteArrayInputStream.
                                   (.getBytes
                                     (str "username=admin&password=long-password-123"
                                          "&__anti-forgery-token="
                                          (java.net.URLEncoder/encode token "UTF-8")) "UTF-8"))}))]
    (doseq [scenario [:expired-cookie :stale-token :missing-token]]
      (let [original (get-login "")
            old-token (token-of original)
            failed (submit (if (= scenario :expired-cookie) "" (response-cookie original))
                           (case scenario :stale-token "stale" :missing-token "" old-token))
            refreshed (get-login (response-cookie failed))
            fresh-token (token-of refreshed)
            cookie (response-cookie refreshed)]
        (is (= 303 (:status failed)))
        (is (= "/login" (get-in failed [:headers "Location"])))
        (is (= "no-store" (get-in failed [:headers "Cache-Control"])))
        (is (= 200 (:status refreshed)))
        (is (str/includes? (:body refreshed)
                           "The login form has expired. Please sign in again."))
        (is (seq fresh-token))
        (is (not= old-token fresh-token))
        (is (not (str/includes? (:body refreshed) "long-password-123")))
        (is (not (str/includes? (:body (get-login cookie)) "The login form has expired.")))
        (let [signed-in (submit cookie fresh-token)]
          (is (= 303 (:status signed-in)))
          (is (= "/" (get-in signed-in [:headers "Location"])))
          (is (= 200 (:status (handler {:request-method :get :uri "/users"
                                       :headers {"cookie" (response-cookie signed-in)}})))))))
    (is (= 403 (:status (handler {:request-method :post :uri "/services" :headers {}}))))
    (is (empty? (db/services ds)))))

(deftest password-hashing
  (let [hash (auth/hash-password "correct-password")]
    (is (auth/valid-password? "correct-password" hash))
    (is (not (auth/valid-password? "wrong-password" hash)))
    (is (not= hash (auth/hash-password "correct-password")))
    (is (not (auth/valid-password? "correct-password" "invalid")))))

(deftest persistence-and-validation
  (let [ds (database)]
    (is (thrown? clojure.lang.ExceptionInfo (db/bootstrap! ds nil nil)))
    (db/bootstrap! ds "admin" "long-password-123")
    (db/bootstrap! ds nil nil)
    (is (= 1 (count (db/users ds))))
    (is (= "admin" (:role (db/user-by-name ds "admin"))))
    (is (thrown? clojure.lang.ExceptionInfo (db/create-user! ds "bad" "four" "admin")))
    (db/create-user! ds "five" "12345" "user")
    (is (auth/valid-password? "12345" (:password_hash (db/user-by-name ds "five"))))
    (is (thrown? clojure.lang.ExceptionInfo (db/create-user! ds "bad" "long-password-123" "root")))
    (db/create-service! ds example-service)
    (is (= "demo" (:name (first (db/services ds)))))
    (is (thrown? java.sql.SQLException (db/create-service! ds example-service)))
    (is (thrown? clojure.lang.ExceptionInfo (db/create-service! ds (assoc example-service
                              :working_dir "relative"))))))

(deftest status-and-control
  (let [config (config/build-config {}) calls (atom [])]
    (testing "health check runs even when the managed session is absent"
      (with-redefs [process/run! (fn [argv _ _] (swap! calls conj argv) {:exit 1})]
        (is (= (:stopped status-values) (service/status config example-service)))
        (is (= 2 (count @calls)))))
    (testing "health failure and process errors remain distinct"
      (with-redefs [service/running? (constantly true)
                    process/run! (fn [& _] {:exit 1})]
        (is (= (:unhealthy status-values) (service/status config example-service))))
      (with-redefs [process/run! (fn [& _] (throw (java.io.IOException. "missing")))]
        (is (= (:unknown status-values) (service/status config example-service)))))
    (testing "start uses only the dashboard namespace and internal identifier"
      (reset! calls [])
      (with-redefs [service/running? (constantly false)
                    service/verify-start! (fn [& _])
                    logs/prepare! (fn [& _] {:file "test.log" :runner "runner.ps1"})
                    process/run! (fn [argv _ _] (swap! calls conj argv) {:exit 0})]
        (service/control! config (assoc example-service :health_command nil) "start")
        (is (= ["psmux" "-L" "psmux-dashboard" "new-session" "-d" "-s" "svc-42"]
               (subvec (first @calls) 0 7)))))
    (testing "failed stop prevents restart"
      (reset! calls [])
      (with-redefs [service/running? (constantly true)
                    process/run! (fn [argv _ _] (swap! calls conj argv) {:exit 1})]
        (is (thrown? clojure.lang.ExceptionInfo (service/control! config example-service
                                                                  "restart")))
        (is (= 1 (count @calls)))))
    (testing "successful restart stops before starting"
      (let [running (atom [true true false])]
        (reset! calls [])
        (with-redefs [service/verify-start! (fn [& _])
                      logs/prepare! (fn [& _] {:file "test.log" :runner "runner.ps1"})
                      service/running? (fn [& _] (let [result (first @running)] (swap! running rest)
                                                      result))
                      process/run! (fn [argv _ _] (swap! calls conj argv) {:exit 0})]
          (service/control! config (assoc example-service :health_command nil) "restart")
          (is (= 3 (count @calls)))
          (is (= "kill-session" (nth (second @calls) 3)))
          (is (= "new-session" (nth (last @calls) 3))))))))

(deftest authorization-and-rendering
  (let [ds (database) config (config/build-config {})]
    (db/create-user! ds "admin" "long-password-123" "admin")
    (db/create-user! ds "viewer" "long-password-123" "user")
    (db/create-service! ds (assoc example-service :name "<script>alert(1)</script>"))
    (let [handler (web/routes ds config)
          admin-id (:id (db/user-by-name ds "admin"))
          viewer-id (:id (db/user-by-name ds "viewer"))
          request {:request-method :get :uri "/" :session {:user-id viewer-id}}]
      (with-redefs [service/status (fn [& _] (:stopped status-values))]
        (is (= 303 (:status (handler (dissoc request :session)))))
        (is (= 200 (:status (handler request))))
        (is (re-find #"&lt;script&gt;" (:body (handler request))))
        (is (not (re-find #"/services/1/start" (:body (handler request)))))
        (doseq [uri ["/services" "/services/1/start" "/services/1/stop" "/services/1/restart"
                     "/users"]]
          (is (= 403 (:status (handler (assoc request :uri uri :request-method :post))))))
        (is (= 200 (:status (handler (assoc request :uri "/users" :session {:user-id
                                                                            admin-id})))))))
    (testing "login without a CSRF token returns to the login form"
      (let [handler (web/app ds config)]
        (is (= 303 (:status (handler {:request-method :post :uri "/login" :headers {}}))))))))

(deftest optional-service-commands
  (let [ds (database)
        record (assoc example-service :stop_mode "interrupt" :stop_command "" :health_command "")]
    (db/create-service! ds record)
    (is (nil? (:stop_command (first (db/services ds)))))
    (is (nil? (:health_command (first (db/services ds)))))
    (is (thrown? clojure.lang.ExceptionInfo (db/validate-service! (assoc record :stop_mode
                                                                         "command"))))
    (is (thrown? clojure.lang.ExceptionInfo (db/validate-service! (assoc record :stop_mode
                                                                         "invalid"))))
    (with-redefs [service/running? (constantly true)
                  process/run! (fn [& _] (throw (AssertionError. "Health command must not run")))]
      (is (= (:running status-values) (service/status (config/build-config {}) record))))))

(deftest external-service-status-and-control
  (let [settings (config/build-config {}) calls (atom [])]
    (with-redefs [service/running? (constantly false)
                  process/run! (fn [argv _ _] (swap! calls conj argv) {:exit 0})]
      (is (= (:external status-values) (service/status settings example-service)))
      (doseq [action ["start" "stop" "restart"]]
        (reset! calls [])
        (let [error (try (service/control! settings example-service action) nil
                         (catch clojure.lang.ExceptionInfo e e))]
          (is (= 409 (:status (ex-data error))))
          (is (= service/external-notice (ex-message error)))
          (is (= [(service/shell-command settings (:health_command example-service))] @calls)))))
    (testing "failed checks allow starting; missing checks remain explicitly unknown"
      (reset! calls [])
      (with-redefs [service/running? (constantly false)
                    service/verify-start! (fn [& _])
                    logs/prepare! (fn [& _] {:file "test.log" :runner "runner.ps1"})
                    process/run! (fn [argv _ _] (swap! calls conj argv)
                                   {:exit (if (= (:psmux settings) (first argv)) 0 1)})]
        (is (= (:stopped status-values) (service/status settings example-service)))
        (service/control! settings example-service "start")
        (is (= "new-session" (nth (last @calls) 3)))
        (reset! calls [])
        (is (= (:unmanaged status-values)
               (service/status settings (assoc example-service :health_command nil))))
        (is (empty? @calls))))
    (testing "external buttons are disabled and recover after the next status refresh"
      (let [render #(views/html (views/service-list {:role "admin"} [(assoc example-service :status
                                                                            (status-values %))]))
            external (render :external)]
        (is (str/includes? external ">Out of control</span>"))
        (is (str/includes? external "Healthy"))
        (is (str/includes? external service/external-notice))
        (is (= 3 (count (re-seq #" disabled=" external)))))
      (let [markup (views/html
                    (views/service-controls
                     (assoc example-service :status (:stopped status-values))))]
        (is (= 1 (count (re-seq #" disabled=" markup))))))))

(defn await-job [settings id]
  (loop [attempts 200]
    (let [job (jobs/snapshot settings id)]
      (if (and (jobs/busy? job) (pos? attempts))
        (do (Thread/sleep 10) (recur (dec attempts)))
        job))))

(deftest external-service-post-guard
  (let [ds (database) settings (config/build-config {})]
    (db/create-user! ds "admin" "12345" "admin")
    (db/create-service! ds example-service)
    (let [handler (web/routes ds settings)
          id (:id (first (db/services ds)))
          user-id (:id (db/user-by-name ds "admin"))]
      (with-redefs [service/running? (constantly false)
                    process/run! (fn [argv _ _]
                                   (is (not (some #{"new-session" "kill-session" "send-keys"}
                                                 argv)))
                                   {:exit 0})]
        (doseq [action ["start" "stop" "restart"]]
          (let [response (handler {:request-method :post :uri (str "/services/" id "/" action)
                                   :session {:user-id user-id}})]
            (is (= 202 (:status response)))
            (is (= service/external-notice (:error (await-job settings id))))))))))

(deftest asynchronous-service-actions
  (let [ds (database) settings (config/build-config {})
        entered (promise) release (promise)]
    (db/create-user! ds "admin" "12345" "admin")
    (db/create-service! ds example-service)
    (let [handler (web/routes ds settings)
          record (first (db/services ds))
          id (:id record)
          request {:request-method :post :uri (str "/services/" id "/start")
                   :session {:user-id (:id (db/user-by-name ds "admin"))}}]
      (with-redefs [service/control! (fn [& _] (deliver entered true) (deref release 5000 nil))
                    service/status (constantly (:healthy status-values))]
        (try
          (is (= 202 (:status (handler request))))
          (is (= true (deref entered 2000 false)))
          (is (= 409 (:status (handler request))))
          (let [poll (handler (assoc request :request-method :get
                                    :uri (str "/services/" id "/control/state")))]
            (is (str/includes? (:body poll) "Starting"))
            (is (not (str/includes? (:body poll) "every 1s")))
            (is (= 3 (count (re-seq #" disabled=" (:body poll))))))
          (let [values (into {} (map (fn [[k v]] [(name k) v]) record))
                edit (handler (assoc request :uri (str "/services/" id "/settings/edit")
                                     :params (assoc values "name" "changed")))]
            (is (str/includes? (:body edit) "already in progress"))
            (is (= (:name record) (:name (db/service ds id)))))
          (let [page (handler (assoc request :request-method :get :uri "/"))]
            (is (str/includes? (:body page) "Starting")))
          (finally (deliver release true) (await-job settings id)))
        (let [poll (handler (assoc request :request-method :get
                                  :uri (str "/services/" id "/control/state")))]
          (is (not (str/includes? (:body poll) "every 1s")))
          (is (str/includes? (:body poll) "Session active"))
          (is (= 1 (count (re-seq #" disabled=" (:body poll))))))
        (is (= :finished (:phase (jobs/snapshot settings id))))))))

(deftest interrupt-stopping
  (let [settings (assoc (config/build-config {}) :timeout-ms 20)
        record (assoc example-service :stop_mode "interrupt" :stop_command nil)
        calls (atom [])]
    (testing "Ctrl+C succeeds only when the session disappears"
      (let [running (atom [true false])]
        (with-redefs [service/running? (fn [& _] (let [v (first @running)] (swap! running rest) v))
                      process/run! (fn [argv _ _] (swap! calls conj argv) {:exit 0})]
          (service/control! settings record "stop")
          (is (= [["psmux" "-L" "psmux-dashboard" "send-keys" "-t" "svc-42" "C-c"]] @calls)))))
    (testing "a surviving process prevents restart and is never forcibly killed"
      (reset! calls [])
      (with-redefs [service/running? (constantly true)
                    process/run! (fn [argv _ _] (swap! calls conj argv) {:exit 0})]
        (is (thrown? clojure.lang.ExceptionInfo (service/control! settings record "restart")))
        (is (= 1 (count @calls)))))
    (testing "failed interrupt prevents restart"
      (with-redefs [service/running? (constantly true)
                    process/run! (fn [& _] {:exit 1})]
        (is (thrown? clojure.lang.ExceptionInfo (service/control! settings record "restart")))))))

(deftest existing-schema-migration
  (let [url (str "jdbc:h2:mem:" (UUID/randomUUID) ";DB_CLOSE_DELAY=-1")
        ds (jdbc/get-datasource {:jdbcUrl url})]
    (db/query ds [(str "CREATE TABLE services (id BIGINT PRIMARY KEY, name VARCHAR(100), "
                       "working_dir VARCHAR(2048), start_command VARCHAR(8192), "
                       "stop_command VARCHAR(8192) NOT NULL, health_command "
                                "VARCHAR(8192) NOT NULL)")])
    (db/query ds ["INSERT INTO services VALUES (1, 'legacy', 'C:/', 'run', 'stop', 'check')"])
    (db/init! url)
    (db/init! url)
    (is (= "command" (:stop_mode (db/service ds 1))))
    (is (nil? (:service_url (db/service ds 1))))
    (is (= "stop" (:stop_command (db/service ds 1))))
    (db/query ds ["UPDATE services SET stop_command = NULL, health_command = NULL WHERE id = 1"])
    (is (nil? (:health_command (db/service ds 1))))))

(deftest folder-navigation-and-access
  (let [root (.toFile (java.nio.file.Files/createTempDirectory "dashboard-folders-" (make-array
                              java.nio.file.attribute.FileAttribute 0)))
        child (java.io.File. root "folder & quote'")
        file (java.io.File. root "not-a-directory.txt")
        ds (database)]
    (try
      (.mkdir child)
      (spit file "sample")
      (let [result (directories/browse (.getPath root))]
        (is (= [(.getPath child)] (vec (:children result))))
        (is (= (.getParent root) (:parent result))))
      (is (seq (:roots (directories/browse ""))))
      (is (thrown? clojure.lang.ExceptionInfo (directories/browse (.getPath file))))
      (is (thrown? clojure.lang.ExceptionInfo (directories/browse "relative")))
      (db/create-user! ds "admin" "12345" "admin")
      (db/create-user! ds "viewer" "12345" "user")
      (let [handler (web/routes ds (config/build-config {}))
            request {:request-method :get :uri "/directories" :params {"path" (.getPath root)}}]
        (is (= 303 (:status (handler request))))
        (is (= 403 (:status (handler (assoc request :session {:user-id (:id (db/user-by-name ds
                              "viewer"))})))))
        (let [response (handler (assoc request :session {:user-id (:id (db/user-by-name ds
                              "admin"))}))]
          (is (= 200 (:status response)))
          (is (str/includes? (:body response) "Select this folder"))
          (is (str/includes? (:body response) "folder &amp; quote"))))
      (finally (.delete file) (.delete child) (.delete root)))))

(deftest service-editing
  (let [ds (database)
        settings (config/build-config {})]
    (db/create-user! ds "admin" "12345" "admin")
    (db/create-user! ds "viewer" "12345" "user")
    (db/create-service! ds example-service)
    (db/create-service! ds (assoc example-service :name "reserved"))
    (let [record (first (db/services ds))
          id (:id record)
          handler (web/routes ds settings)
          request {:request-method :get :uri (str "/services/" id "/settings/edit")
                   :session {:user-id (:id (db/user-by-name ds "admin"))}}
          values (into {} (map (fn [[key value]] [(name key) value]) example-service))
          save #(handler (assoc request :request-method :post :params %))]
      (with-redefs [process/run! (fn [& _] (throw (AssertionError. "Edit ran a process")))]
        (is (= 303 (:status (handler (dissoc request :session)))))
        (doseq [method [:get :post]]
          (is (= 403 (:status (handler
                               (assoc request :request-method method
                                      :session {:user-id (:id (db/user-by-name ds "viewer"))}))))))
        (is (= 404 (:status (handler (assoc request :uri "/services/99999/settings/edit")))))
        (let [body (:body (handler request))]
          (is (str/includes? body "value=\"demo\""))
          (is (str/includes? body "Apply changes"))
          (is (re-find #"id=\"edit-stop-mode-interrupt\"" body)))
        (let [bad (save (assoc values "name" "unsaved" "working_dir" "relative"))]
          (is (= 200 (:status bad)))
          (is (str/includes? (:body bad) "value=\"unsaved\""))
          (is (str/includes? (:body bad) "existing absolute directory"))
          (is (= "demo" (:name (db/service ds id)))))
        (is (str/includes? (:body (save (assoc values "name" "reserved")))
                           "already in use"))
        (is (str/includes? (:body (save (assoc values "stop_command" "")))
                           "stop command is required"))
        (let [result (save (assoc values "name" "renamed" "stop_mode" "interrupt"
                                 "stop_command" "stale command" "health_command" ""))
              saved (db/service ds id)]
          (is (= 204 (:status result)))
          (is (= "serviceUpdated" (get-in result [:headers "HX-Trigger"])))
          (is (= "renamed" (:name saved)))
          (is (= id (:id saved)))
          (is (= "interrupt" (:stop_mode saved)))
          (is (nil? (:stop_command saved)))
          (is (nil? (:health_command saved))))
        (is (str/includes? (:body (handler request)) "value=\"renamed\""))
        (is (= 403 (:status ((web/app ds settings)
                            {:request-method :post :uri (:uri request) :headers {}}))))))))

(deftest separate-session-and-health-labels
  (doseq [session [:active :none :unknown]
          health [:healthy :unhealthy :unknown :not-configured]]
    (let [status {:session session :health health}
          record (assoc example-service :status status
                        :health_command (when (not= :not-configured health) "exit 0"))
          markup (views/html (views/service-list {:role "admin"} [record]))
          [label dot] (get views/states health)
          external? (service/out-of-control? status)]
      (is (= external? (str/includes? markup ">Out of control</span>")))
      (is (str/includes? markup (if external? "Out of control"
                                   ({:active "Session active" :none "No session"
                                     :unknown "Session unknown"} session))))
      (is (str/includes? markup label))
      (is (str/includes? markup dot))
      (is (= (if (or external? (= :unknown session)) 3 1) (count (re-seq #" disabled=" markup))))
      (is (= (not= :not-configured health) (str/includes? markup "data-status-age="))))))

(deftest independent-status-errors
  (let [settings (config/build-config {})]
    (with-redefs [service/running? (fn [& _] (throw (java.io.IOException. "session error")))
                  process/run! (fn [& _] {:exit 0})]
      (is (= {:session :unknown :health :healthy} (service/status settings example-service))))
    (with-redefs [service/running? (constantly true)
                  process/run! (fn [& _] (throw (java.io.IOException. "health error")))]
      (is (= {:session :active :health :unknown} (service/status settings example-service))))))

(deftest partial-service-status-updates
  (doseq [health [nil "" "  " "exit 0"]]
    (let [record (assoc example-service :status (:external status-values) :health_command health)
          markup (views/html (views/service-status-updates {:role "admin"} [record]))]
      (is (= (not (str/blank? health)) (str/includes? markup "data-status-age=")))
      (is (= 5 (count (re-seq #"hx-swap-oob=" markup))))
      (is (not (str/includes? markup "<article")))
      (is (not (str/includes? markup "<details")))
      (is (= 3 (count (re-seq #" disabled=" markup))))))
  (let [record (assoc example-service :status (:healthy status-values))
        admin (views/html (views/service-status-updates {:role "admin"} [record]))
        viewer (views/html (views/service-status-updates {:role "user"} [record]))]
    (is (= 1 (count (re-seq #" disabled=" admin))))
    (is (= "service-message" (get-in (views/service-notice record) [1 :class])))
    (is (not (str/includes? viewer "service-controls-")))
    (is (not (str/includes? viewer "<form")))
    (is (= 3 (count (re-seq #"hx-swap-oob=" viewer))))))

(deftest status-endpoint-authorization
  (let [ds (database)
        settings (config/build-config {})]
    (db/create-user! ds "viewer" "12345" "user")
    (db/create-service! ds example-service)
    (let [handler (web/routes ds settings)
          request {:request-method :get :uri "/service-status"}]
      (is (= 303 (:status (handler request))))
      (is (= "/login" (get-in (handler (assoc request :headers {"hx-request" "true"}))
                              [:headers "HX-Redirect"])))
      (with-redefs [service/status (constantly (:healthy status-values))]
        (let [response (handler (assoc request :session
                                       {:user-id (:id (db/user-by-name ds "viewer"))}))]
          (is (= 200 (:status response)))
          (is (str/includes? (:body response) "hx-swap-oob="))
          (is (not (str/includes? (:body response) "<article"))))))))

(deftest startup-exit-is-reported
  (with-redefs [service/running? (constantly false)]
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"exited during startup"
                         (service/verify-start! {} example-service)))))

(deftest log-access
  (let [ds (database)
        settings (config/build-config {})
        _ (db/create-user! ds "admin" "12345" "admin")
        _ (db/create-user! ds "viewer" "12345" "user")
        _ (db/create-service! ds example-service)
        id (:id (first (db/services ds)))
        handler (web/routes ds settings)
        request {:request-method :get :uri (str "/services/" id "/logs/content")}
        admin (assoc request :session {:user-id (:id (db/user-by-name ds "admin"))})
        viewer (assoc request :session {:user-id (:id (db/user-by-name ds "viewer"))})]
    (with-redefs [logs/tail (fn [& _] "<script>output</script>")]
      (is (= 303 (:status (handler request))))
      (is (= 403 (:status (handler viewer))))
      (is (= 404 (:status (handler (assoc admin :uri "/services/999/logs/content")))))
      (let [response (handler admin)]
        (is (= 200 (:status response)))
        (is (= "text/plain; charset=utf-8" (get-in response [:headers "Content-Type"])))
        (is (= "no-store" (get-in response [:headers "Cache-Control"])))
        (is (= "<script>output</script>" (:body response)))))
    (with-redefs [logs/tail (fn [& _] (throw (java.io.IOException. "locked")))]
      (is (= 503 (:status (handler admin)))))))


(deftest session-control-button-rules
  (doseq [[status disabled] [[{:session :active :health :healthy} #{"start"}]
                             [{:session :active :health :unknown} #{"start"}]
                             [{:session :none :health :unhealthy} #{"stop"}]
                             [{:session :none :health :not-configured} #{"stop"}]
                             [{:session :none :health :healthy} #{"start" "stop" "restart"}]
                             [{:session :unknown :health :healthy} #{"start" "stop" "restart"}]]
          render [#(views/html (views/service-list {:role "admin"} [%]))
                  #(views/html (views/service-status-updates {:role "admin"} [%]))]]
    (let [markup (render (assoc example-service :status status))]
      (doseq [action ["start" "stop" "restart"]]
        (let [pattern (re-pattern (str "(?s)<form[^>]*action=\"/services/42/" action
                                       "\".*?</form>"))
              form (re-find pattern markup)]
          (is (some? form))
          (is (= (contains? disabled action) (str/includes? (or form "") " disabled="))))))))


(deftest account-modal-submission
  (let [ds (database)
        settings (config/build-config {})
        _ (db/create-user! ds "admin" "12345" "admin")
        _ (db/create-user! ds "viewer" "12345" "user")
        handler (web/routes ds settings)
        request {:request-method :post :uri "/users" :headers {"hx-request" "true"}
                 :session {:user-id (:id (db/user-by-name ds "admin"))}}
        submit #(handler (assoc request :params %))
        values {"username" "new-account" "password" "secret-password" "role" "admin"}
        page (:body (handler (assoc request :request-method :get)))]
    (is (str/includes? page "id=\"new-account\""))
    (is (= 2 (count (re-seq #"name=\"role\"[^>]*type=\"radio\"" page))))
    (is (not (str/includes? page "<select")))
    (is (re-find #"<input[^>]*checked[^>]*value=\"user\"" page))
    (let [invalid (submit (assoc values "password" "bad"))]
      (is (= 200 (:status invalid)))
      (is (str/includes? (:body invalid) "alert-error"))
      (is (str/includes? (:body invalid) "value=\"new-account\""))
      (is (re-find #"<input[^>]*checked[^>]*value=\"admin\"" (:body invalid)))
      (is (not (str/includes? (:body invalid) "value=\"bad\"")))
      (is (nil? (db/user-by-name ds "new-account"))))
    (let [created (submit values)]
      (is (= "/users" (get-in created [:headers "HX-Redirect"])))
      (is (= "Account created." (:flash created)))
      (is (= "admin" (:role (db/user-by-name ds "new-account")))))
    (let [duplicate (submit values)]
      (is (str/includes? (:body duplicate) "This name is already in use."))
      (is (not (str/includes? (:body duplicate) "secret-password"))))
    (is (= 403 (:status (handler (assoc request :params values :session
                                       {:user-id (:id (db/user-by-name ds "viewer"))})))))
    (is (= "/login" (get-in (handler (dissoc request :session)) [:headers "HX-Redirect"])))
    (is (= 403 (:status ((web/app ds settings)
                        (assoc request :params values :headers {})))))))


(deftest appearance-on-all-pages
  (doseq [markup [(views/login nil)
                  (views/users-page {:username "admin" :role "admin"} [] nil)
                  (views/dashboard {:username "viewer" :role "user"} [] nil)]]
    (is (str/includes? markup "id=\"appearance-button\""))
    (is (str/includes? markup "id=\"appearance\""))
    (is (= 3 (count (re-seq #"name=\"appearance\"" markup))))
    (is (< (.indexOf markup "/theme.js") (.indexOf markup "/app.css")))
    (is (re-find #"<script src=\"/theme.js[^\"]+\"></script>" markup))
    (is (str/includes? markup "Appearance: Light"))))


(deftest action-progress-replaces-the-session-badge
  (doseq [[action label] [["start" "Starting…"] ["stop" "Stopping…"] ["restart" "Restarting…"]]]
    (let [record (assoc example-service :id 4 :status (:healthy status-values)
                        :job {:phase :running :action action :version 5})
          labels (views/html (views/service-status-labels record))
          update (views/html (views/control-update record))]
      (is (str/includes? labels label))
      (is (not (str/includes? labels "Session active")))
      (is (str/includes? labels "Healthy"))
      (is (not (str/includes? (views/html (views/service-controls record)) label)))
      (is (str/includes? update "id=\"service-session-4\""))
      (is (str/includes? update "hx-swap-oob=\"outerHTML\"")))))

(deftest service-feedback-is-above-the-card-title
  (let [record (assoc example-service :id 4 :status (:external status-values)
                      :job {:phase :finished :action "restart" :version 6 :error "Failed"})
        markup (views/html (views/service-list {:role "admin"} [record]))
        title (.indexOf markup "card-title")]
    (is (< (.indexOf markup "id=\"service-notice-4\"") title))
    (is (< (.indexOf markup "id=\"service-control-feedback-4\"") title))
    (is (< (.indexOf markup "data-control-error=") title))
    (is (not (str/includes? (views/html (views/service-controls record)) "Last restart failed")))
    (is (not (str/includes? (views/html (views/service-list {:role "user"} [record]))
                            "service-control-feedback-4")))))

(deftest control-errors-identify-the-failed-action
  (doseq [[action label] [["start" "Last start failed"] ["stop" "Last stop failed"]
                         ["restart" "Last restart failed"]]]
    (let [markup (views/html
                   (views/service-control-feedback
                     (assoc example-service :id 4 :status (:healthy status-values)
                            :job {:phase :finished :action action :version 6
                                  :error "psmux response timed out."})))]
      (is (str/includes? markup (str label ": psmux response timed out.")))
      (is (str/includes? markup "data-control-failure=\"4:6\""))
      (is (str/includes? markup "Dismiss action error")))))

(deftest attach-command-rendering
  (let [command (service/attach-command {:psmux "C:\\Program Files\\psmux.exe"
                                         :namespace "team's $dev"} {:id 4})
        record (assoc example-service :attach-command command :status (:healthy status-values))]
    (is (= "& 'C:\\Program Files\\psmux.exe' -L 'team''s $dev' attach -t 'svc-4'" command))
    (is (str/includes? (views/html (views/service-list {:role "admin"} [record]))
                       "data-service-attach="))
    (is (not (str/includes? (views/html (views/service-list {:role "user"} [record]))
                            "data-service-attach=")))
    (is (str/includes? (views/html (views/attach-drawer)) "Copy command"))))

(deftest service-url-validation-and-rendering
  (doseq [url [nil "" "http://localhost:8080" "https://example.com/path?q=1&next=2"
               "http://100.64.0.1:3000" "http://[::1]:8080" "HTTPS://example.com"]]
    (is (map? (db/validate-service! (assoc example-service :service_url url)))))
  (doseq [url ["javascript:alert(1)" "data:text/html,test" "file:///C:/test" "ftp://example.com"
               "//example.com" "https://" "http://bad host/" "https://example.com:99999"
               "https://example.com/\nattack"
               (str "https://example.com/" (apply str (repeat 2048 "x")))]]
    (is (thrown? clojure.lang.ExceptionInfo
                 (db/validate-service! (assoc example-service :service_url url)))))
  (doseq [role ["user" "admin"]
          status [(:healthy status-values) (:unmanaged status-values) (:external status-values)]]
    (let [record (assoc example-service :status status
                        :service_url "https://example.com/?a=1&b=2")
          markup (views/html (views/service-list {:role role} [record]))]
      (is (str/includes? markup "(opens in a new tab)"))
      (is (not (str/includes? markup ">Open service<")))
      (is (str/includes? markup "href=\"https://example.com/?a=1&amp;b=2\""))
      (is (str/includes? markup "target=\"_blank\""))
      (is (str/includes? markup "rel=\"noopener noreferrer\""))))
  (is (not (str/includes? (views/html (views/service-list {:role "user"}
                                                        [example-service]))
                          "(opens in a new tab)"))))

(deftest service-url-create-edit-and-clear
  (let [ds (database) settings (config/build-config {})]
    (db/create-user! ds "admin" "12345" "admin")
    (db/create-user! ds "viewer" "12345" "user")
    (let [handler (web/routes ds settings)
          request {:request-method :post :uri "/services"
                   :session {:user-id (:id (db/user-by-name ds "admin"))}}
          values (assoc (into {} (map (fn [[k v]] [(name k) v]) example-service))
                        "service_url" "  http://localhost:8080  ")]
      (is (= 303 (:status (handler (assoc request :params values)))))
      (let [record (first (db/services ds))
            id (:id record)
            edit (assoc request :uri (str "/services/" id "/settings/edit"))]
        (is (= "http://localhost:8080" (:service_url record)))
        (let [form (:body (handler (assoc edit :request-method :get)))]
          (is (str/includes? form "value=\"http://localhost:8080\""))
          (is (str/includes? form "data-clear-field=\"edit-service-url\"")))
        (let [invalid (handler (assoc edit :params (assoc values "service_url" "javascript:bad")))]
          (is (str/includes? (:body invalid) "valid HTTP or HTTPS URL"))
          (is (= "http://localhost:8080" (:service_url (db/service ds id)))))
        (is (= 403 (:status
                    (handler (assoc edit :params values
                                    :session {:user-id (:id (db/user-by-name ds "viewer"))})))))
        (is (= 204 (:status (handler (assoc edit :params
                                          (assoc values "service_url" "https://example.com"))))))
        (is (= "https://example.com" (:service_url (db/service ds id))))
        (is (= 204 (:status (handler (assoc edit :params (assoc values "service_url" "  "))))))
        (is (nil? (:service_url (db/service ds id))))))))

(deftest stop-mode-radio-defaults-and-existing-values
  (doseq [[prefix record mode] [["" {} "interrupt"]
                                ["edit-" {:stop_mode "command" :stop_command "exit 0"} "command"]
                                ["edit-" {:stop_mode "interrupt"} "interrupt"]]]
    (let [markup (views/html (views/stop-mode-fields prefix record))
          radios (re-seq #"<input[^>]*type=\"radio\"[^>]*>" markup)
          command (re-find #"<input[^>]*name=\"stop_command\"[^>]*>" markup)]
      (is (= 2 (count radios)))
      (is (some #(and (str/includes? % "checked=")
                      (str/includes? % (str "value=\"" mode "\""))) radios))
      (is (= (= mode "interrupt") (str/includes? command "disabled=")))
      (is (not (str/includes? markup "hidden="))))))

(deftest dashboard-loads-before-status-checks
  (let [ds (database)
        settings (config/build-config {})
        calls (atom 0)]
    (db/create-user! ds "admin" "12345" "admin")
    (db/create-user! ds "viewer" "12345" "user")
    (db/create-service! ds example-service)
    (let [handler (web/routes ds settings)]
      (with-redefs [process/run! (fn [& _]
                                  (swap! calls inc)
                                  {:exit 0})]
        (doseq [username ["admin" "viewer"]
                uri ["/" "/services"]]
          (let [response (handler {:request-method :get :uri uri
                                   :session {:user-id (:id (db/user-by-name ds username))}})
                body (:body response)]
            (is (= 200 (:status response)))
            (is (zero? @calls) "Initial pages must never launch status processes")
            (is (str/includes? body "loading loading-spinner loading-sm"))
            (is (str/includes? body "Checking service status"))
            (is (not (str/includes? body "Checking session")))
            (is (not (str/includes? body "Checking health")))
            (is (not (str/includes? body "load, every 10s")))
            (is (str/includes? body "service-stream-status"))
            (is (not (str/includes? body "data-status-age=")))
            (is (= (if (= username "admin") 3 0)
                   (count (re-seq #"<button[^>]* disabled=" body))))))
        (let [response (handler {:request-method :get :uri "/service-status"
                                 :session {:user-id (:id (db/user-by-name ds "admin"))}})
              body (:body response)]
          (is (= 200 (:status response)))
          (is (= 2 @calls) "Only the asynchronous request launches the two checks")
          (is (str/includes? body "Session active"))
          (is (str/includes? body "Healthy"))
          (is (str/includes? body "data-status-age=")))
        (let [before @calls]
          (is (= 303 (:status (handler {:request-method :get :uri "/service-status"}))))
          (is (= before @calls)))))))

(deftest status-checks-run-in-bounded-parallel
  (let [settings (config/build-config {})
        records (mapv #(assoc example-service :id %) (range 1 9))
        started (java.util.concurrent.CountDownLatch. 4)
        active (atom 0)
        peak (atom 0)
        checked (atom [])]
    (with-redefs [db/services (constantly records)
                  jobs/snapshot (fn [& _] nil)
                  service/status
                  (fn [_ record]
                    (let [n (swap! active inc)]
                      (swap! peak max n)
                      (.countDown started)
                      (try
                        (when-not (.await started 3 java.util.concurrent.TimeUnit/SECONDS)
                          (throw (ex-info "Checks did not run concurrently" {})))
                        (swap! checked conj (:id record))
                        (if (= 3 (:id record)) (:unknown status-values) (:healthy status-values))
                        (finally (swap! active dec)))))]
      (let [result (#'web/service-states nil settings)]
        (is (= 4 @peak))
        (is (zero? @active) "No workers remain after the request finishes")
        (is (= (set (range 1 9)) (set @checked)))
        (is (= (range 1 9) (map :id result)) "Completion order does not reorder services")
        (is (= (:unknown status-values) (:status (nth result 2))))
        (is (= 7 (count (filter #(= :healthy (get-in % [:status :health])) result))))))))

(deftest parallel-status-preserves-job-version-and-skips-busy-services
  (let [settings (config/build-config {})
        version (atom {:version 1 :phase :finished})
        checked (atom [])]
    (with-redefs [db/services (constantly [(assoc example-service :id 1)
                                         (assoc example-service :id 2)])
                  jobs/snapshot (fn [_ id] (if (= id 1) @version
                                              {:version 3 :phase :running :action "start"}))
                  service/status (fn [_ record]
                                   (swap! checked conj (:id record))
                                   (reset! version {:version 2 :phase :running :action "stop"})
                                   (:healthy status-values))]
      (let [[idle busy] (#'web/service-states nil settings)]
        (is (= [1] @checked))
        (is (= 1 (get-in idle [:job :version]))
            "An old status must not be stamped with a newer action version")
        (is (= 3 (get-in busy [:job :version])))
        (is (= (:unknown status-values) (:status busy)))))
    (with-redefs [db/services (constantly [])]
      (is (= [] (#'web/service-states nil settings))))))
