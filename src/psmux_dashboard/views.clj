(ns psmux-dashboard.views
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [hiccup2.core :as h]
            [psmux-dashboard.service :as service]
            [psmux-dashboard.jobs :as jobs]
            [ring.middleware.anti-forgery :refer [*anti-forgery-token*]]))

(defn html [content] (str (h/html content)))

(defn csrf [] [:input {:type "hidden" :name "__anti-forgery-token" :value *anti-forgery-token*}])

(defn admin? [user] (= "admin" (:role user)))

(defn- asset-url [path]
  (if-let [resource (io/resource (str "public/" path))]
    (str "/" path "?v=" (.getLastModified (.openConnection resource)))
    (str "/" path)))

(defn icon [name]
  [:svg {:class "inline-block size-4 shrink-0 align-middle"
         :width 16 :height 16 :viewBox "0 0 24 24"
         :fill "none" :stroke "currentColor" :stroke-width 2
         :stroke-linecap "round" :stroke-linejoin "round"
         :aria-hidden true :focusable "false"}
   [:use {:href (str (asset-url "vendor/lucide/icons.svg") "#" name)}]])

(defn field
  ([label name type] (field label name type {}))
  ([label name type options]
   [:div {:class "fieldset py-0"}
    [:label {:class "fieldset-label" :for (or (:id options) name)} label]
    [:input (merge {:id name :name name :type type :required true :class "input w-full"
                    :maxlength (if (= type "password") 256 8192)} options)]]))

(defn notice [message error?]
  [:div {:class (if error? "alert alert-error alert-soft" "alert alert-info alert-soft")
         :role (if error? "alert" "status")}
   (icon (if error? "triangle-exclamation-point" "info")) [:span message]])

(defn message-slot [message error?]
  [:div {:class "message-slot" :data-request-error true}
   (when message (notice message error?))])

(defn page-notice [message]
  (when message
    [:div {:class "toast toast-end z-40 max-w-full"} (notice message false)]))

(defn radio-group [label name id selected options]
  [:fieldset {:id id :class "fieldset flex flex-wrap gap-x-5 gap-y-2 py-0"}
   [:legend {:class "fieldset-legend"} label]
   (for [[value caption] options]
     [:label {:class "label cursor-pointer justify-start gap-3"}
      [:input {:id (str id "-" value) :type "radio" :name name :value value
               :class "radio radio-primary" :required true :checked (= value selected)}]
      [:span caption]])])

(defn stop-mode-fields [prefix record]
  (let [command? (= "command" (:stop_mode record))]
    [:div {:class "grid gap-3"}
     (radio-group "Stop mode" "stop_mode" (str prefix "stop-mode")
                  (if command? "command" "interrupt")
                  [["interrupt" "Interrupt (Ctrl+C)"] ["command" "Run stop command"]])
     (field "Stop command" "stop_command" "text"
            {:id (str prefix "stop-command") :value (:stop_command record)
             :disabled (not command?) :required command?})]))

(defn field-with-action [label name type options action]
  [:div {:class "field-with-action"}
   (field label name type options)
   action])

(defn directory-field [prefix record]
  (let [id (str prefix "working-dir")]
    (field-with-action "Working directory (absolute path)" "working_dir" "text"
                       {:id id :value (:working_dir record) :maxlength 2048}
     [:button {:type "button" :class "btn btn-outline"
               :hx-get "/directories" :hx-include (str "#" id)
               :hx-target "#directory-content" :hx-swap "innerHTML"
               :data-directory-target id
               :_ "on click call #directory-picker.showModal()"}
      (icon "folder-open") "Browse folders"])))

(defn- dialog-header [id title actions]
  [:div {:class "mb-3 flex items-center justify-between gap-4"}
   [:h2 {:id (str id "-title") :class "text-lg font-bold"} title]
   [:div {:class "flex shrink-0 items-center gap-2"}
    actions
    [:button {:type "button" :class "btn btn-ghost btn-sm" :aria-label (str title " close")
              :_ (str "on click call #" id ".close()")} (icon "x") "Close"]]])

(defn- dialog-frame [id title content drawer?]
  [:dialog {:id id :class (if drawer? "modal side-drawer" "modal modal-middle")
            :aria-labelledby (str id "-title")}
   [:div {:class (if drawer? "modal-box" "modal-box w-11/12 max-w-2xl")}
    (dialog-header id title nil)
    (if drawer? [:div {:class "side-drawer-content"} content] content)]
   [:form {:method "dialog" :class "modal-backdrop"}
    [:button {:aria-label (str title " backdrop close")} "Close"]]])

(defn modal [id title content]
  (dialog-frame id title content false))

(defn side-drawer [id title content]
  (dialog-frame id title content true))

(defn appearance-dialog []
  (modal "appearance" "Appearance"
         [:form#appearance-form
          [:fieldset {:class "mx-auto grid w-full max-w-md grid-cols-3 gap-3 py-2"}
           [:legend {:class "sr-only"} "Theme"]
           (for [[mode label glyph] [["light" "Light" "sun"]
                                     ["dark" "Dark" "moon"]
                                     ["system" "System" "monitor"]]]
             [:label {:class "card min-w-0 items-center gap-3 p-3 sm:p-5"}
              [:input {:type "radio" :name "appearance" :value mode :data-appearance true
                       :class "radio radio-sm radio-primary" :checked (= mode "light")}]
              [:span {:class "[&_svg]:size-8"} (icon glyph)]
              [:span {:class "text-sm font-medium"} label]])]
          [:div {:class "modal-action"}
           [:button {:type "button" :class "btn btn-ghost"
                     :_ "on click call #appearance.close()"} "Cancel"]
           [:button {:type "submit" :class "btn btn-primary"} "Apply"]]]))

(defn account-popover [user]
  [:nav {:aria-label "Account"}
   [:button#account-button {:type "button" :class "btn btn-ghost btn-sm"
                            :popovertarget "account-menu" :aria-controls "account-menu"}
    (icon "users") "Account"]
   [:div#account-menu {:popover "auto"
                       :class "rounded-box border border-base-300 bg-base-100 p-2 shadow-lg"}
    [:div {:class "flex flex-col items-start gap-2 border-b border-base-300 px-3 py-2"}
     [:span {:class "max-w-full break-all text-sm font-semibold"} (:username user)]
     [:span {:class "badge badge-ghost badge-sm"}
      (if (admin? user) "Administrator" "User")]]
    [:div {:class "grid gap-1 pt-2"}
     (when (admin? user)
       [:a {:href "/users" :class "btn btn-ghost btn-sm justify-start"}
        (icon "users") "Accounts"])
     [:form {:method "post" :action "/logout"}
      (csrf)
      [:button {:type "submit" :class "btn btn-ghost btn-sm w-full justify-start"}
       (icon "log-out") "Log out"]]]]])

(defn layout [user title content]
  (str "<!DOCTYPE html>"
       (html
        [:html {:lang "en" :data-theme "emerald"}
         [:head [:meta {:charset "utf-8"}]
          [:meta {:name "viewport" :content "width=device-width, initial-scale=1"}]
          [:title (str title " · psmux dashboard")]
          [:script {:src (asset-url "theme.js")}]
          [:link {:rel "stylesheet" :href (asset-url "app.css")}]
          [:script {:src "/vendor/htmx.min.js" :defer true}]
          [:script {:src "/vendor/hyperscript.min.js" :defer true}]
          [:script {:src (asset-url "ansi.js") :defer true}]
          [:script {:src (asset-url "app.js") :defer true}]
          [:script {:src (asset-url "service-stream.js") :defer true}]]
         [:body {:class "min-h-screen bg-base-200"}
          [:header {:class "border-b border-base-300 bg-base-100"}
           [:div {:class "navbar mx-auto max-w-7xl flex-wrap gap-2 px-4 sm:px-8"}
            [:a {:href "/" :class "flex flex-1 items-center gap-3 py-2 text-xl font-bold"}
             [:span {:class "badge badge-primary badge-lg font-mono"} "p/"] "psmux"]
            [:div {:class "flex flex-wrap items-center gap-2"}
             [:button#appearance-button
              {:type "button" :class "btn btn-ghost btn-sm btn-square"
               :aria-label "Appearance: Light" :title "Appearance: Light"
               :aria-haspopup "dialog" :aria-controls "appearance"}
              (icon "sun")]
             (when user (account-popover user))]]]
          [:main {:class "mx-auto max-w-7xl px-4 py-6 sm:px-8"} content]
          (appearance-dialog)
          (when (admin? user)
            (modal "confirm-action" "Confirm service action"
                   [:div [:p#confirm-message {:class "leading-relaxed"} "Run this service action?"]
                    [:div {:class "modal-action"}
                     [:button {:type "button" :class "btn btn-ghost" :autofocus true
                               :_ "on click call #confirm-action.close()"} (icon "x") "Cancel"]
                     [:button#confirm-submit {:type "button" :class "btn btn-primary"}
                      (icon "play") [:span#confirm-submit-label "Confirm"]]]]))]])))

(defn installation-footer []
  [:footer {:class "py-2 text-center text-sm"}
   [:a {:href "https://github.com/psmux/psmux#installation"
        :target "_blank" :rel "noopener noreferrer"
        :class "link link-hover inline-flex items-center gap-2"}
    "Install psmux" (icon "square-arrow-out-up-right")]])

(defn login [error]
  (layout nil "Log in"
          [:div
           [:section {:class
                     "card mx-auto my-4 max-w-md border border-base-300 bg-base-100 shadow-sm"}
            [:div {:class "card-body gap-3 p-6"}
             [:h1 {:class "card-title text-2xl"} "Log in"]
             (message-slot error true)
             [:form {:method "post" :action "/login" :class "grid gap-3"}
              (csrf) (field "Username" "username" "text" {:autocomplete "username"})
              (field "Password" "password" "password" {:autocomplete "current-password"})
              [:button {:class "btn btn-primary w-full"} (icon "log-in") "Log in"]]]]
           (installation-footer)]))

(def states
  {:loading ["Checking health" "status status-neutral" "Checking health status."]
   :healthy ["Healthy" "status status-success" "Health check passed."]
   :unhealthy ["Unhealthy" "status status-warning" "Health check failed."]
   :not-configured ["Not configured" "status status-neutral" "No health check configured."]
   :unknown ["Health unknown" "status status-neutral" "Unable to run the health check."]})

(defn status-badge [record]
  (let [[label dot description] (get states (get-in record [:status :health]) (:unknown states))]
    [:span {:class (case (get-in record [:status :health])
                     :healthy "badge badge-success badge-soft health-badge"
                     :unhealthy "badge badge-warning badge-soft health-badge"
                     "badge badge-ghost health-badge")
            :title description
            :data-health-result (when (and (not (str/blank? (:health_command record)))
                                           (#{:healthy :unhealthy}
                                            (get-in record [:status :health])))
                                  (name (get-in record [:status :health])))}
     [:span {:class dot :aria-hidden true}]
     label
     (when (and (not= :loading (get-in record [:status :health]))
                (not (str/blank? (:health_command record))))
       (list [:span {:aria-hidden true} "·"]
             [:span {:data-status-age true :class "tabular-nums" :aria-live "off"
                     :title "Seconds since the last health check result was displayed"} "0s"]))]))

(defn service-stats [services]
  [:div {:id "service-stats"
         :class (str "stats stats-vertical w-full border border-base-300 bg-base-100 "
                     "shadow-sm sm:stats-horizontal")}
    (for [[label value] [["Services" (count services)]
                         ["Active sessions" (count (filter #(= :active
                                                             (get-in % [:status :session]))
                                                          services))]
                         ["Needs attention"
                          (count (filter #(or (= :unknown (get-in % [:status :session]))
                                              (#{:unhealthy :unknown}
                                               (get-in % [:status :health]))
                                              (service/out-of-control? (:status %)))
                                         services))]]]
      [:div {:class "stat px-5 py-3"}
       (when (= label "Services")
         [:div {:class "stat-figure"}
          [:button {:type "button" :class "btn btn-ghost btn-sm btn-square"
                    :aria-label "Service URLs" :title "Service URLs"
                    :aria-haspopup "dialog" :aria-controls "service-urls"
                    :_ "on click call openSideDrawer(#service-urls)"}
           (icon "square-arrow-out-up-right")]])
       [:div {:class "stat-title"} label]
       [:div {:class "stat-value text-3xl tabular-nums"}
        (if (and (not= label "Services")
                 (some #(= :loading (get-in % [:status :session])) services))
          "…" value)]])])

(defn session-badge [record]
  (let [busy? (jobs/busy? (:job record))]
    [:span {:id (str "service-session-" (:id record))
            :data-job-version (get-in record [:job :version] 0)
            :class (str "session-badge "
                        (cond
                          busy? "inline-flex h-8 shrink-0 items-center justify-center gap-1 text-xs"
                          (service/out-of-control? (:status record)) "badge badge-warning badge-soft"
                          (= :none (get-in record [:status :session])) "badge badge-ghost"
                          (= :active (get-in record [:status :session]))
                          "badge badge-success badge-soft"
                          :else "badge badge-info badge-soft"))
            :role "status"}
     (if busy?
       (list [:span {:class "loading loading-spinner loading-xs" :aria-hidden true}]
             ({"start" "Starting…" "stop" "Stopping…" "restart" "Restarting…"}
              (get-in record [:job :action])))
       (if (service/out-of-control? (:status record))
         "Out of control"
         (case (get-in record [:status :session])
           :active "Session active"
           :none "No session"
           "Session unknown")))]))

(defn service-status-labels [record]
  (let [loading? (and (not (jobs/busy? (:job record)))
                      (= :loading (get-in record [:status :session])))]
    [:div {:id (str "service-status-" (:id record))
           :data-job-version (get-in record [:job :version] 0)
           :class "service-status-labels" :aria-busy loading?}
     (if loading?
       [:span {:class "flex h-8 items-center justify-center" :role "status"
               :aria-label "Checking service status"}
        [:span {:class "loading loading-spinner loading-sm" :aria-hidden true}]]
       (list (session-badge record) (status-badge record)))]))

(defn service-notice [record]
  [:div {:id (str "service-notice-" (:id record))
         :data-job-version (get-in record [:job :version] 0)
         :class "service-message"}
   (when (service/out-of-control? (:status record)) (notice service/external-notice true))])

(defn- control-disabled-reason [record action]
  (let [status (:status record)]
    (cond
      (jobs/busy? (:job record)) "A service action is in progress."
      (= :loading (:session status)) "Checking service status."
      (service/out-of-control? status) service/external-notice
      (not (#{:active :none} (:session status))) "Unable to determine session status."
      (and (= :active (:session status)) (= "start" action)) "Session is already active."
      (and (= :none (:session status)) (= "stop" action)) "No session to stop.")))

(defn service-control-feedback [record]
  [:div {:id (str "service-control-feedback-" (:id record))
         :data-job-version (get-in record [:job :version] 0)
         :class "service-control-feedback"}
   (when-let [error (get-in record [:job :error])]
     [:div {:class "alert alert-error alert-soft w-full"
            :role "alert"
            :data-control-failure (str (:id record) ":"
                                       (or (get-in record [:job :request-id])
                                           (get-in record [:job :version] 0)))}
      (icon "triangle-exclamation-point")
      [:span {:class "min-w-0"}
       (str (case (get-in record [:job :action])
              "start" "Last start failed"
              "stop" "Last stop failed"
              "restart" "Last restart failed"
              "Last action failed") ": " error)]
      [:button {:type "button" :class "btn btn-ghost btn-xs btn-square ml-auto shrink-0"
                :data-dismiss-control-failure true :aria-label "Dismiss action error"
                :title "Dismiss action error"}
       (icon "x")]])
   [:p {:class "alert alert-error alert-soft hidden w-full text-sm"
        :data-control-error true :role "alert"}]])

(defn service-controls [record]
  [:div {:id (str "service-controls-" (:id record))
                 :data-service-control (:id record)
                 :data-job-version (get-in record [:job :version] 0)
                 :class "card-actions justify-end border-t border-base-300 pt-2"}
   [:div {:class "control-feedback" :aria-hidden true}]
   (for [[action caption] [["start" "Start"] ["stop" "Stop"] ["restart" "Restart"]]
         :let [reason (control-disabled-reason record action)]]
     [:form {:method "post" :action (str "/services/" (:id record) "/" action)
             :hx-post (str "/services/" (:id record) "/" action)
             :hx-target (str "#service-controls-" (:id record)) :hx-swap "outerHTML"
             :hx-sync "closest [data-service-control]:drop"
             :data-control-label caption
             :data-confirm (when (not= action "start")
                             (str caption " service " (:name record) "?"))}
      (csrf)
      [:button {:class (if (= action "start") "btn btn-primary btn-sm" "btn btn-outline btn-sm")
                :disabled (boolean reason)
                :title reason}
       (icon ({"start" "play" "stop" "square" "restart" "rotate-cw"} action)) caption]])])

(defn- out-of-band [[tag attributes & children]]
  (into [tag (assoc attributes :hx-swap-oob "outerHTML")] children))

(defn control-update [record]
  (seq (cond-> [(service-controls record) (out-of-band (service-control-feedback record))]
         (jobs/busy? (:job record))
         (conj (out-of-band (session-badge record)))
         (not (jobs/busy? (:job record)))
         (conj (out-of-band (service-status-labels record))
               (out-of-band (service-notice record))))))

(defn service-status-updates [user services]
  (concat [(out-of-band (service-stats services))]
          (mapcat (fn [record]
                    (cond-> [(out-of-band (service-status-labels record))
                             (out-of-band (service-notice record))]
                      (admin? user) (conj (out-of-band (service-controls record))
                                          (out-of-band (service-control-feedback record)))))
                  services)))

(defn service-urls-drawer [services]
  (side-drawer "service-urls" "Service URLs"
    (let [linked-services (remove #(str/blank? (:service_url %)) services)]
      (if (seq linked-services)
        [:ul {:class "divide-y divide-base-300"}
         (for [record linked-services]
           [:li
            [:a {:href (:service_url record) :target "_blank" :rel "noopener noreferrer"
                 :class (str "flex min-w-0 items-center gap-3 rounded-box p-3 "
                             "hover:bg-base-200 focus-visible:outline-2")}
             [:span {:class "min-w-0 flex-1 space-y-1"}
              [:span {:class "block break-all font-semibold"} (:name record)]
              [:span {:class "block break-all text-sm"} (:service_url record)]]
             (icon "square-arrow-out-up-right")]])]
        [:p {:class "py-3 text-sm"} "No service URLs configured."]))))

(defn service-list [user services]
  [:section#service-list {:hx-get "/services" :hx-trigger "serviceUpdated from:body"
                          :hx-swap "outerHTML" :hx-sync
                          "this:replace"
                          :class "space-y-4"}
   [:p#service-stream-status {:class "hidden text-sm" :role "status" :aria-live "polite"}]
   (service-stats services)
   (service-urls-drawer services)
   (if (empty? services)
     [:div {:class "card border border-dashed border-base-300 bg-base-100"}
      [:div {:class "card-body items-center py-8 text-center"}
       [:h2 {:class "card-title"} (icon "server") "No services yet"]]]
     [:div {:class "grid items-start gap-5 lg:grid-cols-2"}
      (for [record services]
        [:article {:class "card min-w-0 border border-base-300 bg-base-100 shadow-sm"
                   :data-service-card (:id record)}
         [:div {:class "card-body gap-3 p-5"}
          (service-notice record)
          (when (admin? user) (service-control-feedback record))
          [:div {:class "flex flex-col items-stretch gap-3 sm:flex-row"}
           [:div {:class "flex min-w-0 flex-1 items-center gap-2"}
            (when-not (str/blank? (:service_url record))
              [:a {:href (:service_url record) :target "_blank" :rel "noopener noreferrer"
                   :class "btn btn-ghost btn-sm btn-square shrink-0" :title (:service_url record)
                   :aria-label (str "Open " (:name record) " (opens in a new tab)")}
               (icon "globe")])
            [:h2 {:class "card-title min-w-0 break-all"} (:name record)]]
           [:div {:class "ml-auto flex max-w-full flex-wrap items-center justify-end gap-2"}
            (service-status-labels record)
            (when (admin? user)
              [:button {:type "button" :class "btn btn-ghost btn-sm btn-square"
                        :aria-label "Edit service" :title "Edit service"
                        :hx-get (str "/services/" (:id record) "/settings/edit")
                        :hx-target "#edit-service-content" :hx-swap "innerHTML"
                        :hx-sync "#edit-service:replace"
                        :data-edit-service true}
               (icon "settings")])]]
          [:p {:class "break-all font-mono text-xs"} (:working_dir record)]
          [:div {:class "flex items-center gap-2"}
           [:span {:class "shrink-0 text-xs"}
            "psmux session: "
            [:code {:class "font-mono"} (service/session-name record)]]
           (when (admin? user)
             [:button {:type "button" :class "btn btn-ghost btn-sm btn-square shrink-0"
                       :data-service-attach (:attach-command record)
                       :data-service-name (:name record)
                       :aria-label "Attach command" :title "Attach command"
                       :aria-haspopup "dialog" :aria-controls "service-attach"}
              (icon "code")])]
          (when (admin? user)
            [:button {:type "button" :class "btn btn-ghost btn-sm self-start"
                      :data-service-logs (str "/services/" (:id record) "/logs/content")
                      :data-service-name (:name record)}
             (icon "terminal") "Logs"])
          (when (admin? user) (service-controls record))]])])])

(defn directory-browser [{:keys [roots path parent children truncated? error]}]
  (let [link (fn [label directory classes]
               [:button {:type "button" :class classes
                         :hx-get (str "/directories?path=" (java.net.URLEncoder/encode directory
                                                                                       "UTF-8"))
                         :hx-target "#directory-content" :hx-swap "innerHTML"}
                (icon (cond (= label "Drives") "hard-drive"
                            (= label "Up one level") "arrow-up"
                            :else "folder")) label])]
    [:div {:class "space-y-4"}
     [:div {:class "flex flex-wrap gap-2"} (link "Drives" "" "btn btn-outline btn-sm")
      (for [root roots] (link root root "btn btn-outline btn-sm"))]
     (message-slot error true)
     (when path
       [:div {:class "space-y-4"}
        [:p {:class "rounded-box bg-base-200 p-3 break-all font-mono text-xs"} path]
        [:div {:class "flex flex-wrap gap-2"} (when parent (link "Up one level" parent
                                                                 "btn btn-outline btn-sm"))
         [:button {:type "button" :class "btn btn-primary btn-sm" :data-directory-path path}
          (icon "folder-open") "Select this folder"]]
        [:ul {:class (str "menu w-full max-h-72 flex-nowrap overflow-y-auto rounded-box "
                          "border border-base-300 bg-base-100")}
         (for [child children] [:li (link child child "break-all whitespace-normal text-left")])]
        (when (empty? children) [:p {:class "text-sm"} "No subfolders."])
        (when truncated? (notice "Showing up to 500 folders."
                                 false))])]))

(defn clearable-field [label name type options]
  (field-with-action label name type options
                     [:button {:type "button" :class "btn btn-ghost"
                               :data-clear-field (:id options)} (icon "x") "Clear"]))

(defn service-fields [prefix record]
  [:div {:class "grid gap-3"}
   (field "Service name" "name" "text"
          {:id (str prefix "name") :value (:name record) :maxlength 100})
   (clearable-field "Service URL (optional)" "service_url" "url"
                    {:id (str prefix "service-url") :value (:service_url record)
                     :required false :maxlength 2048 :placeholder "https://service.example.com"})
   (directory-field prefix record)
   (field "Start command" "start_command" "text"
          {:id (str prefix "start-command") :value (:start_command record)})
   (stop-mode-fields prefix record)
   (clearable-field "Health check command (optional, exit 0 on success)" "health_command" "text"
                    {:id (str prefix "health-command") :value (:health_command record)
                     :required false})])

(defn service-form []
  [:form {:method "post" :action "/services" :class "grid gap-3"}
   (csrf)
   (service-fields "" {})
   [:div {:class "modal-action mt-2"}
    [:button {:class "btn btn-primary"} (icon "plus") "Add service"]]])

(defn edit-service-form [record error]
  [:div
   [:form {:method "post" :action (str "/services/" (:id record) "/settings/edit")
           :hx-post (str "/services/" (:id record) "/settings/edit")
           :hx-target "#edit-service-content" :hx-disabled-elt "find button[type=submit]"
           :class "grid gap-2"}
    (csrf)
    (service-fields "edit-" record)
    (message-slot error true)
    [:div {:class "modal-action"}
     [:button {:type "button" :class "btn btn-ghost"
               :_ "on click call #edit-service.close()"} "Cancel"]
     [:button {:type "submit" :class "btn btn-primary"} "Apply changes"]]]])

(defn logs-dialog []
  [:dialog#service-logs {:class "logs-panel border-t border-base-300 bg-base-100 p-4 shadow-xl"
                        :aria-labelledby "service-logs-title"}
   [:div#logs-resize {:role "separator" :tabindex 0 :aria-orientation "horizontal"
                      :aria-label "Resize log panel" :aria-controls "service-logs"}]
   (dialog-header "service-logs" "Service logs"
     [:button#logs-fullscreen {:type "button" :class "btn btn-ghost btn-sm"
                              :aria-pressed false :aria-controls "service-logs"}
      [:span {:data-logs-expand true} (icon "maximize")]
      [:span {:data-logs-restore true :hidden true} (icon "minimize")]
      [:span#logs-fullscreen-label "Full screen"]])
   [:div {:class "logs-content"}
    [:p#logs-service-name {:class "font-semibold break-all"}]
    [:div {:class "flex h-8 items-center gap-3 text-sm"}
     [:label {:class "label shrink-0 cursor-pointer gap-2"}
      [:input#logs-follow {:type "checkbox" :class "checkbox checkbox-sm" :checked true}]
      "Auto-scroll"]
     [:p#logs-status {:class "max-h-8 min-w-0 flex-1 overflow-auto text-sm empty:hidden"
                     :role "status" :aria-live "polite"}]]
    [:pre#logs-output {:class (str "min-h-0 overflow-auto rounded-box bg-base-200 p-3 "
                                  "whitespace-pre-wrap break-all font-mono text-xs")
                      :tabindex 0 :aria-label "Service log output" :aria-live "off"}]]
   [:p {:class "mt-2 text-right text-xs"} "Maximum lines: 200"]])

(defn attach-drawer []
  (side-drawer "service-attach" "Attach command"
    [:div {:class "space-y-3"}
     [:p#attach-service-name {:class "font-semibold break-all"}]
     [:label {:class "fieldset-label" :for "attach-command"} "PowerShell"]
     [:textarea#attach-command {:class "textarea w-full resize-none font-mono text-sm"
                                :readonly true :rows 4 :spellcheck false}]
     [:div {:class "flex items-center gap-3"}
      [:button#attach-copy {:type "button" :class "btn btn-outline btn-sm shrink-0"}
       (icon "copy") "Copy command"]
      [:p#attach-copy-status {:class "min-h-5 text-sm" :role "status" :aria-live "polite"}]]]))

(defn dashboard [user services message]
  (layout user "Services"
          [:div {:class "space-y-4"}
           [:div {:class "flex flex-col gap-5 sm:flex-row sm:items-center sm:justify-between"}
            [:div {:class "space-y-2"}
             [:h1 {:class "text-3xl font-bold tracking-tight"} "Service dashboard"]]
            (when (admin? user)
              [:button {:class "btn btn-primary"
                        :_ "on click call #new-service.showModal()"}
               (icon "plus") "Add service"])]
           (page-notice message)
           (service-list user services)
           (installation-footer)
           (when (admin? user) (logs-dialog))
           (when (admin? user) (attach-drawer))
           (when (admin? user) (modal "new-service" "Add service" (service-form)))
           (when (admin? user)
             (modal "edit-service" "Edit service"
                    [:div#edit-service-content {:aria-live "polite"}]))
           (when (admin? user)
             (modal "directory-picker" "Select working directory"
                    [:div#directory-content {:aria-live "polite"}
                     [:span {:class "loading loading-spinner loading-sm" :aria-hidden true}]
                     [:span {:class "ml-2 text-sm"} "Loading folders..."]]))]))

(defn account-form [values error]
  [:form {:method "post" :action "/users" :class "grid gap-3"
          :hx-post "/users" :hx-target "#new-account-content" :hx-swap "innerHTML"
          :hx-disabled-elt "find button[type=submit]"}
   (csrf)
   (message-slot error true)
   (field "Username (3-64 letters, digits or _.-)" "username" "text"
          {:maxlength 64 :autocomplete "off" :value (:username values)})
   (field "Password (5-256 characters)" "password" "password"
          {:minlength 5 :autocomplete "new-password"})
   (radio-group "Role" "role" "account-role" (get values :role "user")
                [["user" "User"] ["admin" "Administrator"]])
   [:div {:class "modal-action"}
    [:button {:type "button" :class "btn btn-ghost" :_ "on click call #new-account.close()"}
     "Cancel"]
    [:button {:type "submit" :class "btn btn-primary"} (icon "user-plus") "Create account"]]])

(defn users-page [user users message]
  (layout user "Accounts"
          [:div {:class "space-y-4"}
           [:a {:href "/" :class "link link-primary inline-flex items-center gap-2 text-sm"}
            (icon "arrow-left") "Service dashboard"]
           [:div {:class "flex flex-wrap items-center justify-between gap-4"}
            [:div {:class "space-y-2"}
             [:h1 {:class "text-3xl font-bold"} "Accounts"]]
            [:button {:type "button" :class "btn btn-primary"
                      :_ "on click call #new-account.showModal()"}
             (icon "user-plus") "Add account"]]
           (page-notice message)
           [:section {:class "card min-w-0 border border-base-300 bg-base-100 shadow-sm"}
            [:div {:class "card-body"} [:h2 {:class "card-title"} "Registered accounts"]
             [:div {:class "overflow-x-auto"}
              [:table {:class "table table-zebra"} [:thead [:tr [:th "Username"] [:th "Role"]]]
               [:tbody
                (for [u users]
                  [:tr
                   [:td {:class "break-all"} (:username u)]
                   [:td [:span {:class "badge badge-ghost"}
                         (if (admin? u) "Administrator" "User")]]])]]]]]
           (modal "new-account" "Add account"
                  [:div#new-account-content {:aria-live "polite"} (account-form {} nil)])]))
