(ns musics.gui.core
  "cljfx entry point: composes musics.gui.components into several kinds of
  windows (the View), and dispatches cljfx event-maps into
  musics.gui.state's real write-through functions (the Controller).
  musics.gui.state is the Model -- see its own docstring, including the
  two features ported from the original JavaFX GUI
  (cljmusics/.../musics/gui/components.clj): zoom! (the 'Z' button's
  circular in/in/in/out-to-the-beginning range narrowing, per slider)
  and toggle-hot!/hot? (the 'R' record-arm button's green/red cold/hot
  gate, per container -- see hot-toggle below).

  SEVERAL SEPARATE WINDOWS, not one: a single always-open 'state'
  window (transport + the watch-a-container control + buttons opening
  the three panels below), a dedicated 'root' window for :ROOT's own
  live-editable defaults (opened from the state window, see
  :open-root), one 'context' window per other watched container
  (opened/closed automatically as watch!/unwatch! add/remove it from
  musics.gui.state's :watched map), and three more always-available,
  toggle-open/closed windows covering what used to be REPL-only:
  'Editor' (parse musics text, commits immediately -- musics.mu.store/
  read!/read-file!), 'Browser' (repo inspection --
  ids/children/leaves/print-structure/ctx), and 'Play
  Builder' (the full play/play-add/play-change mini-language, not just
  the state window's own fixed, always-sequential Play button).

  cljfx's own renderer/mount machinery (cljfx.renderer/mount) is just
  `(add-watch *ref key renderer)`, keyed by the renderer fn's own
  identity -- so mounting several independent renderers against the
  SAME state atom is the ordinary, supported way to get several
  independent windows that all react to one Model, no special
  multi-stage extension needed. The context windows are the only ones
  that come and go at runtime: sync-context-windows! is a watch on
  *state that mounts a fresh renderer for each newly-watched id and
  unmounts it the moment that id leaves :watched -- Editor/Browser/
  Play Builder are each a single always-mounted renderer instead,
  toggling :showing via their own -open? flag, same as the root window."
  (:require
    [clojure.java.io :as io]
    [clojure.set :as set]
    [clojure.string :as str]
    [cljfx.api :as fx]
    [musics.assist :as assist]
    [musics.gui.components :as ui]
    [musics.gui.envelope :as envelope]
    [musics.gui.settings :as settings]
    [musics.gui.state :as state]
    [musics.gui.theme :as theme])
  (:import (javafx.application Platform)
           (javafx.scene Node)
           (javafx.scene.input KeyCode KeyEvent MouseEvent)
           (javafx.scene.shape Circle)
           (javafx.stage Stage FileChooser FileChooser$ExtensionFilter)))

;; ============================================================
;; show-on-top -- every window kind is wrapped in this (see the bottom
;; of state-view/root-view/context-view) so it's not just :showing
;; true in the description (which cljfx already turns into an ordinary
;; Stage/.show() call, see cljfx.fx.stage -- portable, not OS-specific)
;; but also comes to the front and takes focus the moment it's
;; actually created, instead of possibly appearing behind whatever
;; already has focus (the REPL, an editor, ...). .toFront/.requestFocus
;; are plain Stage methods, same on every platform JavaFX runs on --
;; nothing OS-conditional here, same as :showing itself.
;; ============================================================

(defn- show-on-top
  [stage-desc]
  {:fx/type fx/ext-on-instance-lifecycle
   :on-created (fn [^Stage stage]
                 (.toFront stage)
                 (.requestFocus stage)
                 ;; A brand-new Scene auto-focuses its own first
                 ;; focus-traversable control (confirmed live: the
                 ;; transport bar's Connect button -- the state
                 ;; window's own first button -- showed a highlighted
                 ;; focus ring on open, nothing actually clicked). The
                 ;; fix is stealing focus onto the window's own root
                 ;; pane instead (made focus-traversable here purely so
                 ;; requestFocus has somewhere non-control to land),
                 ;; deferred via Platform/runLater since the Scene/root
                 ;; aren't guaranteed attached yet at :on-created time
                 ;; the way the Stage itself already is -- .toFront/
                 ;; .requestFocus above needed no such deferral because
                 ;; they're Stage-level, not Scene-content-level.
                 (Platform/runLater
                   (fn []
                     (when-let [root (some-> stage .getScene .getRoot)]
                       (.setFocusTraversable root true)
                       (.requestFocus root)))))
   :desc stage-desc})

;; ============================================================
;; File chooser -- native Open/Save dialogs for the Editor's Load File
;; and Record MIDI's Write, both previously a bare path/name text
;; field only. Genuinely imperative (needs a real Window to parent the
;; dialog, blocks the calling thread until dismissed) -- handled here,
;; in the Controller, rather than musics.gui.state: which Window owns the
;; dialog isn't Model state, it's read straight off the ActionEvent
;; cljfx hands an :on-action handler as :fx/event, the same object
;; every plain button click already carries.
;; ============================================================

(defn- owner-window
  "The JavaFX Window a button-click ActionEvent's own button belongs to
   -- lets a chooser dialog parent itself correctly instead of opening
   ownerless. nil (via some->) if the event doesn't carry a Node source
   for some reason -- FileChooser accepts a nil owner too, it just
   won't be modal to any particular window."
  [fx-event]
  (some-> fx-event .getSource .getScene .getWindow))

(defn- mus-file-chooser
  [title]
  (let [fc (FileChooser.)]
    (.setTitle fc title)
    (.addAll (.getExtensionFilters fc)
             [(FileChooser$ExtensionFilter. "Musics files (*.mus)" ["*.mus"])
              (FileChooser$ExtensionFilter. "All files" ["*.*"])])
    fc))

(defn- session-file-chooser
  "write/load/persist-session/restore-session all write plain EDN text
   with no fixed extension convention of their own (unlike .mus) --
   .edn is offered as the default filter since that's the honest
   content type, but All files is right there too since a caller is
   free to pick anything."
  [title]
  (let [fc (FileChooser.)]
    (.setTitle fc title)
    (.addAll (.getExtensionFilters fc)
             [(FileChooser$ExtensionFilter. "EDN files (*.edn)" ["*.edn"])
              (FileChooser$ExtensionFilter. "All files" ["*.*"])])
    fc))

(defn- browse-editor-load-file!
  "Open-file dialog for the Editor's own :load-path field -- fills the
   field in, same as typing a path by hand; still requires a separate
   Load File click, no auto-parse surprise."
  [event]
  (let [window (owner-window (:fx/event event))
        file (.showOpenDialog (mus-file-chooser "Load musics file") window)]
    (when file
      (state/set-editor-load-path! (.getAbsolutePath file))))
  nil)

(defn- browse-record-save-file!
  "Save-file dialog for the Record panel's own :name field --
   write-record! always appends \".mus\" itself, so a chosen path
   already ending in .mus has that suffix stripped back off first to
   avoid a doubled extension; the rest of the chosen path (directory
   included) is kept as-is, since (spit ...) accepts an absolute path
   exactly as well as a bare name."
  [event]
  (let [fc (mus-file-chooser "Save recorded musics text")
        current (str/trim (:name (:record @state/*state) ""))
        window (owner-window (:fx/event event))]
    (.setInitialFileName fc (if (seq current) (str current ".mus") "recording.mus"))
    (when-let [file (.showSaveDialog fc window)]
      (let [path (.getAbsolutePath file)
            name (if (str/ends-with? path ".mus") (subs path 0 (- (count path) 4)) path)]
        (state/set-record-name! name))))
  nil)

(defn- browse-persistence-write-path!
  [event]
  (let [fc (session-file-chooser "Save session")
        current (str/trim (:write-path (:persistence @state/*state) ""))
        window (owner-window (:fx/event event))]
    (when (seq current) (.setInitialFileName fc current))
    (when-let [file (.showSaveDialog fc window)]
      (state/set-persistence-write-path! (.getAbsolutePath file))))
  nil)

(defn- browse-persistence-load-path!
  [event]
  (let [window (owner-window (:fx/event event))]
    (when-let [file (.showOpenDialog (session-file-chooser "Load session") window)]
      (state/set-persistence-load-path! (.getAbsolutePath file))))
  nil)

(defn- editor-save!
  "The Editor's own Save button -- writes straight back to :load-path if
   one's already set (loaded, or previously saved to), otherwise falls
   back to a Save dialog (same shape as a plain text editor's own
   Ctrl+S-with-no-file-yet behavior) -- the actual write is
   musics.gui.state/editor-save-to-path!, this just decides WHICH path,
   a Window-owning concern that belongs here, not in the Model."
  [event]
  (let [path (str/trim (:load-path (:editor @state/*state) ""))]
    (if (seq path)
      (state/editor-save-to-path! path)
      (let [fc (mus-file-chooser "Save musics file")
            window (owner-window (:fx/event event))]
        (when-let [file (.showSaveDialog fc window)]
          (state/editor-save-to-path! (.getAbsolutePath file))))))
  nil)

;; ============================================================
;; Shared content -- the slider/combo rows a container's own values
;; render as, reused inside both the root window and every context
;; window.
;; ============================================================

(defn- zoomable-slider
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

(defn- choice-control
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

(defn- readonly-slider
  "A key of id as a row to read, `Label  value  ----*----`; a click opens its editor (popup-view)."
  [id key spec value]
  (ui/value-row
    (assoc (select-keys spec [:min :max :fmt :scale :off])
           :label (:label spec (name key))
           :value value
           :on-open {:event/type :open-popup :id id :key key :keys [key]})))

(defn- readonly-envelope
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

(defn- choice-text
  "The current name of a dropdown or switch key, as a row shows it."
  [k combos]
  (let [{:keys [switch]} (get state/combo-specs k)
        v (get combos k)]
    (str (if (and switch (not= v switch)) "implicit" v))))

(defn- read-row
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

(defn- param-rows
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

(defn- hot-toggle
  [id hot?]
  (ui/toggle-button
    {:text (if hot? "HOT" "cold")
     :selected? (boolean hot?)
     :style (str "-fx-font-weight: bold; -fx-background-color: "
                 (if hot? "red;" "green;"))
     :on-action {:event/type :toggle-hot :id id}}))

(defn- group-controls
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

;; ============================================================
;; State window -- transport + watch control. Always open.
;; ============================================================

(declare action-button)

(defn- transport-bar
  [transport theme]
  (let [facts (state/assist-facts)]
  (ui/titled-panel
    {:title (str "Transport (" (name transport) ")")
     :children
     [(ui/button-row
        {:children
         [(action-button facts :connect "Connect" :connect)
          (action-button facts :play    "Play"    :play)
          (action-button facts :pause!  "Pause"   :pause)
          (action-button facts :resume! "Resume"  :resume)
          (action-button facts :stop!   "Stop"    :stop)
          (ui/button {:text "Abort"   :on-action {:event/type :abort}})
          (ui/button {:text "Reset"   :on-action {:event/type :reset}})
          (ui/button {:text (if (= theme :dark) "☀ Light" "🌙 Dark")
                      :on-action {:event/type :toggle-theme}})]})]})))

(defn- watch-row
  [new-id]
  (ui/button-row
    {:children
     [(ui/text-field
        {:text new-id
         :prompt "container id, e.g. verse"
         :on-text-changed {:event/type :set-new-id}
         :on-action {:event/type :watch}})
      (ui/button {:text "Watch" :on-action {:event/type :watch}})
      (ui/button {:text "Root panel..." :on-action {:event/type :open-root}})]}))

(def ^:private suggested-style
  "-fx-border-color: -fx-accent; -fx-border-width: 2; -fx-border-radius: 3; -fx-background-radius: 3;")

(defn- action-button
  "A button for one of musics.assist's actions: disabled while the action's
   needs don't hold (the tooltip saying which), coloured when it is the
   next step toward hearing something."
  [{:keys [have next]} action text event]
  (let [missing (assist/why-not have action)]
    (ui/button {:text text :on-action {:event/type event}
                :disabled? (seq missing)
                :style (when (= action next) suggested-style)
                :tooltip (if (seq missing)
                           (str "needs " (str/join ", " (map name missing)))
                           (:doc (assist/action action)))})))

(def ^:private action->opener
  "The panels-row button whose window takes a musics.assist action."
  {:parse :open-editor :play :open-play-builder :play-add :open-play-builder
   :live! :open-wall :play-algo :open-wall})

(defn- panels-row
  "Opens the always-available windows -- Editor (parse musics text),
   Browser (repo inspection), Play Builder (the play/play-add/
   play-change mini-language), Wall (registered algos, assign-algo!),
   Conductor (register-action!/trigger!/schedule!/schedule-tx!) -- same
   toggle pattern as 'Root panel...' above. Assist opens (or refreshes)
   musics.assist/explain's text. The opener whose window takes the next
   step toward hearing something (musics.assist/next-step) is coloured."
  []
  (let [suggested (action->opener (:next (state/assist-facts)))
        style-for #(when (= % suggested) suggested-style)]
    (ui/button-row
      {:children
       [(ui/button {:text "Editor..." :on-action {:event/type :open-editor} :style (style-for :open-editor)})
        (ui/button {:text "Browser..." :on-action {:event/type :open-browser}})
        (ui/button {:text "Play Builder..." :on-action {:event/type :open-play-builder} :style (style-for :open-play-builder)})
        (ui/button {:text "Wall..." :on-action {:event/type :open-wall} :style (style-for :open-wall)})
        (ui/button {:text "Settings..." :on-action {:event/type :open-settings}})
        (ui/button {:text "Conductor..." :on-action {:event/type :open-conductor}})
        (ui/button {:text "Persistence..." :on-action {:event/type :open-persistence}})
        (ui/button {:text "Transform..." :on-action {:event/type :open-transform}})
        (ui/button {:text "Assist" :on-action {:event/type :assist}})]})))

(defn- voices-panel
  "'Access to the actually playing voices and the committed voices that
   wait for activation' -- playing-ids (repo container ids currently
   sounding) and voice-details (voice PATHS currently live, each with
   its own algo) are both mirrored from musics.engine (see
   musics.gui.state/start-voice-poll!) but are genuinely DIFFERENT key
   spaces -- confirmed live, not assumed: a played container's own id
   is never itself a registered voice path (play/play-add always mint
   a fresh :TA/:TB/... path), so this shows them as two separate
   lists rather than trying to line them up id-by-id. waiting-ids is
   every other committed top-level id. Purely informational (no watch!/
   play here) -- use the Play Builder to act on one; its own Play
   Change path field wants exactly the path spelling shown below."
  [playing-ids voice-details {:keys [hushed solo]}]
  (ui/titled-panel
    {:title "Voices"
     :children
     (-> [(ui/label {:text (str "Playing (material): " (str/join ", " (map name (sort playing-ids))))})]
         (into (for [[path {:keys [algo]}] (sort-by (comp str first) voice-details)]
                 (ui/label {:text (str "    " (str/join "/" (map #(if (keyword? %) (name %) (str %)) path))
                                        " — algo: " (or algo "(none)")
                                        (cond (= path solo)               "  — solo"
                                              (contains? hushed path)     "  — hushed"))})))
         (conj (ui/label {:text (str "Waiting: " (str/join ", " (map name (state/waiting-ids))))})))}))

(defn- midi-input-panel
  "musics.input.midi's open-midi/close-midi/list-inputs, previously
   REPL-only -- deliberately separate from Record MIDI's own Start/
   Stop below (opening MIDI input and recording it to text are two
   different actions; this is what actually makes Start Recording work
   at all from the GUI alone now, see musics.gui.state's own docstring on
   :midi-input)."
  [{:keys [devices-text device-substring open? message]}]
  (ui/titled-panel
    {:title "MIDI Input"
     :children
     [(ui/button-row
        {:children
         [(ui/button {:text "List Devices" :on-action {:event/type :refresh-midi-devices}})
          (ui/text-field
            {:text device-substring
             :prompt "device name (blank = system chooser)"
             :on-text-changed {:event/type :set-midi-device-substring}})
          (ui/button {:text (if open? "Close" "Open") :on-action {:event/type :toggle-midi-input}})]})
      (ui/text-area
        {:text devices-text :pref-row-count 3 :editable? false
         :prompt "Click \"List Devices\" to see what's available."})
      (ui/label {:text (or message "")})]}))

(defn- record-panel
  "record-midi's own panel -- Start/Stop, an optional instrument name/
   number, the generated (and freely hand-editable) musics text, a file
   name, and Write. All wired straight through to musics.gui.state's own
   record-* fns -- see that ns's own docstring section on record-midi
   for what each actually does (recording itself runs in a background
   future, this panel just reflects :record's own state). Requires
   MIDI Input (above) to be Open first -- Start Recording surfaces
   musics.input.midi-record's own \"No MIDI input open\" error directly in
   the text area otherwise, rather than silently doing nothing."
  [{:keys [recording? text name instrument collapsed? auto-commit?]}]
  (ui/titled-panel
    {:title "Record MIDI"
     :collapsed? collapsed?
     :on-toggle {:event/type :toggle-record-collapsed}
     :children
     [(ui/button-row
        {:children
         [(ui/button {:text (if recording? "Recording…" "Start Recording")
                      :disabled? recording?
                      :on-action {:event/type :start-record}})
          (ui/button {:text "Stop" :disabled? (not recording?)
                      :on-action {:event/type :stop-record}})
          (ui/text-field
            {:text instrument
             :prompt "instrument (GM name or number, optional)"
             :on-text-changed {:event/type :set-record-instrument}})]})
      (ui/text-area
        {:text text
         :prompt "Recorded musics text appears here once a recording ends -- edit freely before writing."
         :pref-row-count 8
         :on-text-changed {:event/type :set-record-text}})
      (ui/button-row
        {:children
         [(ui/text-field
            {:text name
             :prompt "file name (no extension)"
             :on-text-changed {:event/type :set-record-name}})
          (ui/button {:text "Browse..." :on-action {:event/type :record-browse-file}})
          (ui/toggle-button {:text "Auto Parse+Commit" :selected? (boolean auto-commit?)
                              :on-action {:event/type :toggle-record-auto-commit}})
          (ui/button {:text "Write" :on-action {:event/type :write-record}})]})]}))

(defn- status-bar
  "Pinned at the bottom of the state window (the last child in its
   v-box, same convention every other panel here already stacks by) --
   connection/transport/id-count at a glance, without opening any
   other panel. connected? is read fresh at render time (see
   musics.gui.state's own docstring) rather than tracked as its own
   :state key; ids-count reuses the Browser's own already-live-synced
   :ids rather than polling musics.repo a second time."
  [transport ids-count]
  (ui/label
    {:style "-fx-border-color: gray; -fx-border-width: 1 0 0 0; -fx-padding: 4 2 2 2; -fx-font-size: 11;"
     :text (str (if (state/connected?) "● Connected" "○ Not connected")
                "    Transport: " (name transport)
                "    Ids: " ids-count)}))

(defn- state-view
  [{:keys [transport new-id watched playing-ids voice-details hushed theme record browser midi-input]}]
  (show-on-top
    {:fx/type :stage
     :showing true
     :title "Musics — state"
     :width 720
     :height 700
     :scene
     {:fx/type :scene
      :stylesheets [(theme/stylesheet theme)]
      :root
      ;; :border-pane rather than one flat :v-box -- :bottom genuinely
      ;; pins the status bar to the window's own bottom edge regardless
      ;; of resizing (a v-box's own last child only ends up at the
      ;; bottom incidentally, when its siblings happen to fill exactly
      ;; the rest of the window -- resize taller and it'd float up into
      ;; the middle instead). :center wraps everything else in a
      ;; scroll-pane for the same reason record-panel's own scrollable-
      ;; param-rows already needed one: this window's own content keeps
      ;; growing (Editor/Browser/Play Builder buttons, per-voice detail
      ;; rows, ...) past a fixed height more easily than it used to.
      {:fx/type :border-pane
       :center
       (ui/scroll-pane
         {:content
          {:fx/type :v-box
           :spacing 8
           :style "-fx-padding: 8;"
           :children
           [(transport-bar transport theme)
            (watch-row new-id)
            (panels-row)
            (voices-panel (or playing-ids #{}) (or voice-details {}) (or hushed {}))
            (ui/label {:text (str "Watching: " (str/join ", " (map name (keys (dissoc watched :ROOT)))))})
            (midi-input-panel midi-input)
            (record-panel record)]}})
       :bottom (status-bar transport (count (:ids browser)))}}}))

;; ============================================================
;; Root window -- :ROOT's own live-editable defaults. Toggled from
;; the state window; closing it (its own Close button, or the OS
;; window-close) just hides it, via :root-open? -- see close-root!.
;; ============================================================

(def ^:private default-entry
  {:params {} :combos {} :hot? false :unified? false :collapsed? false})

(defn- scrollable-param-rows
  "param-rows for id/entry, wrapped in a scroll pane that grows to fill
   whatever space its window leaves it (:v-box/vgrow :always) -- see
   ui/scroll-pane's own docstring for why this is needed at all now."
  [id entry]
  (assoc (ui/scroll-pane
           {:content {:fx/type :v-box :spacing 8 :children (vec (param-rows id entry))}})
         :v-box/vgrow :always))

(def ^:private editor-geometry {:width 600 :height 240 :margin 12})

(defn- envelope-editor
  "The editor of a key that changes over time: the large drawing with its dots to drag (a double click
   on the empty pane adds a point), the shape of the line that leaves the selected point, a button
   to take that point away, and what it is."
  [id key pts {:keys [selected]}]
  (let [sel (when (and selected (< selected (count pts))) selected)
        [t v ip] (when sel (nth pts sel))
        ev  (fn [type] {:event/type type :id id :key key})
        fmt (or (:fmt (get state/param-specs key)) "%.2f")]
    {:fx/type :v-box
     :spacing 6
     :children
     [(ui/label {:text (str (:label (get state/param-specs key) (name key)) "   "
                            (if sel
                              (str "point " (inc sel) ": " (format fmt (double v)) " at " (format "%.3f" (double t)) " whole notes")
                              "drag a point; double click to add one"))})
      (ui/envelope-editor {:pts pts :selected sel :geometry editor-geometry
                           :bounds (state/envelope-bounds id key)
                           :select-event (ev :env-select) :drag-event (ev :env-drag) :add-event (ev :env-add)})
      (ui/button-row
        {:children
         (-> (vec (for [[shape label] envelope/shapes]
                    (ui/toggle-button {:text label
                                       :selected? (boolean (and sel (or (= ip shape) (and (= shape :lin-up) (= ip :lin-down)))))
                                       :on-action (assoc (ev :env-shape) :ip shape)})))
             (conj (ui/button {:text "delete point" :tooltip "take the selected point away"
                               :on-action (ev :env-remove)})))})]}))

(defn- popup-view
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
      (show-on-top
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
                        true    (conj (ui/button {:text "Close" :on-action {:event/type :close-popup :id id :key key}})))})]))}}}))))

(defn- root-view
  [{:keys [root-open? watched theme]}]
  (let [entry (get watched :ROOT default-entry)]
    ;; show-on-top's :on-created only fires once, at this Stage's own
    ;; first creation -- re-opening root after closing it toggles
    ;; :showing back to true (still an ordinary .show()) without a
    ;; second toFront/requestFocus. Good enough for "show right after
    ;; it's first created", which is what was actually asked for; a
    ;; toFront on every reopen would need tracking the false->true
    ;; :showing transition itself, not just creation.
    (show-on-top
      {:fx/type :stage
       :showing (boolean root-open?)
       :title "Musics — Root (session defaults)"
       ;; no :width: the window is as wide as its widest row (a read-only row is 90 + 60 + a 180 bar,
       ;; see ui/value-row, and the window's padding and scroll bar), and no wider
       ;; tall enough for most of the groups at once -- the scroll pane
       ;; (see scrollable-param-rows) makes the rest reachable.
       :height 760
       :on-close-request {:event/type :close-root}
       :scene
       {:fx/type :scene
        :stylesheets [(theme/stylesheet theme)]
        :root
        {:fx/type :v-box
         :spacing 8
         :style "-fx-padding: 8;"
         :children
         [(group-controls :ROOT entry)
          (scrollable-param-rows :ROOT entry)
          (ui/button {:text "Close" :on-action {:event/type :close-root}})]}}})))

;; ============================================================
;; Context windows -- one per watched non-:ROOT container id, created
;; and destroyed dynamically as watch!/unwatch! change :watched.
;; ============================================================

(defn- context-view
  [id]
  (fn [{:keys [watched playing-ids theme]}]
    (let [entry (get watched id default-entry)
          status (if (contains? playing-ids id) "▶ playing" "committed, waiting")]
      (show-on-top
        {:fx/type :stage
         :showing true
         :title (str "Musics — " (name id) " (" status ")")
         ;; no :width, as the root window; the height 4 slider-rows shorter
         :height 760
         :on-close-request {:event/type :unwatch :id id}
         :scene
         {:fx/type :scene
          :stylesheets [(theme/stylesheet theme)]
          :root
          {:fx/type :v-box
           :spacing 8
           :style "-fx-padding: 8;"
           :children
           [(group-controls id entry)
            (scrollable-param-rows id entry)
            (ui/button {:text "Unwatch" :on-action {:event/type :unwatch :id id}})]}}}))))

;; ============================================================
;; Editor window -- write/parse musics text, which commits immediately.
;; Toggled from the state window's "Editor..." button; closing just
;; hides it, same as the root window (see :editor-open?/gui.lib.state/
;; close-editor!).
;; ============================================================

(defn- editor-view
  [{:keys [editor-open? editor theme]}]
  (let [{:keys [text message load-path]} editor
        title (if (seq (str/trim (or load-path "")))
                (str "Musics — Editor — " (.getName (io/file load-path)))
                "Musics — Editor")]
    (show-on-top
      {:fx/type :stage
       :showing (boolean editor-open?)
       :title title
       :width 720
       :height 600
       :on-close-request {:event/type :close-editor}
       :scene
       {:fx/type :scene
        :stylesheets [(theme/stylesheet theme)]
        :root
        {:fx/type :v-box
         :spacing 8
         :style "-fx-padding: 8;"
         :children
         [(assoc (ui/text-area
                   {:text text
                    :prompt "Write or paste musics text here..."
                    :pref-row-count 18
                    :on-text-changed {:event/type :set-editor-text}})
                 :v-box/vgrow :always)
          (ui/button-row
            {:children
             [(ui/button {:text "Parse" :on-action {:event/type :editor-parse}})]})
          (ui/label {:text (or message "")})
          (ui/button-row
            {:children
             [(ui/text-field
                {:text load-path
                 :prompt "path/to/file.mus"
                 :on-text-changed {:event/type :set-editor-load-path}
                 :on-action {:event/type :editor-load-file}})
              (ui/button {:text "Browse..." :on-action {:event/type :editor-browse-file}})
              (ui/button {:text "Load File" :on-action {:event/type :editor-load-file}})
              (ui/button {:text "Save" :on-action {:event/type :editor-save}})
              (ui/button {:text "Clear" :on-action {:event/type :editor-clear}})]})
          (ui/button {:text "Close" :on-action {:event/type :close-editor}})]}}})))

;; ============================================================
;; Browser window -- the repo's inspection surface
;; (ids/children/leaves/print-structure/ctx). :ids is live-synced
;; against musics.repo itself (see musics.gui.state/start-browser-sync!), so
;; a concurrent REPL parse! shows up here with no manual refresh.
;; ============================================================

(defn- browser-view
  [{:keys [browser-open? browser theme]}]
  (let [{:keys [ids query selected-id detail]} browser
        {:keys [structure ctx error]} detail]
    (show-on-top
      {:fx/type :stage
       :showing (boolean browser-open?)
       :title "Musics — Browser"
       :width 760
       :height 660
       :on-close-request {:event/type :close-browser}
       :scene
       {:fx/type :scene
        :stylesheets [(theme/stylesheet theme)]
        :root
        {:fx/type :v-box
         :spacing 8
         :style "-fx-padding: 8;"
         :children
         [(ui/label {:text (str "All ids: " (str/join ", " (map name ids)))})
          (ui/button-row
            {:children
             [(ui/text-field
                {:text query
                 :prompt "id, e.g. verse"
                 :on-text-changed {:event/type :set-browser-query}
                 :on-action {:event/type :browser-inspect}})
              (ui/button {:text "Inspect" :on-action {:event/type :browser-inspect}})]})
          (ui/label {:text (cond
                              error error
                              selected-id (name selected-id)
                              :else "Type an id and click Inspect.")})
          (assoc (ui/text-area
                   {:text (or structure "")
                    :prompt "Structure appears here after Inspect."
                    :pref-row-count 12
                    :editable? false})
                 :v-box/vgrow :always)
          (ui/text-area
            {:text (or ctx "")
             :prompt "Context chain appears here after Inspect."
             :pref-row-count 6
             :editable? false})
          (ui/button-row
            {:children
             [(ui/button {:text "Watch" :disabled? (nil? selected-id)
                          :on-action {:event/type :browser-watch}})
              (ui/button {:text "Add to Play Builder" :disabled? (nil? selected-id)
                          :on-action {:event/type :browser-add-to-play-builder}})]})
          (ui/button {:text "Close" :on-action {:event/type :close-browser}})]}}})))

;; ============================================================
;; Play Builder window -- assembles a real play/play-add/play-change
;; Form from an ordered list of ids instead of the state window's own
;; fixed, always-sequential "play everything watched" button.
;; ============================================================

(defn- play-builder-view
  [{:keys [play-builder-open? play-builder theme]}]
  (let [{:keys [ids mode algo query change-path message]} play-builder]
    (show-on-top
      {:fx/type :stage
       :showing (boolean play-builder-open?)
       :title "Musics — Play Builder"
       :width 640
       :height 520
       :on-close-request {:event/type :close-play-builder}
       :scene
       {:fx/type :scene
        :stylesheets [(theme/stylesheet theme)]
        :root
        {:fx/type :v-box
         :spacing 8
         :style "-fx-padding: 8;"
         :children
         [(ui/label {:text (str "Form: " (str/join ", " (map name ids))
                                 " (" (if (= mode :par) "parallel — (par ...)" "sequential — []") ")")})
          (ui/button-row
            {:children
             [(ui/text-field
                {:text query
                 :prompt "id to add, e.g. melody"
                 :on-text-changed {:event/type :set-play-builder-query}
                 :on-action {:event/type :play-builder-add}})
              (ui/button {:text "Add" :on-action {:event/type :play-builder-add}})
              (ui/button {:text "Remove" :on-action {:event/type :play-builder-remove}})
              (ui/button {:text "Clear" :on-action {:event/type :play-builder-clear}})
              (ui/toggle-button {:text (if (= mode :par) "Parallel" "Sequential")
                                  :selected? (= mode :par)
                                  :on-action {:event/type :play-builder-toggle-mode}})]})
          (ui/text-field
            {:text algo
             :prompt "algo name (optional, e.g. bright — see the Wall algorithm docs)"
             :on-text-changed {:event/type :set-play-builder-algo}})
          (ui/button-row
            {:children
             [(ui/button {:text "Play (replace)" :on-action {:event/type :play-builder-play}})
              (ui/button {:text "Play Add (join)" :on-action {:event/type :play-builder-play-add}})]})
          (ui/button-row
            {:children
             [(ui/text-field
                {:text change-path
                 :prompt "target path, e.g. TA"
                 :on-text-changed {:event/type :set-play-builder-change-path}})
              (ui/button {:text "Play Change (supersede)" :on-action {:event/type :play-builder-play-change}})]})
          (ui/label {:text (or message "")})
          (ui/button {:text "Close" :on-action {:event/type :close-play-builder}})]}}})))

;; ============================================================
;; Wall algorithms window -- the registered algos (read-only, pre-
;; formatted text, see musics.gui.state's own fmt-registered) plus
;; assign-algo! -- this view does no formatting of
;; its own, same "Model does the formatting, View just displays it"
;; split the Browser window already uses for its structure/ctx panes.
;; ============================================================

(defn- wall-view
  [{:keys [wall-open? wall theme]}]
  (let [{:keys [algos-text trees assign-path assign-algo assignments message]} wall]
    (show-on-top
      {:fx/type :stage
       :showing (boolean wall-open?)
       :title "Musics — Wall Algorithms"
       :width 760
       :height 700
       :on-close-request {:event/type :close-wall}
       :scene
       {:fx/type :scene
        :stylesheets [(theme/stylesheet theme)]
        :root
        {:fx/type :v-box
         :spacing 8
         :style "-fx-padding: 8;"
         :children
         [(assoc (ui/scroll-pane
                   {:content
                    {:fx/type :v-box
                     :spacing 8
                     :children
                     [(ui/label {:text "Registered algos (name — tree  params)"
                                 :style "-fx-font-weight: bold;"})
                      (ui/text-area {:text algos-text :pref-row-count 6 :editable? false})
                      (ui/titled-panel
                        {:title "Live voices (a play word with a recipe) -- each change heard on the next note"
                         :children
                         (if (seq trees)
                           (vec (for [{nm :name :keys [tree params]} trees
                                      c (cons (ui/label {:text (str (name nm) "  " tree)})
                                              (for [[algo rows] (ui/group-by-algo (comp :algo :spec) params)
                                                    c (cons (ui/label {:text (str "  " (some-> algo name))
                                                                       :style "-fx-font-weight: bold;"})
                                                            (for [{:keys [key value spec]} rows]
                                                              (ui/param-control {:name nm} key value spec)))]
                                                c))]
                                  c))
                           [(ui/label {:text "None yet -- in mu: | '( duration/euclid [c e g] pitches zip [~] ) :riff >"})])})
                      (ui/titled-panel
                        {:title "Assign (prepares the NEXT mint at path, not anything already live)"
                         :children
                         [(ui/button-row
                            {:children
                             [(ui/text-field {:text assign-path :prompt "target path, e.g. TA"
                                              :on-text-changed {:event/type :set-wall-assign-path}})
                              (ui/text-field {:text assign-algo :prompt "algo name (blank clears)"
                                              :on-text-changed {:event/type :set-wall-assign-algo}})
                              (ui/button {:text "Assign" :on-action {:event/type :wall-assign}})]})
                          (ui/label {:text (str "Prepared: "
                                                 (str/join ", " (for [[p n] assignments]
                                                                   (str (str/join "/" (map name p))
                                                                        " -> " (or n "nil")))))})]})]}})
                 :v-box/vgrow :always)
          (ui/label {:text (or message "")})
          (ui/button {:text "Close" :on-action {:event/type :close-wall}})]}}})))

;; ============================================================
;; Conductor / scheduling window -- register-action!/trigger!/
;; schedule!/schedule-tx! (musics.conductor), previously REPL-only.
;; Registering a brand NEW action needs a real Clojure function, which
;; has no generic GUI representation -- this window only lists/
;; triggers already-REPL-registered actions and arms/disarms schedule
;; entries against them (see musics.gui.state's own docstring on this).
;; ============================================================

(defn- conductor-view
  [{:keys [conductor-open? conductor theme]}]
  (let [{:keys [actions-text scheduled-text scheduled-repeating-text
                trigger-id trigger-args
                schedule-id schedule-phase schedule-action-id
                tx-id tx-phase message]} conductor]
    (show-on-top
      {:fx/type :stage
       :showing (boolean conductor-open?)
       :title "Musics — Conductor"
       :width 720
       :height 680
       :on-close-request {:event/type :close-conductor}
       :scene
       {:fx/type :scene
        :stylesheets [(theme/stylesheet theme)]
        :root
        {:fx/type :v-box
         :spacing 8
         :style "-fx-padding: 8;"
         :children
         [(assoc (ui/scroll-pane
                   {:content
                    {:fx/type :v-box
                     :spacing 8
                     :children
                     [(ui/label {:text "Registered actions" :style "-fx-font-weight: bold;"})
                      (ui/text-area {:text actions-text :pref-row-count 3 :editable? false})
                      (ui/label {:text "Scheduled (one-shot)" :style "-fx-font-weight: bold;"})
                      (ui/text-area {:text scheduled-text :pref-row-count 3 :editable? false})
                      (ui/label {:text "Scheduled (repeating — schedule-tx!)" :style "-fx-font-weight: bold;"})
                      (ui/text-area {:text scheduled-repeating-text :pref-row-count 3 :editable? false})
                      (ui/titled-panel
                        {:title "Trigger"
                         :children
                         [(ui/button-row
                            {:children
                             [(ui/text-field {:text trigger-id :prompt "action id"
                                              :on-text-changed {:event/type :set-conductor-trigger-id}})
                              (ui/text-field {:text trigger-args :prompt "args EDN vector (optional, e.g. [1 2])"
                                              :on-text-changed {:event/type :set-conductor-trigger-args}})
                              (ui/button {:text "Trigger" :on-action {:event/type :conductor-trigger}})]})]})
                      (ui/titled-panel
                        {:title "Schedule (one-shot)"
                         :children
                         [(ui/button-row
                            {:children
                             [(ui/text-field {:text schedule-id :prompt "section id"
                                              :on-text-changed {:event/type :set-conductor-schedule-id}})
                              (ui/toggle-button {:text (if (= schedule-phase "exit") "exit" "enter")
                                                  :selected? (= schedule-phase "exit")
                                                  :on-action {:event/type :toggle-conductor-schedule-phase}})
                              (ui/text-field {:text schedule-action-id :prompt "action id"
                                              :on-text-changed {:event/type :set-conductor-schedule-action-id}})
                              (ui/button {:text "Schedule" :on-action {:event/type :conductor-schedule}})
                              (ui/button {:text "Unschedule" :on-action {:event/type :conductor-unschedule}})]})]})
                      (ui/titled-panel
                        {:title "Schedule tx (repeating cutover)"
                         :children
                         [(ui/button-row
                            {:children
                             [(ui/text-field {:text tx-id :prompt "section id"
                                              :on-text-changed {:event/type :set-conductor-tx-id}})
                              (ui/toggle-button {:text (if (= tx-phase "exit") "exit" "enter")
                                                  :selected? (= tx-phase "exit")
                                                  :on-action {:event/type :toggle-conductor-tx-phase}})
                              (ui/button {:text "Arm" :on-action {:event/type :conductor-schedule-tx}})
                              (ui/button {:text "Disarm" :on-action {:event/type :conductor-unschedule-repeating}})]})]})]}})
                 :v-box/vgrow :always)
          (ui/label {:text (or message "")})
          (ui/button {:text "Close" :on-action {:event/type :close-conductor}})]}}})))

;; ============================================================
;; Assist popup -- musics.assist/explain's text; the Assist button both
;; opens and refreshes it (musics.gui.state/assist!).
;; ============================================================

(defn- assist-view
  [{:keys [assist-open? assist theme]}]
  (let [{:keys [text]} assist]
    (show-on-top
      {:fx/type :stage
       :showing (boolean assist-open?)
       :title "Musics — Assist"
       :width 480
       :height 320
       :on-close-request {:event/type :close-assist}
       :scene
       {:fx/type :scene
        :stylesheets [(theme/stylesheet theme)]
        :root
        {:fx/type :v-box
         :spacing 8
         :style "-fx-padding: 8;"
         :children
         [(assoc (ui/text-area
                   {:text (or text "")
                    :prompt "Click \"Assist\" again to refresh."
                    :pref-row-count 8
                    :editable? false})
                 :v-box/vgrow :always)
          (ui/button-row
            {:children
             [(ui/button {:text "Assist" :on-action {:event/type :assist}})
              (ui/button {:text "Close" :on-action {:event/type :close-assist}})]})]}}})))

;; ============================================================
;; Persistence window -- write/load/persist-session/restore-session,
;; previously REPL-only. write/persist-session share the same
;; :write-path field (Persist Session is "write, plus mu's words and
;; bindings" -- same destination, different amount of state captured); load/restore-session share :load-path the same way.
;; ============================================================

(defn- persistence-view
  [{:keys [persistence-open? persistence theme]}]
  (let [{:keys [write-path load-path busy? message]} persistence]
    (show-on-top
      {:fx/type :stage
       :showing (boolean persistence-open?)
       :title "Musics — Persistence"
       :width 640
       :height 420
       :on-close-request {:event/type :close-persistence}
       :scene
       {:fx/type :scene
        :stylesheets [(theme/stylesheet theme)]
        :root
        {:fx/type :v-box
         :spacing 8
         :style "-fx-padding: 8;"
         :children
         [(ui/titled-panel
            {:title "Save (write / persist-session)"
             :children
             [(ui/button-row
                {:children
                 [(ui/text-field {:text write-path :prompt "path/to/session.edn"
                                  :on-text-changed {:event/type :set-persistence-write-path}})
                  (ui/button {:text "Browse..." :disabled? busy?
                              :on-action {:event/type :browse-persistence-write-path}})]})
              (ui/button-row
                {:children
                 [(ui/button {:text "Write" :disabled? busy?
                              :on-action {:event/type :persistence-write}})
                  (ui/button {:text "Persist Session (+ mu words)" :disabled? busy?
                              :on-action {:event/type :persistence-persist-session}})]})]})
          (ui/titled-panel
            {:title "Load (load / restore-session)"
             :children
             [(ui/button-row
                {:children
                 [(ui/text-field {:text load-path :prompt "path/to/session.edn"
                                  :on-text-changed {:event/type :set-persistence-load-path}})
                  (ui/button {:text "Browse..." :disabled? busy?
                              :on-action {:event/type :browse-persistence-load-path}})]})
              (ui/button-row
                {:children
                 [(ui/button {:text "Load" :disabled? busy?
                              :on-action {:event/type :persistence-load}})
                  (ui/button {:text "Restore Session (+ mu words)" :disabled? busy?
                              :on-action {:event/type :persistence-restore-session}})]})
              (ui/label {:text "Load/Restore REPLACE everything currently committed — this isn't a merge."
                         :style "-fx-font-style: italic;"})]})
          (ui/label {:text "Persist Session also keeps mu's words and bindings (not the stack, nothing of what plays); Restore Session replaces mu's own with them."
                     :style "-fx-font-style: italic;"})
          (ui/label {:text (or (when busy? "Working…") message "")})
          (ui/button {:text "Close" :on-action {:event/type :close-persistence}})]}}})))

;; ============================================================
;; Transform workbench window -- generative transforms
;; (times/transpose/invert/stretch/reverse/shuffle/tonal-*), previously
;; REPL-only. Preview (musics.compose/display, no MIDI) is a separate
;; step from Commit as New Part, same reasoning musics.gui.state's own
;; docstring gives -- Preview's own already-computed material is what
;; Commit actually commits, never recomputed.
;; ============================================================

(defn- transform-view
  [{:keys [transform-open? transform theme]}]
  (let [{:keys [source-id transform-name params preview-text new-id message]} transform]
    (show-on-top
      {:fx/type :stage
       :showing (boolean transform-open?)
       :title "Musics — Transform"
       :width 680
       :height 620
       :on-close-request {:event/type :close-transform}
       :scene
       {:fx/type :scene
        :stylesheets [(theme/stylesheet theme)]
        :root
        {:fx/type :v-box
         :spacing 8
         :style "-fx-padding: 8;"
         :children
         [(ui/text-field
            {:text source-id :prompt "source id, e.g. verse"
             :on-text-changed {:event/type :set-transform-source-id}})
          (ui/text-field
            {:text transform-name
             :prompt "times / transpose / invert / stretch / reverse / shuffle / tonal-transpose / tonal-invert / snap-to-scale / tonal-harmonize"
             :on-text-changed {:event/type :set-transform-name}})
          (ui/text-area
            {:text params
             :prompt "params EDN map, e.g. {:n 2}  {:semitones 5}  {:ks \"D.major\" :steps 2}"
             :pref-row-count 2
             :on-text-changed {:event/type :set-transform-params}})
          (ui/button {:text "Preview" :on-action {:event/type :transform-preview}})
          (assoc (ui/text-area
                   {:text preview-text :pref-row-count 12 :editable? false
                    :prompt "Click Preview to see the transformed material (via musics.compose/display, no MIDI)."})
                 :v-box/vgrow :always)
          (ui/button-row
            {:children
             [(ui/text-field {:text new-id :prompt "new id to commit as"
                              :on-text-changed {:event/type :set-transform-new-id}})
              (ui/button {:text "Commit as New Part" :on-action {:event/type :transform-commit}})]})
          (ui/label {:text (or message "")})
          (ui/button {:text "Close" :on-action {:event/type :close-transform}})]}}})))

;; ============================================================
;; Controller
;; ============================================================

(defn- pointer-in-parent
  "[x y] of a mouse event in the coordinates of the parent of the node it happened to (the pane a dot is
   in): a drag is reported to the dot it began on, wherever the pointer is."
  [^MouseEvent e]
  (let [p (.sceneToLocal (.getParent ^Node (.getSource e)) (.getSceneX e) (.getSceneY e))]
    [(.getX p) (.getY p)]))

(defn- handle-event
  [{:keys [event/type] :as event}]
  (case type
    :reset-param    (state/reset-param! (:id event) (:key event))
    :open-popup     (let [e (:fx/event event)]
                      (when (instance? MouseEvent e)
                        (state/open-popup! (:id event) (:key event)
                                           (- (.getScreenX ^MouseEvent e) 60) (+ (.getScreenY ^MouseEvent e) 14)
                                           (:keys event))))
    :close-popup    (state/close-popup! (:id event) (:key event))
    :env-select     (state/env-select! (:id event) (:key event) (:idx event))
    :env-drag       (let [[x y] (pointer-in-parent (:fx/event event))]
                      (state/env-move! (:id event) (:key event) (:idx event) (:geometry event) x y))
    :env-add        (let [^MouseEvent e (:fx/event event)]
                      (when (and (= 2 (.getClickCount e)) (not (instance? Circle (.getTarget e))))
                        (state/env-add! (:id event) (:key event) editor-geometry (.getX e) (.getY e))))
    :env-remove     (state/env-remove! (:id event) (:key event))
    :env-shape      (state/env-shape! (:id event) (:key event) (:ip event))
    :popup-key      (when (= KeyCode/ESCAPE (.getCode ^KeyEvent (:fx/event event)))
                      (state/close-popup! (:id event) (:key event)))
    :set-param      (state/set-param! (:id event) (:key event) (ui/slider-value event))
    :set-combo      (state/set-combo! (:id event) (:key event) (or (:value event) (:fx/event event)))
    :zoom-cycle     (state/zoom-cycle! (:id event) (:key event))
    :toggle-hot     (state/toggle-hot! (:id event))
    :toggle-unified (state/toggle-unified! (:id event))
    :toggle-collapsed (state/toggle-collapsed! (:id event))
    :toggle-theme   (state/toggle-theme!)
    :set-new-id     (state/set-new-id! (:fx/event event))
    :watch          (state/watch! (:new-id @state/*state))
    :unwatch        (state/unwatch! (:id event))
    :open-root      (state/open-root!)
    :close-root     (state/close-root!)
    :connect        (state/connect!)
    :play           (state/play!)
    :pause          (state/pause!)
    :resume         (state/resume!)
    :stop           (state/stop!)
    :abort          (state/abort!)
    :reset          (state/reset!)
    :start-record          (state/start-record!)
    :stop-record            (state/stop-record!)
    :set-record-instrument (state/set-record-instrument! (:fx/event event))
    :set-record-text       (state/set-record-text! (:fx/event event))
    :set-record-name       (state/set-record-name! (:fx/event event))
    :write-record           (state/write-record!)
    :toggle-record-auto-commit (state/toggle-record-auto-commit!)
    :refresh-midi-devices      (state/refresh-midi-devices!)
    :set-midi-device-substring (state/set-midi-device-substring! (:fx/event event))
    :toggle-midi-input         (state/toggle-midi-input!)
    :toggle-record-collapsed (state/toggle-record-collapsed!)
    :open-editor    (state/open-editor!)
    :close-editor   (state/close-editor!)
    :set-editor-text      (state/set-editor-text! (:fx/event event))
    :set-editor-load-path (state/set-editor-load-path! (:fx/event event))
    :editor-parse         (state/editor-parse!)
    :editor-load-file     (state/editor-load-file!)
    :editor-save          (editor-save! event)
    :editor-clear         (state/editor-clear!)
    :editor-browse-file   (browse-editor-load-file! event)
    :record-browse-file   (browse-record-save-file! event)
    :open-browser   (state/open-browser!)
    :close-browser  (state/close-browser!)
    :set-browser-query (state/set-browser-query! (:fx/event event))
    :browser-inspect    (state/browser-inspect!)
    :browser-watch                 (state/browser-watch!)
    :browser-add-to-play-builder   (state/browser-add-to-play-builder!)
    :open-play-builder  (state/open-play-builder!)
    :close-play-builder (state/close-play-builder!)
    :set-play-builder-query (state/set-play-builder-query! (:fx/event event))
    :play-builder-add          (state/play-builder-add-from-text!)
    :play-builder-remove       (state/play-builder-remove-from-text!)
    :play-builder-clear        (state/play-builder-clear!)
    :play-builder-toggle-mode  (state/toggle-play-builder-mode!)
    :set-play-builder-algo        (state/set-play-builder-algo! (:fx/event event))
    :play-builder-play            (state/play-builder-play!)
    :play-builder-play-add        (state/play-builder-play-add!)
    :set-play-builder-change-path (state/set-play-builder-change-path! (:fx/event event))
    :play-builder-play-change     (state/play-builder-play-change!)
    :open-wall   (state/open-wall!)
    :open-settings (settings/open-settings!)
    (:set-tree-param :set-tree-param-text)
    (state/set-tree-param! (:name event) (:key event) (ui/param-input event))
    :close-wall  (state/close-wall!)
    :set-wall-assign-path  (state/set-wall-assign-path! (:fx/event event))
    :set-wall-assign-algo  (state/set-wall-assign-algo! (:fx/event event))
    :wall-assign              (state/wall-assign!)
    :open-conductor   (state/open-conductor!)
    :close-conductor  (state/close-conductor!)
    :set-conductor-trigger-id   (state/set-conductor-trigger-id! (:fx/event event))
    :set-conductor-trigger-args (state/set-conductor-trigger-args! (:fx/event event))
    :conductor-trigger            (state/conductor-trigger!)
    :set-conductor-schedule-id        (state/set-conductor-schedule-id! (:fx/event event))
    :toggle-conductor-schedule-phase  (state/toggle-conductor-schedule-phase!)
    :set-conductor-schedule-action-id (state/set-conductor-schedule-action-id! (:fx/event event))
    :conductor-schedule            (state/conductor-schedule!)
    :conductor-unschedule          (state/conductor-unschedule!)
    :set-conductor-tx-id     (state/set-conductor-tx-id! (:fx/event event))
    :toggle-conductor-tx-phase (state/toggle-conductor-tx-phase!)
    :conductor-schedule-tx          (state/conductor-schedule-tx!)
    :conductor-unschedule-repeating (state/conductor-unschedule-repeating!)
    :assist          (state/assist!)
    :close-assist    (state/close-assist!)
    :open-persistence  (state/open-persistence!)
    :close-persistence (state/close-persistence!)
    :set-persistence-write-path (state/set-persistence-write-path! (:fx/event event))
    :set-persistence-load-path  (state/set-persistence-load-path! (:fx/event event))
    :browse-persistence-write-path (browse-persistence-write-path! event)
    :browse-persistence-load-path  (browse-persistence-load-path! event)
    :persistence-write            (state/persistence-write!)
    :persistence-load              (state/persistence-load!)
    :persistence-persist-session   (state/persistence-persist-session!)
    :persistence-restore-session   (state/persistence-restore-session!)
    :open-transform   (state/open-transform!)
    :close-transform  (state/close-transform!)
    :set-transform-source-id (state/set-transform-source-id! (:fx/event event))
    :set-transform-name      (state/set-transform-name! (:fx/event event))
    :set-transform-params    (state/set-transform-params! (:fx/event event))
    :set-transform-new-id    (state/set-transform-new-id! (:fx/event event))
    :transform-preview          (state/transform-preview!)
    :transform-commit           (state/transform-commit!)))

;; ============================================================
;; Renderers + dynamic context-window mounting
;; ============================================================

(defn- mk-renderer
  [desc-fn]
  (fx/create-renderer
    :middleware (fx/wrap-map-desc (fn [state] (assoc state :fx/type desc-fn)))
    :opts {:fx.opt/map-event-handler handle-event}))

(def ^:private state-renderer (mk-renderer state-view))
(def ^:private root-renderer (mk-renderer root-view))
(def ^:private editor-renderer (mk-renderer editor-view))
(def ^:private browser-renderer (mk-renderer browser-view))
(def ^:private play-builder-renderer (mk-renderer play-builder-view))
(def ^:private wall-renderer (mk-renderer wall-view))
(def ^:private conductor-renderer (mk-renderer conductor-view))
(def ^:private assist-renderer (mk-renderer assist-view))
(def ^:private persistence-renderer (mk-renderer persistence-view))
(def ^:private transform-renderer (mk-renderer transform-view))

;; id -> mounted renderer for that id's own context window -- tracked
;; so sync-context-windows! knows what to unmount when an id leaves
;; :watched. defonce (not def) so reloading this ns doesn't orphan
;; already-mounted renderers.
(defonce ^:private context-renderers (atom {}))

(defn- watched-context-ids
  [state]
  (disj (set (keys (:watched state))) :ROOT))

(defn- sync-context-windows!
  [_key _ref old-state new-state]
  (let [old-ids (watched-context-ids old-state)
        new-ids (watched-context-ids new-state)]
    (doseq [id (set/difference new-ids old-ids)]
      (let [r (mk-renderer (context-view id))]
        (swap! context-renderers assoc id r)
        (fx/mount-renderer state/*state r)))
    (doseq [id (set/difference old-ids new-ids)]
      (when-let [r (get @context-renderers id)]
        (fx/unmount-renderer state/*state r)
        (swap! context-renderers dissoc id)))))

;; [id key] -> mounted renderer of that key's editor window, as context-renderers are.
(defonce ^:private popup-renderers (atom {}))

(defn- sync-popup-windows!
  [_key _ref old-state new-state]
  (let [old-ks (set (keys (:popups old-state)))
        new-ks (set (keys (:popups new-state)))]
    (doseq [[id key :as k] (set/difference new-ks old-ks)]
      (let [{:keys [x y keys]} (get-in new-state [:popups k])
            r (mk-renderer (popup-view id key keys x y))]
        (swap! popup-renderers assoc k r)
        (fx/mount-renderer state/*state r)))
    (doseq [k (set/difference old-ks new-ks)]
      (when-let [r (get @popup-renderers k)]
        (fx/unmount-renderer state/*state r)
        (swap! popup-renderers dissoc k)))))

(defn launch!
  "Start the GUI: the state window (always open), watch for
   :open-root/:watch/:unwatch to open/close the root and per-container
   context windows. Idempotent -- calling it again while already
   running just re-renders (and re-themes, if theme differs), it
   doesn't double-mount.
   theme is :dark (default) or :light -- see musics.gui.theme -- applied
   to every window's Scene; also switchable live from the state
   window's own toggle button, or (musics.gui.state/set-theme! theme)."
  ([] (launch! :dark))
  ([theme]
   (state/set-theme! theme)
   (fx/mount-renderer state/*state state-renderer)
   (fx/mount-renderer state/*state root-renderer)
   (fx/mount-renderer state/*state editor-renderer)
   (fx/mount-renderer state/*state browser-renderer)
   (fx/mount-renderer state/*state play-builder-renderer)
   (fx/mount-renderer state/*state wall-renderer)
   (fx/mount-renderer state/*state conductor-renderer)
   (fx/mount-renderer state/*state assist-renderer)
   (fx/mount-renderer state/*state persistence-renderer)
   (fx/mount-renderer state/*state transform-renderer)
   (add-watch state/*state ::context-windows sync-context-windows!)
   (add-watch state/*state ::popup-windows sync-popup-windows!)
   (sync-context-windows! ::context-windows state/*state {:watched {}} @state/*state)
   (state/start-voice-poll!)
   (state/start-browser-sync!)
   (state/start-wall-sync!)
   (state/start-conductor-sync!)
   nil))

(defn -main
  [& args]
  (launch! (if-let [t (first args)] (keyword t) :dark)))
