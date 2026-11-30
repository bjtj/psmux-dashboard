(ns ^{:clojure.tools.namespace.repl/load false
      :clojure.tools.namespace.repl/unload false}
 psmux-dashboard.stream
  "Stable WebSocket lifecycle. Resolve application Vars only under the code read lock."
  (:require [psmux-dashboard.jobs :as jobs]
            [ring.websocket :as ws])
  (:import [java.util.concurrent ScheduledThreadPoolExecutor TimeUnit ThreadFactory]))

(defonce hubs (atom {}))
(defonce revoked (atom {}))

(defn valid-session? [session]
  (let [id (:stream-id session)
        expires (:stream-expires session)]
    (and (string? id) (number? expires) (> expires (System/currentTimeMillis))
         (not (contains? @revoked id)))))

(defn- with-code [f]
  (let [lock (.readLock jobs/code-lock)]
    (.lock lock)
    (try (f) (finally (.unlock lock)))))

(defn- close! [socket code reason]
  (try (ws/close socket code reason) (catch Exception _ nil)))

(defn revoke! [session]
  (when-let [id (:stream-id session)]
    (swap! revoked #(assoc (into {} (filter (fn [[_ expiry]]
                                             (> expiry (System/currentTimeMillis))) %))
                          id (:stream-expires session)))
    (doseq [hub (vals @hubs)
            [socket client] @(:clients hub)
            :when (= id (get-in client [:session :stream-id]))]
      (close! socket 1008 "Session expired"))))

(defn refresh-health! [hub]
  (try
    (with-code
      #(let [records ((requiring-resolve 'psmux-dashboard.web/stream-health)
                      (:ds hub) (:config hub))]
         (swap! (:health hub) (fn [{:keys [generation]}]
                               {:generation (inc generation) :records records}))))
    (catch Exception _ nil)))

(defn publish! [hub]
  (try
    (with-code
      #(let [health @(:health hub)
             records ((requiring-resolve 'psmux-dashboard.web/stream-records)
                      (:ds hub) (:config hub) (:records health))]
         (doseq [[socket client] @(:clients hub)]
           (let [user ((requiring-resolve 'psmux-dashboard.db/user-by-id)
                       (:ds hub) (get-in client [:session :user-id]))
                 now (System/currentTimeMillis)]
             (cond
               (not (and user (valid-session? (:session client))))
               (close! socket 1008 "Session expired")
               (and @(:sending? client) (> (- now @(:send-started client)) 30000))
               (close! socket 1011 "Send timed out")
               :else
               (let [key [(:generation health) records (:role user) @(:refresh client)]
                     changed? (not= key @(:last-key client))
                     heartbeat? (> (- now @(:last-sent client)) 15000)]
                 (when (and (or changed? heartbeat?)
                            (compare-and-set! (:sending? client) false true))
                   (reset! (:send-started client) now)
                   (try
                     (let [message (if changed?
                                     ((requiring-resolve 'psmux-dashboard.web/stream-markup)
                                      user records (:csrf client))
                                     "heartbeat")]
                       (ws/send socket message
                                (fn []
                                  (reset! (:last-key client) key)
                                  (reset! (:last-sent client) now)
                                  (reset! (:sending? client) false))
                                (fn [_] (close! socket 1011 "Send failed"))))
                     (catch Exception _ (close! socket 1011 "Send failed"))))))))))
    (catch Exception _ nil)))

(defn- hub! [ds config]
  (locking hubs
    (or (get @hubs (:control-lock config))
        (let [executor (doto
                         (ScheduledThreadPoolExecutor.
                           2 (reify ThreadFactory
                               (newThread [_ runnable]
                                 (doto (Thread. runnable "service-stream") (.setDaemon true)))))
                         (.setRemoveOnCancelPolicy true))
              hub {:ds ds :config config :clients (atom {}) :executor executor
                   :health (atom {:generation 0 :records []})}]
          (swap! hubs assoc (:control-lock config) hub)
          (.scheduleWithFixedDelay executor ^Runnable #(refresh-health! hub)
                                   0 10000 TimeUnit/MILLISECONDS)
          (.scheduleWithFixedDelay executor ^Runnable #(publish! hub)
                                   0 500 TimeUnit/MILLISECONDS)
          hub))))

(defn disconnect! [config socket]
  (locking hubs
    (when-let [hub (get @hubs (:control-lock config))]
      (swap! (:clients hub) dissoc socket)
      (when (empty? @(:clients hub))
        (.shutdown ^ScheduledThreadPoolExecutor (:executor hub))
        (swap! hubs dissoc (:control-lock config))))))

(defn listener [ds config session csrf]
  {:on-open
   (fn [socket]
     (if-not (valid-session? session)
       (close! socket 1008 "Session expired")
       (locking hubs
         (let [hub (hub! ds config)]
           (swap! (:clients hub) assoc socket
                  {:session session :csrf csrf :sending? (atom false)
                   :last-key (atom nil) :last-sent (atom 0) :refresh (atom 0)
                   :send-started (atom 0)})))))
   :on-message (fn [socket message]
                 (if (= "refresh" message)
                   (when-let [client (get @(get-in @hubs [(:control-lock config) :clients]
                                                  (atom {})) socket)]
                     (swap! (:refresh client) inc))
                   (close! socket 1008 "Read-only connection")))
   :on-close (fn [socket _ _] (disconnect! config socket))
   :on-error (fn [socket _]
               (disconnect! config socket)
               (close! socket 1011 "Connection failed"))})
