(ns psmux-dashboard.stream-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [psmux-dashboard.config :as config]
            [psmux-dashboard.db :as db]
            [psmux-dashboard.jobs :as jobs]
            [psmux-dashboard.logs :as logs]
            [psmux-dashboard.service :as service]
            [psmux-dashboard.stream :as stream]
            [psmux-dashboard.web :as web]
            [ring.adapter.jetty :as jetty]
            [ring.websocket :as ws])
  (:import [java.net URI CookieManager]
           [java.net.http HttpClient HttpRequest HttpRequest$BodyPublishers
            HttpResponse$BodyHandlers WebSocket WebSocket$Listener]
           [java.util UUID]
           [java.util.concurrent LinkedBlockingQueue TimeUnit CompletableFuture]))

(defn- database []
  (db/init! (str "jdbc:h2:mem:stream-" (UUID/randomUUID) ";DB_CLOSE_DELAY=-1")))

(defn- session [id]
  {:user-id id :stream-id (str (UUID/randomUUID))
   :stream-expires (+ (System/currentTimeMillis) 60000)})

(deftest websocket-access-and-origin-checks
  (let [ds (database)
        settings (config/build-config {})
        _ (db/create-user! ds "viewer" "12345" "user")
        user (db/user-by-name ds "viewer")
        handler (web/routes ds settings)
        request {:request-method :get :uri "/service-stream" :scheme :http
                 :headers {"host" "localhost:9999" "origin" "http://localhost:9999"
                           "upgrade" "websocket" "connection" "Upgrade"}
                 :session (session (:id user))}]
    (is (= 401 (:status (handler (dissoc request :session)))))
    (doseq [origin [nil "null" "http://evil.test" "https://localhost:9999"
                    "http://localhost:9998"]]
      (is (= 403 (:status (handler (assoc-in request [:headers "origin"] origin))))))
    (is (= 426 (:status (handler (update request :headers dissoc "upgrade")))))
    (is (map? (::ws/listener (handler request))))
    (stream/revoke! (:session request))
    (is (= 401 (:status (handler request))))))

(deftest cached-health-cannot-overwrite-a-newer-control-result
  (let [ds (database) settings (config/build-config {})
        _ (db/create-service! ds {:name "test" :working_dir (System/getProperty "user.dir")
                                  :start_command "unused" :stop_mode "interrupt"})
        record (first (db/services ds))
        id (:id record)
        old (assoc record :job {:version 1} :status {:session :active :health :healthy})]
    (swap! (:entries (jobs/runtime settings)) assoc id
           {:version 3 :phase :finished :status {:session :none :health :not-configured}})
    (is (= :none (get-in (first (web/stream-records ds settings [old])) [:status :session])))))

(deftest logs-require-admin-and-an-existing-service
  (let [ds (database) settings (config/build-config {})]
    (with-redefs [logs/tail (fn [& _] (throw (AssertionError. "Must not read logs")))]
      (is (= "forbidden" (first (web/stream-logs ds settings {:role "user"} 1))))
      (is (= "missing" (first (web/stream-logs ds settings {:role "admin"} 1)))))))

(defn- request! [client url method body]
  (let [builder (HttpRequest/newBuilder (URI. url))]
    (when (= method "POST")
      (.header builder "Content-Type" "application/x-www-form-urlencoded"))
    (.send ^HttpClient client (.build (.method builder method
                                               (HttpRequest$BodyPublishers/ofString body)))
           (HttpResponse$BodyHandlers/ofString))))

(defn- csrf [html]
  (second (re-find #"name=\"__anti-forgery-token\"[^>]*value=\"([^\"]+)\"" html)))

(defn- await-message [queue pattern]
  (let [deadline (+ (System/currentTimeMillis) 10000)]
    (loop []
      (when (< (System/currentTimeMillis) deadline)
        (let [message (.poll ^LinkedBlockingQueue queue 500 TimeUnit/MILLISECONDS)]
          (if (and message (re-find pattern message)) message (recur)))))))

(deftest real-jetty-websocket-auth-push-and-logout
  (let [ds (database)
        settings (config/build-config {})
        _ (db/create-user! ds "admin" "12345" "admin")
        _ (db/create-service! ds {:name "test" :working_dir (System/getProperty "user.dir")
                                  :start_command "unused" :stop_mode "interrupt"})
        id (:id (first (db/services ds)))
        queue (LinkedBlockingQueue.)
        closed (promise)
        text (StringBuilder.)
        log-text (atom "한글 ── \u001b[31mred\u001b[0m <script>text</script>")
        reads (atom 0)]
    (with-redefs [service/status (constantly {:session :active :health :not-configured})
                  logs/tail (fn [_ _] (swap! reads inc) @log-text)]
      (let [server (jetty/run-jetty (web/app ds settings)
                                    {:host "127.0.0.1" :port 0 :join? false})
            port (.getLocalPort (first (.getConnectors server)))
            base (str "http://127.0.0.1:" port)
            client (.build (.cookieHandler (HttpClient/newBuilder) (CookieManager.)))]
        (try
          (let [login (request! client (str base "/login") "GET" "")
                token (csrf (.body login))
                signed (request! client (str base "/login") "POST"
                                  (str "username=admin&password=12345&__anti-forgery-token="
                                       (java.net.URLEncoder/encode token "UTF-8")))
                page (request! client (str base "/") "GET" "")
                socket (.get
                         (.buildAsync (.header (.newWebSocketBuilder client) "Origin" base)
                                      (URI. (str "ws://127.0.0.1:" port "/service-stream"))
                                      (reify WebSocket$Listener
                                        (onOpen [_ socket] (.request socket 1))
                                        (onText [_ socket data last?]
                                          (.append text data)
                                          (when last?
                                            (.offer queue (str text))
                                            (.setLength text 0))
                                          (.request socket 1)
                                          (CompletableFuture/completedFuture nil))
                                        (onClose [_ _ code _]
                                          (deliver closed code)
                                          (CompletableFuture/completedFuture nil))
                                        (onError [_ _ error] (deliver closed error))))
                         10 TimeUnit/SECONDS)]
            (is (= 303 (.statusCode signed)))
            (let [message (await-message queue #"Session active")]
              (is (string? message))
              (is (str/includes? (or message "") "__anti-forgery-token"))
              (is (str/includes? (or message "") (csrf (.body page)))))
            (swap! (:entries (jobs/runtime settings)) assoc id
                   {:phase :running :action "restart" :version 1})
            (is (string? (await-message queue #"Restarting")))
            (swap! (:entries (jobs/runtime settings)) assoc id
                   {:phase :finished :action "restart" :version 2 :error "Mock failure"
                    :status {:session :active :health :not-configured}})
            (is (string? (await-message queue #"Last restart failed: Mock failure")))
            (is (zero? @reads) "Closed log panels never read files")
            (.get (.sendText socket (str "logs:" id ":1") true) 5 TimeUnit/SECONDS)
            (is (= (str "log:1:" id "\ndata\n" @log-text)
                   (await-message queue #"^log:")))
            (reset! log-text "new log line")
            (is (= (str "log:1:" id "\ndata\nnew log line")
                   (await-message queue #"new log line")))
            (.get (.sendText socket "logs:stop" true) 5 TimeUnit/SECONDS)
            (Thread/sleep 650)
            (let [before @reads]
              (Thread/sleep 650)
              (is (= before @reads) "Unsubscribing stops file reads"))
            (request! client (str base "/logout") "POST"
                      (str "__anti-forgery-token="
                           (java.net.URLEncoder/encode (csrf (.body page)) "UTF-8")))
            (is (= 1008 (deref closed 5000 :timeout)))
            (.abort ^WebSocket socket))
          (finally (.stop server)))))))
