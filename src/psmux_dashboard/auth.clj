(ns psmux-dashboard.auth
  (:refer-clojure :exclude [derive])
  (:require [clojure.string :as str])
  (:import [java.security MessageDigest SecureRandom]
           [java.util Base64]
           [javax.crypto SecretKeyFactory]
           [javax.crypto.spec PBEKeySpec]))

(def iterations 600000)

(defn- derive [password salt rounds]
  (let [spec (PBEKeySpec. (.toCharArray ^String password) salt rounds 256)]
    (try
      (.getEncoded (.generateSecret (SecretKeyFactory/getInstance "PBKDF2WithHmacSHA256") spec))
      (finally (.clearPassword spec)))))

(defn hash-password [password]
  (let [salt (byte-array 16)
        encoder (Base64/getEncoder)]
    (.nextBytes (SecureRandom.) salt)
    (str "pbkdf2$" iterations "$" (.encodeToString encoder salt) "$"
         (.encodeToString encoder (derive password salt iterations)))))

(defn valid-password? [password encoded]
  (try
    (let [[algorithm rounds salt expected] (str/split encoded #"\$")
          decoder (Base64/getDecoder)]
      (and (= algorithm "pbkdf2")
           (MessageDigest/isEqual (.decode decoder ^String expected)
                                  (derive password (.decode decoder ^String salt)
                                          (Integer/parseInt rounds)))))
    (catch Exception _ false)))

(defn validate-account! [username password role]
  (when-not (and (string? username) (re-matches #"[A-Za-z0-9_.-]{3,64}" username)
                 (string? password) (<= 5 (count password) 256)
                 (contains? #{"admin" "user"} role))
    (throw (ex-info "Username: 3-64 letters, digits or _.-; password: 5-256 characters."
                    {:status 400}))))
