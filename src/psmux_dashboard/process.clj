(ns psmux-dashboard.process
  (:refer-clojure :exclude [run!])
  (:require [clojure.java.io :as io])
  (:import [java.lang ProcessHandle]
           [java.util.concurrent TimeUnit]))

(defn run!
  "Runs argv without shell interpolation; discards output to avoid pipe deadlocks."
  [argv directory timeout-ms]
  (let [builder (ProcessBuilder. ^java.util.List (mapv str argv))
        _ (when directory (.directory builder (io/file directory)))
        _ (.redirectOutput builder java.lang.ProcessBuilder$Redirect/DISCARD)
        _ (.redirectError builder java.lang.ProcessBuilder$Redirect/DISCARD)
        process (.start builder)]
    (.close (.getOutputStream process))
    (if (.waitFor process timeout-ms TimeUnit/MILLISECONDS)
      {:exit (.exitValue process)}
      (do
        (with-open [children (.descendants (.toHandle process))]
          (doseq [child (iterator-seq (.iterator children))]
            (.destroyForcibly ^ProcessHandle child)))
        (.destroyForcibly process)
        (.waitFor process 1000 TimeUnit/MILLISECONDS)
        {:exit -1 :timeout? true}))))
