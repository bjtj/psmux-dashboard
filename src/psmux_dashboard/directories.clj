(ns psmux-dashboard.directories
  (:require [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.io File IOException]
           [java.nio.file Files]))

(defn browse [path]
  (try
    (let [roots (mapv #(.getAbsolutePath ^File %) (File/listRoots))]
      (if (str/blank? path)
        {:roots roots}
        (let [file (.getCanonicalFile (io/file path))]
          (when-not (and (.isAbsolute (io/file path)) (.isDirectory file))
            (throw (ex-info "Select an existing absolute folder path." {:status 400})))
          (with-open [stream (Files/newDirectoryStream (.toPath file))]
            (let [children (->> (iterator-seq (.iterator stream))
                                (filter #(.isDirectory (.toFile ^java.nio.file.Path %)))
                                (take 501)
                                (mapv #(str %)))]
              {:roots roots :path (.getPath file) :parent (.getParent file)
               :children (sort-by str/lower-case (take 500 children))
               :truncated? (> (count children) 500)})))))
    (catch IOException _ (throw (ex-info "Cannot read the folder. Check the path and permissions."
                                         {:status 400})))
    (catch SecurityException _ (throw (ex-info "Folder access denied." {:status 403})))))
