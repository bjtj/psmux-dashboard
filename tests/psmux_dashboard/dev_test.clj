(ns psmux-dashboard.dev-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing run-tests]]
            [psmux-dashboard.dev :as dev]
            [ring.middleware.session.store :as session])
  (:import [java.nio.file Paths Files]
           [java.util UUID]
           [java.util.concurrent ScheduledThreadPoolExecutor TimeUnit]
           [java.util.concurrent.locks ReentrantReadWriteLock]))

(defn await-condition [pred]
  (let [deadline (+ (System/nanoTime) 15000000000)]
    (loop []
      (cond (pred) true
            (> (System/nanoTime) deadline) false
            :else (do (Thread/sleep 50) (recur))))))

(deftest watched-events
  (doseq [name ["view.clj" "shared.cljc"]]
    (is (dev/source-event? {:type :modify :path (Paths/get name (make-array String 0))})))
  (doseq [name [".view.clj" "#view.clj" "view.clj~" "app.css" ".env" "data.mv.db"]]
    (is (not (dev/source-event? {:type :modify :path (Paths/get name (make-array String 0))}))))
  (is (dev/source-event? {:type :overflow})))

(deftest request-gate-and-failure
  (let [system {:lock (ReentrantReadWriteLock. true) :stopped? (atom false)
                :application (atom {:status :ready :handler (constantly {:status 200})})}
        write-lock (.writeLock ^ReentrantReadWriteLock (:lock system))]
    (is (= 200 (:status (dev/dispatch system {}))))
    (.lock write-lock)
    (try
      (is (= 503 (:status @(future (dev/dispatch system {})))))
      (finally (.unlock write-lock)))
    (reset! (:application system) {:status :error})
    (is (= 503 (:status (dev/dispatch system {}))))))

(deftest debounced-events
  (let [calls (atom 0)
        system {:stopped? (atom false) :pending (atom nil) :executor (ScheduledThreadPoolExecutor.
                                                                      1)}]
    (try
      (with-redefs [dev/reload-system! (fn [_] (swap! calls inc))]
        (dotimes [_ 5] (dev/schedule-reload! system {:type :overflow}))
        (.get ^java.util.concurrent.Future @(:pending system) 5 TimeUnit/SECONDS)
        (is (= 1 @calls)))
      (finally (.shutdownNow ^ScheduledThreadPoolExecutor (:executor system))))))

(deftest watcher-refresh-and-recovery
  ;; A uniquely named disposable source exercises actual filesystem events without
  ;; editing application files or invoking any psmux command.
  (let [suffix (str/replace (str (UUID/randomUUID)) "-" "")
        ns-name (str "psmux-dashboard.reload-probe-" suffix)
        file (io/file "src" "psmux_dashboard" (str "reload_probe_" suffix ".clj"))
        source #(str "(ns " ns-name ")\n(defn value [] " % ")\n")
        value-symbol (symbol ns-name "value")
        key-file (io/file (System/getProperty "java.io.tmpdir") (str suffix ".key"))
        settings {:host "127.0.0.1" :port 0 :database-url (str "jdbc:h2:mem:" suffix
                                                               ";DB_CLOSE_DELAY=-1")
                  :admin-user "dev-test" :admin-password "12345" :secure-cookie? false
                  :session-key-file (.getPath key-file)
                  :control-lock (Object.) :timeout-ms 10000}]
    (try
      (spit file (source 1))
      (let [system (dev/start! settings)
            store (get-in system [:config :session-store])
            user-id (:id ((requiring-resolve 'psmux-dashboard.db/user-by-name) (:ds system)
                                                                               "dev-test"))
            session-id (session/write-session store nil
                          {:user-id user-id :stream-id (str (UUID/randomUUID))
                           :stream-expires (+ (System/currentTimeMillis) 60000)})
            request {:request-method :get :uri "/users"
                     :headers {"cookie" (str "ring-session="
                                             (java.net.URLEncoder/encode session-id "UTF-8"))}}
            first-handler (:handler @(:application system))
            job-state ((requiring-resolve 'psmux-dashboard.jobs/runtime) (:config system))
            service-lock ((requiring-resolve 'psmux-dashboard.jobs/service-lock)
                          (:config system) 999)]
        (swap! (:entries job-state) assoc 999 {:phase :finished :version 2})
        (is (= 1 ((resolve value-symbol))))
        (is (= 200 (:status (dev/dispatch system request))))
        (testing "saving reloads code and rebuilds handlers without clearing login/config"
          (spit file (source 2))
          (is (await-condition #(and (= :ready (:status @(:application system)))
                                     (not (identical? first-handler (:handler @(:application
                                                                                system)))))))
          (is (= 2 ((resolve value-symbol))))
          (is (identical? job-state
                          ((requiring-resolve 'psmux-dashboard.jobs/runtime) (:config system))))
          (is (identical? service-lock
                          ((requiring-resolve 'psmux-dashboard.jobs/service-lock)
                           (:config system) 999)))
          (is (= 2 (:version ((requiring-resolve 'psmux-dashboard.jobs/snapshot)
                             (:config system) 999))))
          (is (identical? (:config system) (:config @dev/runtime)))
          (is (= 200 (:status (dev/dispatch system request)))))
        (testing "syntax failure blocks requests; next save recovers automatically"
          (spit file (str "(ns " ns-name ")\n(defn broken ["))
          (is (await-condition #(= :error (:status @(:application system)))))
          (is (= 503 (:status (dev/dispatch system request))))
          (spit file (source 3))
          (is (await-condition #(= :ready (:status @(:application system)))))
          (is (= 3 ((resolve value-symbol))))
          (is (= 200 (:status (dev/dispatch system request)))))
        (testing "deleting a namespace removes its definitions"
          (Files/delete (.toPath file))
          (is (await-condition #(and (= :ready (:status @(:application system))) (nil? (find-ns
                              (symbol ns-name))))))))
      (finally
        (dev/stop!)
        (Files/deleteIfExists (.toPath file))
        (Files/deleteIfExists (.toPath key-file))
        (when (find-ns (symbol ns-name)) (remove-ns (symbol ns-name)))))
    (is (nil? @dev/runtime))))

(defn -main [& _]
  (let [result (run-tests 'psmux-dashboard.dev-test)]
    (shutdown-agents)
    (System/exit (if (zero? (+ (:fail result) (:error result))) 0 1))))
