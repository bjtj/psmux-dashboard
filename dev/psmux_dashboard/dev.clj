(ns ^{:clojure.tools.namespace.repl/load false
      :clojure.tools.namespace.repl/unload false}
 psmux-dashboard.dev
  "Stable development supervisor. Never retains Vars from reloadable namespaces."
  (:require [clojure.set :as set]
            [clojure.string :as str]
            [clojure.tools.namespace.file :as namespace-file]
            [clojure.tools.namespace.reload :as namespace-reload]
            [clojure.tools.namespace.repl :as namespaces]
            [nextjournal.beholder :as beholder]
            [ring.adapter.jetty :as jetty]
            [ring.middleware.session.memory :refer [memory-store]])
  (:import [java.util.concurrent ScheduledThreadPoolExecutor TimeUnit Future]
           [java.util.concurrent.locks ReentrantReadWriteLock]))

(defonce runtime (atom nil))

(defn source-event? [{:keys [type path]}]
  (or (= type :overflow)
      (and (contains? #{:create :modify :delete} type)
           path
           (let [filename (str (.getFileName ^java.nio.file.Path path))]
             (and (not (str/starts-with? filename "."))
                  (not (str/starts-with? filename "#"))
                  (boolean (re-matches #".+\.cljc?" filename)))))))

(defn unavailable [status]
  {:status 503
   :headers {"Content-Type" "text/plain; charset=utf-8" "Cache-Control" "no-store" "Retry-After"
             "1"}
   :body (if (= status :error)
           "개발 코드 갱신에 실패했습니다. 터미널 오류를 확인하고 파일을 수정·저장하세요."
           "개발 코드를 갱신 중입니다. 잠시 후 다시 시도하세요.")})

(defn dispatch [system request]
  (let [lock (.readLock ^ReentrantReadWriteLock (:lock system))]
    (if (.tryLock lock 0 TimeUnit/MILLISECONDS)
      (try
        (let [{:keys [status handler]} @(:application system)]
          (if (= :ready status) (handler request) (unavailable status)))
        (finally (.unlock lock)))
      (unavailable :reloading))))

(defn rebuild-handler [system]
  ((requiring-resolve 'psmux-dashboard.web/app) (:ds system) (:config system)))

(defn refresh-code! []
  ;; tools.namespace 1.5.1 omits dependency-free nodes from its graph. Its
  ;; file map still tracks them, so explicitly unload deleted/renamed orphans.
  (let [before (set (vals (::namespace-file/filemap namespaces/refresh-tracker)))
        result (binding [*ns* (the-ns 'psmux-dashboard.dev)] (namespaces/refresh))]
    (when (= :ok result)
      (doseq [removed (set/difference before (set (vals (::namespace-file/filemap
                                                         namespaces/refresh-tracker))))]
        (when (find-ns removed) (namespace-reload/remove-lib removed))))
    result))

(defn- reload-application! [system]
  (let [lock (.writeLock ^ReentrantReadWriteLock (:lock system))]
    (.lock lock)
    (try
      (when-not @(:stopped? system)
        (reset! (:application system) {:status :reloading})
        (try
          (let [result (refresh-code!)]
            (when-not (= :ok result)
              (throw (if (instance? Throwable result) result (ex-info "Namespace refresh failed"
                                                                      {}))))
            (reset! (:application system) {:status :ready :handler (rebuild-handler system)})
            (println "[dev] Code reloaded."))
          (catch Throwable error
            (reset! (:application system) {:status :error})
            (binding [*out* *err*]
              (println "[dev] Reload failed; save corrected source to retry.")
              (.printStackTrace error)))))
      (finally (.unlock lock)))))

(defn reload-system! [system]
  ;; Let in-flight jobs finish before blocking HTTP and unloading application code.
  ((requiring-resolve 'psmux-dashboard.jobs/with-refresh-lock!)
   #(reload-application! system)))

(defn reload! []
  (when-let [system @runtime] (reload-system! system)))

(defn schedule-reload! [system event]
  (when (source-event? event)
    (locking (:pending system)
      (when-not @(:stopped? system)
        (when-let [task @(:pending system)] (.cancel ^Future task false))
        (reset! (:pending system)
                (.schedule ^ScheduledThreadPoolExecutor (:executor system)
                           ^Runnable #(reload-system! system) 300 TimeUnit/MILLISECONDS))))))

(defn stop! []
  (locking runtime
    (when-let [system @runtime]
      (locking (:pending system)
        (reset! (:stopped? system) true)
        (when-let [task @(:pending system)] (.cancel ^Future task false)))
      (when-let [watcher (:watcher system)] (beholder/stop watcher))
      (.shutdownNow ^ScheduledThreadPoolExecutor (:executor system))
      ;; Wait for any running refresh before releasing the supervisor.
      (let [lock (.writeLock ^ReentrantReadWriteLock (:lock system))]
        (.lock lock)
        (try (reset! (:application system) {:status :stopped})
             (finally (.unlock lock))))
      (when-let [server (:server system)] (.stop ^org.eclipse.jetty.server.Server server))
      (reset! runtime nil))))

(defn start!
  ([] (start! nil))
  ([settings-override]
   (locking runtime
     (or @runtime
         (do
           (namespaces/set-refresh-dirs "src")
          ;; Establish the dependency graph before accepting requests.
           (let [result (refresh-code!)]
             (when-not (= :ok result) (throw result)))
           (let [settings (assoc (or settings-override ((requiring-resolve
                                                         'psmux-dashboard.core/config)))
                                 :session-store (memory-store))
                 context ((requiring-resolve 'psmux-dashboard.core/create-context!) settings)
                 system (merge context
                               {:application (atom {:status :starting})
                                :lock (ReentrantReadWriteLock. true)
                                :executor (doto (ScheduledThreadPoolExecutor. 1)
                                            (.setRemoveOnCancelPolicy true))
                                :pending (atom nil) :stopped? (atom false)})]
             (reset! runtime system)
             (try
               (reset! (:application system) {:status :ready :handler (rebuild-handler system)})
               (swap! runtime assoc :server
                      (jetty/run-jetty #(dispatch system %)
                              {:host (:host settings) :port (:port settings) :join? false}))
               (swap! runtime assoc :watcher (beholder/watch #(schedule-reload! system %) "src"))
               (println (str "[dev] http://" (:host settings) ":" (:port settings)
                             " — watching src/"))
               @runtime
               (catch Throwable error (stop!) (throw error)))))))))

(defn -main [& _]
  (let [hook (Thread. ^Runnable stop!)]
    (.addShutdownHook (Runtime/getRuntime) hook)
    (try
      (.join ^org.eclipse.jetty.server.Server (:server (start!)))
      (finally
        (stop!)
        (try (.removeShutdownHook (Runtime/getRuntime) hook)
             (catch IllegalStateException _ nil))))))
