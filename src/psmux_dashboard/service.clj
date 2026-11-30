(ns psmux-dashboard.service
  (:require [clojure.string :as str]
            [psmux-dashboard.process :as process]
            [psmux-dashboard.logs :as logs]
            [psmux-dashboard.jobs :as jobs])
  (:import [java.nio.charset StandardCharsets]
           [java.util Base64]))

(defn session-name [service] (str "svc-" (:id service)))

(defn attach-command [config record]
  (let [quote-arg #(str "'" (str/replace % "'" "''") "'")]
    (str "& " (quote-arg (:psmux config)) " -L " (quote-arg (:namespace config))
         " attach -t " (quote-arg (session-name record)))))

(defn- psmux [config & args]
  (into [(:psmux config) "-L" (:namespace config)] args))

(defn shell-command [config command]
  [(:shell config) "-NoLogo" "-NoProfile" "-NonInteractive" "-EncodedCommand"
   (.encodeToString (Base64/getEncoder)
                    (.getBytes (str "$ErrorActionPreference = 'Stop'; " command)
                               StandardCharsets/UTF_16LE))])

(defn- checked! [result]
  (when-not (zero? (:exit result))
    (throw (ex-info (if (:timeout? result) "Command timed out."
                        "Command failed. Check the working directory and command.")
                    {:status 400})))
  result)

(defn running? [config service]
  (let [result (process/run! (psmux config "has-session" "-t" (session-name service))
                             nil (:timeout-ms config))]
    (when (:timeout? result)
      (throw (ex-info "psmux response timed out." {:status 400})))
    (case (:exit result) 0 true 1 false
          (throw (ex-info "Cannot determine psmux status." {:status 400})))))

(def external-notice
  (str "This service is running outside dashboard control. "
       "Stop it externally before starting it here."))

(defn- healthy? [config service]
  (zero? (:exit (process/run! (shell-command config (:health_command service))
                              (:working_dir service) (:timeout-ms config)))))

(defn- ensure-not-external! [config service]
  (when (and (not (str/blank? (:health_command service))) (healthy? config service))
    (throw (ex-info external-notice {:status 409}))))

(defn status [config service]
  (let [session (try (if (running? config service) :active :none)
                     (catch Exception _ :unknown))
        health (if (str/blank? (:health_command service))
                 :not-configured
                 (try (if (healthy? config service) :healthy :unhealthy)
                      (catch Exception _ :unknown)))]
    {:session session :health health}))

(defn out-of-control? [status]
  (and (= :none (:session status)) (= :healthy (:health status))))

(defn verify-start! [config record]
  ;; Detect early exits, not application readiness; health checks still report readiness.
  (Thread/sleep 1000)
  (when-not (running? config record)
    (throw (ex-info "Service exited during startup. Check logs." {:status 400}))))

(defn- start! [config service]
  (when-not (running? config service)
    (ensure-not-external! config service)
    (let [{:keys [file runner]} (logs/prepare! config (:id service))
          encoded (last (shell-command config (:start_command service)))
          command [(:shell config) "-NoLogo" "-NoProfile" "-NonInteractive"
                   "-File" runner "-LogFile" file "-CommandBase64" encoded]]
      (checked! (process/run!
                 (into (psmux config "new-session" "-d" "-s" (session-name service)
                              "-c" (:working_dir service) "--") command)
                 (:working_dir service) (:timeout-ms config)))
      (verify-start! config service))))

(defn- interrupt! [config service]
  (checked! (process/run! (psmux config "send-keys" "-t" (session-name service) "C-c")
                          nil (:timeout-ms config)))
  (let [deadline (+ (System/nanoTime) (* 1000000 (:timeout-ms config)))]
    (loop []
      (let [remaining (quot (- deadline (System/nanoTime)) 1000000)]
        (when (<= remaining 0)
          (throw (ex-info "Timed out waiting for shutdown after interrupt. Restart cancelled."
                          {:status 400})))
        (when (running? (assoc config :timeout-ms remaining) service)
          (Thread/sleep (min 100 remaining))
          (recur))))))

(defn- stop! [config service]
  (if (running? config service)
    (case (:stop_mode service "command")
      "interrupt" (interrupt! config service)
      "command" (do
                  (when (str/blank? (:stop_command service))
                    (throw (ex-info "No stop command configured." {:status 400})))
                  (checked! (process/run! (shell-command config (:stop_command service))
                                          (:working_dir service) (:timeout-ms config)))
                  (when (running? config service)
                    (checked! (process/run! (psmux config "kill-session" "-t" (session-name
                                                                               service))
                                            nil (:timeout-ms config)))))
      (throw (ex-info "Unsupported stop mode." {:status 400})))
    (ensure-not-external! config service)))

(defn control! [config service action]
  ;; Different services can run concurrently; each service keeps its own control lock.
  (locking (jobs/service-lock config (:id service))
    (case action
      "start" (start! config service)
      "stop" (stop! config service)
      "restart" (do (stop! config service) (start! config service))
      (throw (ex-info "Unsupported action." {:status 400})))))


(defn perform-job! [config record action]
  (let [error (try (control! config record action) nil
                   (catch clojure.lang.ExceptionInfo e
                     (if (:status (ex-data e)) (.getMessage e)
                         "Service action failed. Check the server logs."))
                   (catch Exception _ "Service action failed. Check the server logs."))]
    {:error error :status (status config record)}))
