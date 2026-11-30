(ns ^{:clojure.tools.namespace.repl/load false
      :clojure.tools.namespace.repl/unload false}
 psmux-dashboard.jobs
  "Stable job state and locks. Resolve reloadable application code only inside the read lock."
  (:import [java.util UUID]
           [java.util.concurrent ThreadPoolExecutor TimeUnit ArrayBlockingQueue ThreadFactory]
           [java.util.concurrent.locks ReentrantReadWriteLock]))

(defonce scopes (atom {}))
(defonce code-lock (ReentrantReadWriteLock. true))
(defonce executor
  (ThreadPoolExecutor.
   4 4 0 TimeUnit/MILLISECONDS (ArrayBlockingQueue. 64)
   (reify ThreadFactory
     (newThread [_ runnable]
       (doto (Thread. runnable "service-control") (.setDaemon true))))))

(defn with-refresh-lock! [f]
  (let [lock (.writeLock code-lock)]
    (.lock lock)
    (try (f) (finally (.unlock lock)))))

(defn runtime [config]
  (let [key (:control-lock config)]
    (or (get @scopes key)
        (get (swap! scopes #(if (contains? % key) %
                               (assoc % key {:entries (atom {}) :locks (atom {})}))) key))))

(defn service-lock [config id]
  (let [locks (:locks (runtime config))]
    (or (get @locks id)
        (get (swap! locks #(if (contains? % id) % (assoc % id (Object.)))) id))))

(defn snapshot [config id]
  (get @(:entries (runtime config)) id))

(defn busy? [job] (= :running (:phase job)))

(defn with-idle! [config id f]
  (let [entries (:entries (runtime config))]
    (locking entries
      (when (busy? (get @entries id))
        (throw (ex-info "A service action is already in progress." {:status 409})))
      (f))))

(defn- run-job! [config record action]
  (let [lock (.readLock code-lock)
        entries (:entries (runtime config))
        id (:id record)]
    (.lock lock)
    (try
      (let [result ((requiring-resolve 'psmux-dashboard.service/perform-job!) config record action)]
        (swap! entries update id #(merge % result {:phase :finished :version (inc (:version %))})))
      (catch Throwable _
        (swap! entries update id
               #(assoc % :phase :finished :version (inc (:version %))
                       :error "Service action failed. Check the server logs."
                       :status {:session :unknown :health :unknown})))
      (finally (.unlock lock)))))

(defn submit! [config id action read-record]
  (when-not (contains? #{"start" "stop" "restart"} action)
    (throw (ex-info "Unsupported action." {:status 400})))
  (with-idle!
    config id
    #(let [record (or (read-record)
                      (throw (ex-info "Service not found." {:status 404})))
           entries (:entries (runtime config))
           previous (get @entries id)
           job {:phase :running :action action :request-id (str (UUID/randomUUID))
                :version (inc (get previous :version 0))}]
       (swap! entries assoc id job)
       (try
         (.execute executor ^Runnable (bound-fn [] (run-job! config record action)))
         job
         (catch java.util.concurrent.RejectedExecutionException _
           (swap! entries assoc id (assoc job :phase :finished :version (inc (:version job))
                                         :error "Service queue is full. Try again shortly."))
           (throw (ex-info "Service queue is full. Try again shortly." {:status 503})))))))
