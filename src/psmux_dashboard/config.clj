(ns psmux-dashboard.config
  (:require [clojure.java.io :as io]
            [clojure.string :as str]))

(defn parse-env
  "Parses single-line KEY=value entries. Quotes are literal; no interpolation."
  [text]
  (reduce
   (fn [values [index line]]
     (let [line (str/trim line)
           invalid #(ex-info (str "Invalid .env format at line " (inc index))
                             {:line (inc index)})]
       (if (or (str/blank? line) (str/starts-with? line "#"))
         values
         (if-let [[_ key value] (re-matches #"([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*)" line)]
           (let [value (str/trim value)
                 quote-char (first value)
                 quoted? (contains? #{\" \'} quote-char)]
             (when (and quoted? (or (< (count value) 2) (not= quote-char (last value))))
               (throw (invalid)))
             (assoc values key (if quoted? (subs value 1 (dec (count value))) value)))
           (throw (invalid))))))
   {} (map-indexed vector (str/split-lines (str/replace-first text "\uFEFF" "")))))

(defn read-env [path]
  (let [file (io/file path)]
    (if (.exists file) (parse-env (slurp file :encoding "UTF-8")) {})))

(defn- nonblank [values]
  (into {} (remove (fn [[_ value]] (str/blank? value))) values))

(defn build-config [values]
  (let [values (nonblank values)
        port (parse-long (get values "PORT" "3000"))
        secure (get values "DASHBOARD_SECURE_COOKIE" "false")]
    (when-not (and port (<= 1 port 65535))
      (throw (ex-info "PORT must be an integer between 1 and 65535." {:key "PORT"})))
    (when-not (contains? #{"true" "false"} secure)
      (throw (ex-info "DASHBOARD_SECURE_COOKIE must be true or false."
                      {:key "DASHBOARD_SECURE_COOKIE"})))
    {:host (get values "DASHBOARD_HOST" "127.0.0.1")
     :port port
     :database-url (get values "DATABASE_URL" "jdbc:h2:file:./data/dashboard")
     :admin-user (get values "DASHBOARD_ADMIN_USER")
     :admin-password (get values "DASHBOARD_ADMIN_PASSWORD")
     :psmux (get values "PSMUX_BIN" "psmux")
     :shell (get values "PSMUX_SHELL" "pwsh")
     :namespace (get values "PSMUX_NAMESPACE" "psmux-dashboard")
     :service-log-dir (get values "SERVICE_LOG_DIR" "logs/services")
     :session-key-file (get values "DASHBOARD_SESSION_KEY_FILE" "data/session.key")
     :timeout-ms 10000
     :control-lock (Object.)
     :secure-cookie? (= "true" secure)}))

(defn load-config [path environment]
  (build-config (merge (nonblank (read-env path)) (nonblank environment))))

;; Forced by -main before DB/server initialization; every caller reuses this map.
(defonce settings (delay (load-config ".env" (System/getenv))))
