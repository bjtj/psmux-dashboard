(ns psmux-dashboard.logs
  (:require [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.io RandomAccessFile FileNotFoundException]
           [java.nio.charset StandardCharsets]))

(defn log-file [config id]
  (when-not (and (integer? id) (pos? id))
    (throw (ex-info "Invalid service identifier." {:status 400})))
  (.getAbsoluteFile (io/file (or (:service-log-dir config) "logs/services")
                            (str "svc-" id) "current.log")))

(defn prepare! [config id]
  (let [file (log-file config id)
        runner (io/file (.getParentFile file) "runner.ps1")]
    (io/make-parents file)
    (with-open [source (io/input-stream (io/resource "service-runner.ps1"))]
      (io/copy source runner))
    {:file (.getPath file) :runner (.getAbsolutePath runner)}))

(defn- read-tail [file limit]
  (try
    (with-open [input (RandomAccessFile. file "r")]
      (let [length (.length input)
            size (int (min limit length))
            bytes (byte-array size)]
        (.seek input (- length size))
        (.readFully input bytes)
        {:text (String. bytes StandardCharsets/UTF_8) :size size :partial? (> length size)}))
    (catch FileNotFoundException _ {:text "" :size 0 :partial? false})))

(defn tail [config id]
  ;; Read newest files first with a shared 64 KiB budget, then restore chronological order.
  (let [file (log-file config id)
        chunks (loop [files (cons file (map #(io/file (str file "." %)) (range 1 4)))
                      remaining 65536
                      result ()]
                 (if (or (empty? files) (zero? remaining))
                   result
                   (let [chunk (read-tail (first files) remaining)]
                     (recur (rest files) (- remaining (:size chunk)) (conj result chunk)))))
        text (apply str (map :text chunks))
        lines (str/split-lines text)
        lines (if (some :partial? chunks) (rest lines) lines)]
    (str/join "\n" (take-last 200 lines))))
