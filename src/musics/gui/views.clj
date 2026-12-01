(ns musics.gui.views
  "The windows' contents as descriptions, in a namespace of their own that does not load cljfx.api (which
   opens the toolkit, and so needs a display): the rows of the root and context windows, the small
   editor window of a row (popup-stage) and the editor of a curve, built from musics.gui.components and
   musics.gui.state's data. musics.gui.core puts them on the screen; the tests read them as data, with
   no display, as the CI has none."
  (:require [clojure.string :as str]
            [musics.gui.components :as ui]
            [musics.gui.envelope :as envelope]
            [musics.gui.state :as state]
            [musics.gui.theme :as theme]))

;; ============================================================
;; Shared content -- the slider/combo rows a container's own values
;; render as, reused inside both the root window and every context
;; window.
;; ============================================================

(defn zoomable-slider
  "A param slider paired with one 'Z' button, a cycle: a half, a quarter, an eighth of the range, then
   the whole range again -- see musics.gui.state/zoom-cycle!. bounds is id's own [:zoom key] entry, or nil to
   use spec's full :min/:max (the un-zoomed default).
   The slider itself is wrapped in ui/recreate-on-key-changed, keyed by
   [lo hi] -- see that component's own docstring: JavaFX's Slider skin
   doesn't reliably redraw when :min/:max change on an already-showing
   control, in or out, so every zoom step gets a genuinely fresh
   Slider instance instead of trusting an in-place update to render."
  [id key spec value bounds]
  (let [lo (get bounds :min (:min spec))
        hi (get bounds :max (:max spec))]
    (ui/button-row
      {:children
       [{:fx/type ui/recreate-on-key-changed
         :key [lo hi]
         :desc (ui/slider
                 (assoc spec
                        :min lo
                        :max hi
                        :value value
                        :on-change {:event/type :set-param :id id :key key}
                        :on-reset {:event/type :reset-param :id id :key key}))}
        (ui/button {:text "Z" :tooltip "zoom: a half, a quarter, an eighth, the whole range, and again"
                    :on-action {:event/type :zoom-cycle :id id :key key}})]})))

(defn choice-control
  "A combo-specs control, as the editor window shows it: a switch (a toggle between its two names,
   its text the current one), or a dropdown, editable where a value can be typed (the meter)."
  [id key {:keys [lookup items switch editable?] :as spec} value & [{:keys [label-width pref-width] :as opts}]]
  (let [label (or (:label opts) (:label spec))]
  (if switch
    (ui/button-row
      {:children
       [{:fx/type :label :text label :min-width 90}
        (ui/toggle-button
          {:text (str (if (= value switch) switch "implicit") " " (str/lower-case label))
           :selected? (= value switch)
           :on-action {:event/type :set-combo :id id :key key
                       :value (if (= value switch) (first items) switch)}})]})
    (ui/combo-box
      {:label label
       :items (or items (:items lookup))
       :value value
       :editable? editable?
       :label-width label-width
       :pref-width (or pref-width 150)
       :on-change {:event/type :set-combo :id id :key key}}))))

(defn readonly-slider
  "A key of id as a row to read, `Label  value  ----*----`; a click opens its editor (popup-view)."
  [id key spec value]
  (ui/value-row
    (assoc (select-keys spec [:min :max :fmt :scale :off])
           :label (:label spec (name key))
           :value value
           :on-open {:event/type :open-popup :id id :key key :keys [key]})))

(defn readonly-envelope
  "A key of id that changes over time as a row to read: `Label  first→last  <drawing>`, the line from
   point to point as the bar's width. A click opens the editor of the key, as the bar's does."
  [id key spec pts]
  (let [fmt   #(format (or (:fmt spec) "%.2f") (double %))]
    {:fx/type :h-box
     :spacing 6
     :alignment :center-left
     :style "-fx-cursor: hand;"
     :on-mouse-clicked {:event/type :open-popup :id id :key key :keys [key]}
     :children [{:fx/type :label :min-width 90 :text (str (:label spec (name key)))}
                {:fx/type :label :min-width 60 :text (str (fmt (second (first pts))) "→" (fmt (second (peek pts))))}
                (ui/envelope-view {:pts pts :v-lo (:min spec) :v-hi (:max spec)})]}))

(defn choice-text
  "The current name of a dropdown or switch key, as a row shows it."
  [k combos]
  (let [{:keys [switch]} (get state/combo-specs k)
        v (get combos k)]
    (str (if (and switch (not= v switch)) "implicit" v))))

(defn read-row
  "One row of id's window, to read: items is a key, or [\"Name\"? key ...] for several on one line.
   A slider is `Label  value  ----*----`; a dropdown or switch, or several, are the label and the
   current names, `Meter  4/4`, `Key  C  major`, `Instrument  piano   Kit  standard`, the first
   label 90 wide as a slider's is (Name, when given, in place of its own). A click on the row opens
   the window that edits them (popup-view)."
  [id items {:keys [params combos envelopes]}]
  (let [items   (if (vector? items) items [items])
        [name ks] (if (string? (first items)) [(first items) (rest items)] [nil items])
        ks      (vec ks)
        spec    (get state/param-specs (first ks))]
    (if (and spec (= 1 (count ks)))
      (if-let [pts (get envelopes (first ks))]
        (readonly-envelope id (first ks) spec pts)
        (readonly-slider id (first ks) spec (get params (first ks) 0.0)))
      {:fx/type :h-box
       :spacing 6
       :alignment :center-left
       :style "-fx-cursor: hand;"
       :on-mouse-clicked {:event/type :open-popup :id id :key (first ks) :keys ks}
       :children
       (vec (mapcat (fn [i k]
                      (let [label (cond (and name (zero? i)) name
                                        (get state/param-specs k) (:label (get state/param-specs k) (clojure.core/name k))
                                        :else (:label (get state/combo-specs k)))
                            text  (if-let [sp (get state/param-specs k)]
                                    (format (or (:fmt sp) "%.2f") (double (get params k 0.0)))
                                    (choice-text k combos))]
                        [(cond-> {:fx/type :label :text label :min-width (if (zero? i) 90 0)}
                           (pos? i) (assoc :padding {:left 12}))
                         {:fx/type :label :text text}]))
                    (range) ks))})))

(defn param-rows
  "Empty when collapsed? (the 'S' show/hide control) -- otherwise id's
   controls by importance (musics.gui.state/control-groups), a heading
   over each group, each a row to read."
  [id {:keys [collapsed?] :as entry}]
  (if collapsed?
    []
    (vec (for [[heading items] state/control-groups
               row (cons (ui/label {:text heading :style "-fx-font-weight: bold; -fx-padding: 6 0 0 0;"})
                         (for [item items]
                           (read-row id item entry)))]
           row))))

(defn hot-toggle
  [id hot?]
  (ui/toggle-button
    {:text (if hot? "HOT" "cold")
     :selected? (boolean hot?)
     :style (str "-fx-font-weight: bold; -fx-background-color: "
                 (if hot? "red;" "green;"))
     :on-action {:event/type :toggle-hot :id id}}))

(defn group-controls
  "The HOT/U row for a container window, ported from the original
   JavaFX GUI's per-voice-array controls but reinterpreted for this
   app's :PAR-shaped tree (see musics.gui.state's own docstring): U gangs
   id's slider/combo writes onto every other unified? watched id
   sharing that key. hot-toggle rides along in the same row since both are
   'how does this container's own window behave' controls."
  [id {:keys [hot? unified?]}]
  (ui/button-row
    {:children
     [(hot-toggle id hot?)
      (ui/toggle-button {:text "U" :selected? (boolean unified?)
                         :on-action {:event/type :toggle-unified :id id}})]}))


(def default-entry
  {:params {} :combos {} :hot? false :unified? false :collapsed? false})

(defn scrollable-param-rows
  "param-rows for id/entry, wrapped in a scroll pane that grows to fill
   whatever space its window leaves it (:v-box/vgrow :always) -- see
   ui/scroll-pane's own docstring for why this is needed at all now."
  [id entry]
  (assoc (ui/scroll-pane
           {:content {:fx/type :v-box :spacing 8 :children (vec (param-rows id entry))}})
         :v-box/vgrow :always))

(def editor-geometry {:width 600 :height 240 :margin 12})

(defn envelope-editor
  "The editor of a key that changes over time in a part's window: ui/envelope-panel with the five
   shapes of a context's line."
  [id key pts {:keys [selected]}]
  (let [ev (fn [type] {:event/type type :id id :key key})]
    (ui/envelope-panel {:pts pts :selected selected :geometry editor-geometry
                        :bounds (state/envelope-bounds id key)
                        :title (:label (get state/param-specs key) (name key))
                        :fmt (:fmt (get state/param-specs key))
                        :shapes envelope/shapes
                        :events {:select (ev :env-select) :drag (ev :env-drag) :add (ev :env-add)
                                 :shape (ev :env-shape) :remove (ev :env-remove)}})))


(defn popup-stage
  "The small window that edits what a row shows: for a slider key, the slider with its z and Z
   buttons and the bounds; for dropdowns and switches (a row of several, Key's tonic and scale,
   has them all), each as a dropdown or a toggle. Beside them a button to take a slider key back to
   its default, and Close (Esc too). It has no HOT of its own: what is moved here is written when
   the window it belongs to is hot, else it is kept as a preview. What it changes is what the row
   it was opened from shows. It opens at screen position x y, which it keeps, and it is showing
   only while :popups has it: closing sets that false, so the window hides itself even if it is
   rendered once more after its renderer was unmounted (the state's watches run in no order, and a
   render that came after the unmount would show it again). ks are the keys of the row."
  [id key ks x y]
  (fn [{:keys [watched theme popups]}]
    (let [entry (get watched id default-entry)
          ks    (or (seq ks) [key])
          slider? (some state/param-specs ks)]
      {:fx/type :stage
         :showing (contains? popups [id key])
         :title (str (if (= id :ROOT) "Root" (name id)) " — "
                     (str/join ", " (map #(or (:label (get state/param-specs %)) (:label (get state/combo-specs %)) (name %)) ks)))
         ;; as wide and high as its controls, no more; a utility window has a close button and no
         ;; minimize or maximize (a window manager may still draw what it likes), and it is not resizable
         :style :utility
         :resizable false
         :x x :y y
         :on-close-request {:event/type :close-popup :id id :key key}
         :scene
         {:fx/type :scene
          :stylesheets [(theme/stylesheet theme)]
          :on-key-pressed {:event/type :popup-key :id id :key key}
          :root
          {:fx/type :v-box
           :spacing 8
           :style "-fx-padding: 10;"
           :children
           (vec (concat
                  (for [k ks]
                    (cond
                      (get-in entry [:envelopes k])
                      (envelope-editor id k (get-in entry [:envelopes k]) (get popups [id key]))

                      (get state/param-specs k)
                      (zoomable-slider id k (get state/param-specs k) (get-in entry [:params k] 0.0) (get-in entry [:zoom k]))

                      :else
                      (choice-control id k (get state/combo-specs k) (get-in entry [:combos k]))))
                  [(ui/button-row
                     {:children
                      (cond-> []
                        (and slider? (not-any? #(get-in entry [:envelopes %]) ks)) (conj (ui/button {:text "default" :tooltip "back to the default"
                                                  :on-action {:event/type :reset-param :id id :key (first (filter state/param-specs ks))}}))
                        true    (conj (ui/button {:text "Close" :on-action {:event/type :close-popup :id id :key key}})))})]))}}})))
