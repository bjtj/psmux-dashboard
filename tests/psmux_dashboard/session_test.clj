(ns psmux-dashboard.session-test
  (:require [clojure.test :refer [deftest is]]
            [psmux-dashboard.session :as session]
            [psmux-dashboard.stream :as stream]
            [ring.middleware.session.store :as store])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.util UUID]))

(deftest cookie-survives-store-recreation-and-rejects-invalid-sessions
  (let [directory (Files/createTempDirectory "dashboard-session-" (make-array FileAttribute 0))
        path (.resolve directory "session.key")
        data {:user-id 1 :stream-id (str (UUID/randomUUID))
              :stream-expires (+ (System/currentTimeMillis) 60000)}]
    (try
      (let [first-store (session/session-store (session/persistent-key! (.toFile path)))
            cookie (store/write-session first-store nil data)
            restarted (session/session-store (session/persistent-key! (.toFile path)))]
        (is (= data (store/read-session restarted cookie)))
        (is (not= cookie (store/write-session first-store nil data)))
        (is (nil? (store/read-session restarted (str cookie "tampered"))))
        (is (nil? (store/read-session (session/session-store) cookie)))
        (is (= {} (store/read-session restarted (store/delete-session restarted cookie))))
        (is (= {} (store/read-session restarted
                    (store/write-session restarted nil (assoc data :stream-expires 0)))))
        (stream/revoke! data)
        (is (= {} (store/read-session restarted cookie))))
      (Files/write path (byte-array 1) (make-array java.nio.file.OpenOption 0))
      (is (thrown? clojure.lang.ExceptionInfo (session/persistent-key! (.toFile path))))
      (finally
        (Files/deleteIfExists path)
        (Files/deleteIfExists directory)))))
