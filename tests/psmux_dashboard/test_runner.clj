(ns psmux-dashboard.test-runner
  (:require [clojure.test :as test]
            [psmux-dashboard.app-test]
            [psmux-dashboard.config-test]
            [psmux-dashboard.logs-test]
            [psmux-dashboard.jobs-test]
            [psmux-dashboard.stream-test]
            [psmux-dashboard.session-test]))

(defn -main [& _]
  (let [result (test/run-tests 'psmux-dashboard.app-test 'psmux-dashboard.config-test
                               'psmux-dashboard.logs-test 'psmux-dashboard.jobs-test
                               'psmux-dashboard.stream-test 'psmux-dashboard.session-test)]
    (shutdown-agents)
    (System/exit (if (zero? (+ (:fail result) (:error result))) 0 1))))
