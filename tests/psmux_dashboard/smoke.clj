(ns psmux-dashboard.smoke
  (str "Opt-in integration check; controls only a unique, disposable " "psmux namespace.")
  (:require [psmux-dashboard.core :as core]
            [psmux-dashboard.process :as process]
            [psmux-dashboard.service :as service])
  (:import [java.util UUID]))

(defn -main [& _]
  (let [config (assoc (core/config) :namespace (str "dashboard-test-" (UUID/randomUUID)))
        record {:id 1 :working_dir (System/getProperty "user.dir")
                :start_command "while ($true) { Start-Sleep -Seconds 1 }"
                :stop_command "exit 0" :health_command nil}]
    (try
      (service/control! config record "start")
      (assert (= :healthy (service/status config (assoc record :health_command "exit 0")))
              "Started service must be healthy")
      (service/control! config record "restart")
      (assert (= :healthy (service/status config (assoc record :health_command "exit 0")))
              "Restarted service must be healthy")
      (service/control! config record "stop")
      (assert (= :unmanaged (service/status config record)) "Stopped service must be absent")
      (let [interrupt-record (assoc record :stop_mode "interrupt" :stop_command nil :health_command
                                    nil)]
        (service/control! config interrupt-record "start")
        (assert (= :running (service/status config interrupt-record))
                "Missing health check must be explicit")
        ;; Allow the shell to install its Ctrl+C handler after detached startup.
        (Thread/sleep 1000)
        (service/control! config interrupt-record "stop")
        (assert (= :unmanaged (service/status config interrupt-record))
                "Ctrl+C must stop the session"))
      (assert (:timeout? (process/run! (service/shell-command config "Start-Sleep -Seconds 30") nil
                                       200))
              "Long commands must time out")
      (println (str "psmux integration passed: start, health, restart, stop, "
                    "interrupt, optional health, timeout"))
      (finally
        (process/run! [(:psmux config) "-L" (:namespace config) "kill-server"] nil 10000)))))
