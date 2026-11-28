(ns psmux-dashboard.config-test
  (:require [clojure.test :refer [deftest is]]
            [psmux-dashboard.config :as config]
            [psmux-dashboard.core :as core])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(deftest dotenv-parsing
  (is (= {"PORT" "" "PATH" "C:\\Apps\\service" "PASSWORD" "a#b=c$literal" "NAME" "two words"}
         (config/parse-env (str "\uFEFF# comment\r\n\r\nPORT=\r\nPATH=C:\\Apps\\service\r\n"
                                "PASSWORD='a#b=c$literal'\nNAME=\"two words\"\n"))))
  (is (= "last" (get (config/parse-env "NAME=first\nNAME=last") "NAME")))
  (doseq [text ["missing-equals" "BAD-NAME=value" "PASSWORD='not-closed"]]
    (is (thrown? clojure.lang.ExceptionInfo (config/parse-env text)))))

(deftest defaults-and-validation
  (let [settings (config/build-config {"PORT" "" "DATABASE_URL" " "})]
    (is (= 3000 (:port settings)))
    (is (= "jdbc:h2:file:./data/dashboard" (:database-url settings)))
    (is (nil? (:admin-user settings)))
    (is (false? (:secure-cookie? settings))))
  (doseq [port ["0" "65536" "abc"]]
    (is (thrown? clojure.lang.ExceptionInfo (config/build-config {"PORT" port}))))
  (is (thrown? clojure.lang.ExceptionInfo (config/build-config {"DASHBOARD_SECURE_COOKIE" "yes"}))))

(deftest load-file-and-environment-precedence
  (let [file (.toFile (Files/createTempFile "dashboard-config-" ".env" (make-array FileAttribute
                                                                                   0)))]
    (try
      (spit file
            (str "PORT=4100\nPSMUX_BIN=custom-psmux\n"
                 "DASHBOARD_ADMIN_USER=admin\nDASHBOARD_SECURE_COOKIE=true")
            :encoding "UTF-8")
      (let [settings (config/load-config file {"PORT" "4200" "PSMUX_BIN" ""})]
        (is (= 4200 (:port settings)))
        (is (= "custom-psmux" (:psmux settings)))
        (is (= "admin" (:admin-user settings)))
        (is (true? (:secure-cookie? settings))))
      (finally (Files/deleteIfExists (.toPath file))))
    (is (= 3000 (:port (config/load-config file {}))))))

(deftest configuration-is-loaded-once
  (let [reads (atom 0)
        cached (delay (config/load-config ".env" {}))]
    (with-redefs [config/read-env (fn [_] (swap! reads inc) {"PORT" "4500"})
                  config/settings cached]
      (let [first-config (core/config)]
        (is (= 4500 (:port first-config)))
        (is (identical? first-config (core/config)))
        (is (= 1 @reads))))))
