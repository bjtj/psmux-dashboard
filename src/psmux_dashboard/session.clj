(ns psmux-dashboard.session
  (:require [clojure.java.io :as io]
            [psmux-dashboard.stream :as stream]
            [ring.middleware.session.cookie :refer [cookie-store]]
            [ring.middleware.session.store :as store])
  (:import [java.nio.file Files StandardOpenOption FileAlreadyExistsException]
           [java.security SecureRandom]))

(defn persistent-key! [path]
  (let [file (io/file path)
        key (byte-array 16)]
    (io/make-parents file)
    (.nextBytes (SecureRandom.) key)
    (try
      (Files/write (.toPath file) key
                   (into-array StandardOpenOption [StandardOpenOption/CREATE_NEW
                                                    StandardOpenOption/WRITE]))
      (catch FileAlreadyExistsException _ nil))
    (let [stored (Files/readAllBytes (.toPath file))]
      (when-not (= 16 (alength stored))
        (throw (ex-info "Session key file must contain exactly 16 bytes." {})))
      stored)))

(defn session-store
  ([] (session-store nil))
  ([key]
   (let [delegate (cookie-store (cond-> {} key (assoc :key key)))]
     (reify store/SessionStore
       (read-session [_ value]
         (let [session (store/read-session delegate value)]
           (if (and (:user-id session) (not (stream/valid-session? session))) {} session)))
       (write-session [_ value data] (store/write-session delegate value data))
       (delete-session [_ value] (store/delete-session delegate value))))))
