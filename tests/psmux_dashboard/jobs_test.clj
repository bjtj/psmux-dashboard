(ns psmux-dashboard.jobs-test
  (:require [clojure.test :refer [deftest is]]
            [psmux-dashboard.config :as config]
            [psmux-dashboard.jobs :as jobs]
            [psmux-dashboard.service :as service]))

(defn await-finished [settings id]
  (loop [remaining 300]
    (if (and (jobs/busy? (jobs/snapshot settings id)) (pos? remaining))
      (do (Thread/sleep 10) (recur (dec remaining)))
      (jobs/snapshot settings id))))

(deftest independent-jobs-and-reload-gate
  (let [settings (config/build-config {})
        entered [(promise) (promise)]
        release (promise)
        reloaded (promise)]
    (with-redefs [service/perform-job!
                  (fn [_ record _]
                    (deliver (nth entered (dec (:id record))) true)
                    (deref release 5000 nil)
                    {:status {:session :active :health :not-configured}})]
      (try
        (doseq [id [1 2]] (jobs/submit! settings id "start" #(hash-map :id id)))
        (doseq [signal entered] (is (= true (deref signal 2000 false))))
        (is (thrown? clojure.lang.ExceptionInfo
                     (jobs/submit! settings 1 "stop" #(hash-map :id 1))))
        (is (thrown? clojure.lang.ExceptionInfo (jobs/with-idle! settings 1 (fn []))))
        (is (= :saved (jobs/with-idle! settings 3 (constantly :saved))))
        (is (not (identical? (jobs/service-lock settings 1) (jobs/service-lock settings 2))))
        (let [reload (future (jobs/with-refresh-lock! #(deliver reloaded true)))]
          (is (= :waiting (deref reloaded 50 :waiting)))
          (deliver release true)
          (is (not= :timeout (deref reload 3000 :timeout)))
          (is (= true (deref reloaded 100 false))))
        (doseq [id [1 2]]
          (is (= :finished (:phase (await-finished settings id)))))
        (finally
          (deliver release true)
          (doseq [id [1 2]] (await-finished settings id)))))))

(deftest request-identities-survive-completion-and-do-not-reuse-reset-versions
  (with-redefs [service/perform-job! (fn [& _] {:error "Failed"})]
    (let [first-config (config/build-config {})
          second-config (config/build-config {})
          first-job (jobs/submit! first-config 4 "restart" #(hash-map :id 4))
          second-job (jobs/submit! second-config 4 "restart" #(hash-map :id 4))]
      (is (= 1 (:version first-job) (:version second-job)))
      (is (string? (:request-id first-job)))
      (is (not= (:request-id first-job) (:request-id second-job)))
      (is (= (:request-id first-job) (:request-id (await-finished first-config 4))))
      (is (= (:request-id second-job) (:request-id (await-finished second-config 4)))))))

(deftest failures-release-service-for-retry
  (let [settings (config/build-config {})]
    (with-redefs [service/perform-job! (fn [& _] (throw (Exception. "private detail")))]
      (jobs/submit! settings 1 "stop" #(hash-map :id 1))
      (let [job (await-finished settings 1)]
        (is (= :finished (:phase job)))
        (is (= "Service action failed. Check the server logs." (:error job)))))
    (with-redefs [service/perform-job! (fn [& _] {:status {:session :none}})]
      (let [job (jobs/submit! settings 1 "stop" #(hash-map :id 1))]
        (is (= 3 (:version job)))
        (is (nil? (:error (await-finished settings 1))))))))
