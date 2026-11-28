(ns psmux-dashboard.logs-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [psmux-dashboard.logs :as logs])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(deftest bounded-log-tail
  (let [directory (.toFile (Files/createTempDirectory "dashboard-logs-"
                                                    (make-array FileAttribute 0)))
        config {:service-log-dir (.getPath directory)}]
    (try
      (is (= "" (logs/tail config 1)))
      (is (thrown? clojure.lang.ExceptionInfo (logs/tail config "../secret")))
      (let [{:keys [file runner]} (logs/prepare! config 1)]
        (is (.isFile (io/file runner)))
        (spit (str file ".1") "older\n")
        (spit file "newer\n")
        (is (= "older\nnewer" (logs/tail config 1)))
        (spit file (str/join "\n" (range 300)))
        (let [lines (str/split-lines (logs/tail config 1))]
          (is (= 200 (count lines)))
          (is (= "100" (first lines)))
          (is (= "299" (last lines))))
        (spit file (str (apply str (repeat 70000 "x")) "\nfinal\n"))
        (is (= "final" (logs/tail config 1))))
      (finally
        (doseq [file (reverse (file-seq directory))] (io/delete-file file))))))
