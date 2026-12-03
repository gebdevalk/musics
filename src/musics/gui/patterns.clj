(ns musics.gui.patterns
  "The pattern window: a drum pattern as a grid, a row for each drum, named in full, in the order of the MIDI keys,
   a cell for each sixteenth note. A click on a cell goes to its next state (off, hit, accent, marcato,
   ghost, off) and sounds it; Play plays the pattern (round and round with Loop) and a playhead shows
   where it is; a drum is added or taken away at the bottom, a pattern made or picked at the top.

   The pattern is a part of the repo (a :PATTERN node, musics.pattern), edited in place: every click
   commits the changed node, so what the window shows is what is stored, and what mu says (`R!` of the
   same name) shows up here too (start-sync!). A voice already playing has its own snapshot of the
   repo, so a change is heard from the next Play, as for any music.

   Built as data, with no cljfx.api (a namespace that loads it opens the toolkit, and needs a display,
   which the CI has not): musics.gui.core puts `stage` on the screen, the tests read it."
  (:require [clojure.string :as str]
            [musics.common.music-data :as data]
            [musics.domain :as d]
            [musics.domain.context :as c]
            [musics.gui.components :as ui]
            [musics.gui.state :as state]
            [musics.gui.theme :as theme]
            [musics.mu.material :as mt]
            [musics.mu.print :as pr]
            [musics.pattern :as p]
            [musics.repo :as repo]))

;; ============================================================
;; The window's own state, in the GUI's one state atom under :pattern-win
;; ============================================================

(def initial
  {:open? false :id nil :node nil :loop? true
   :playing? false :playhead nil :tempo nil :start nil :pass-secs nil
   :latency "250" :message "" :new-id "" :new-meter "4/4" :new-measures "1" :drum "Bass Drum 1"})

(defn win
  "The window's state."
  ([] (win @state/*state))
  ([s] (merge initial (:pattern-win s))))

(defn- put! [& kvs]
  (swap! state/*state update :pattern-win #(apply assoc (merge initial %) kvs))
  nil)

(defn- say! [msg] (put! :message msg))

(def tempo-range (data/quantities :tempo))

(defn tempo-of
  "The tempo of pattern node n: the one set on its own context, else the default."
  [n]
  (or (some-> (:context n) (as-> ctx (c/ctx-value-chain [ctx] "Tempo" 0)))
      (:default tempo-range)))

(defn stored-ids
  "The names of the patterns in the repo, sorted."
  []
  (vec (sort (for [[id n] @(repo/registry) :when (and (keyword? id) (d/pattern? n))] (name id)))))

(defn open! [] (put! :open? true))
(defn close! [] (put! :open? false))

(defn select!
  "The pattern named id (a string or keyword) shown."
  [id]
  (let [k (keyword (name id))]
    (put! :id k :node (repo/current k) :message "" :tempo (tempo-of (repo/current k)))))

(defn refresh!
  "Read the shown pattern again from the repo (it was changed from elsewhere)."
  []
  (when-let [id (:id (win))]
    (let [n (repo/current id)]
      (when-not (identical? n (:node (win)))
        (put! :node n))))
  nil)

(defn start-sync!
  "Keep the window's pattern as the repo has it."
  []
  (add-watch (repo/registry) ::pattern-window (fn [_ _ _ _] (refresh!)))
  nil)

;; ============================================================
;; Editing: every change is committed to the repo
;; ============================================================

(defn- current-node []
  (let [{:keys [id]} (win)]
    (when id (repo/current id))))

(defn- edit!
  "The shown pattern changed by f, committed; an error is said in the window, not thrown."
  [f]
  (if-let [n (current-node)]
    (try (let [n' (f n)]
           (repo/commit-node! (:id n) n')
           (put! :node n' :message ""))
         (catch clojure.lang.ExceptionInfo e (say! (ex-message e))))
    (say! "no pattern picked: pick one or make a new one"))
  nil)

(defn new!
  "A new empty pattern of the new id, meter and measures the fields hold, stored and shown."
  []
  (let [{:keys [new-id new-meter new-measures]} (win)
        id (keyword (str/trim new-id))]
    (cond
      (str/blank? new-id) (say! "give the new pattern a name")
      (not (re-matches #"[a-zA-Z][a-zA-Z0-9_]*" (str/trim new-id)))
      (say! "a name is letters, digits and _, starting with a letter (so the saved text reads back)")
      (some? (repo/current id)) (say! (str (name id) " is stored already"))
      :else
      (try
        (let [pat  (p/pattern new-meter (or (parse-long (str/trim new-measures)) (throw (ex-info "the measures are a whole number" {}))))
              node (d/pattern-node id nil pat)]
          (repo/commit-node! id node)
          (put! :id id :node (repo/current id) :message "" :new-id "" :tempo (:default tempo-range)))
        (catch clojure.lang.ExceptionInfo e (say! (ex-message e)))
        (catch IllegalArgumentException _ (say! (str "no meter: " new-meter " (4/4, 7/8, 223)")))))
    nil))

(defn cycle-cell!
  "Cell i of drum k to its next state."
  [k i]
  (edit! #(p/cycle-pattern-cell % k i)))

(defn add-track!
  "A row for the drum the field holds (a name, short name or key)."
  []
  (let [drum (str/trim (:drum (win)))]
    (edit! #(p/add-track % (if (re-matches #"\d+" drum) (parse-long drum) drum)))))

(defn remove-track! [k] (edit! #(p/remove-track % k)))

(defn set-field! [k x] (put! k x))

;; ============================================================
;; Saving
;; ============================================================

(defn pattern-text
  "The shown pattern as the musics text that reads back as it (X{ name: … }), or nil when none is picked."
  []
  (when-let [id (:id (win))]
    (when (repo/current id) (pr/show (mt/fetch id)))))

(defn save-to!
  "Write the shown pattern to path as a .mus file: `\"path\" load` in mu, or the Editor's Load, reads it back."
  [path]
  (if-let [text (pattern-text)]
    (try (spit path (str text "\n")) (say! (str "saved " path))
         (catch java.io.IOException e (say! (str "can't save: " (ex-message e)))))
    (say! "no pattern picked"))
  nil)

;; ============================================================
;; Tempo
;; ============================================================

(defn pass-seconds
  "How long one pass of pattern node n lasts, in seconds, at its tempo (a tempo set around the pattern,
   not on it, is not followed by the playhead)."
  [n]
  (* (/ (:length n) 16) 4 (/ 60.0 (tempo-of n))))

(defn set-tempo!
  "Set the shown pattern's own tempo (quarter notes a minute) on its context: heard at once, and kept
   with the pattern in the session. A playing pattern's playhead keeps its place in the pass."
  [bpm]
  (if-let [n (current-node)]
    (let [bpm (long (Math/round (double bpm)))
          {:keys [playing? start]} (win)
          old (tempo-of n)]
      (c/ctx-append (:context n) "Tempo" 0 bpm :fixed)
      (when playing?
        (let [now (System/nanoTime)]
          (put! :start (- now (long (* (- now start) (/ old (double bpm))))) :pass-secs (pass-seconds n))))
      (put! :tempo bpm))
    (say! "no pattern picked"))
  nil)

;; ============================================================
;; Playing and the playhead
;; ============================================================

(defn latency-secs
  "The audio output's delay in seconds, from the window's latency field (milliseconds); 0 for a field that is no number."
  [w]
  (let [ms (try (Double/parseDouble (str/trim (str (:latency w)))) (catch NumberFormatException _ 0.0))]
    (/ (max 0.0 ms) 1000.0)))

(defn playhead-index
  "The cell the playhead is at, elapsed seconds after the start of a pass of pass-secs and length cells;
   round and round when looping, nil before the start (elapsed negative) and once a pass that is not
   looped is over."
  [elapsed pass-secs length loop?]
  (when (and pass-secs (pos? pass-secs) (pos? length) (>= elapsed 0))
    (cond
      (or loop? (< elapsed pass-secs))
      (min (dec length) (long (Math/floor (* length (/ (mod elapsed pass-secs) pass-secs)))))
      :else nil)))

(defonce ^:private timer-running? (atom false))

(defn- start-timer! []
  (when (compare-and-set! timer-running? false true)
    (future
      (try
        (loop []
          (let [{:keys [playing? start pass-secs node loop?] :as w} (win)]
            (when playing?
              (let [elapsed (- (/ (- (System/nanoTime) start) 1e9) (latency-secs w))
                    i       (playhead-index elapsed pass-secs (:length node 0) loop?)]
                (cond
                  i            (put! :playhead i)
                  (neg? elapsed) (put! :playhead nil)
                  :else        (put! :playing? false :playhead nil)))
              (Thread/sleep 40)
              (recur))))
        (finally (reset! timer-running? false))))))

(defn play!
  "Play the shown pattern, round and round when Loop is on, as the voice of its own name."
  []
  (let [{:keys [id loop?]} (win)]
    (if-not (and id (current-node))
      (say! "no pattern picked")
      (try
        (let [x (if loop? (mt/repetition (mt/fetch id) :infinite []) (mt/fetch id))
              secs (pass-seconds (current-node))]
          (mt/play! x nil false id)
          (put! :playing? true :start (System/nanoTime) :pass-secs secs :playhead 0 :message "")
          (start-timer!))
        (catch Exception e (say! (str "can't play: " (ex-message e))))))
    nil))

(defn stop! []
  (when-let [id (:id (win))]
    (try (mt/stop-voice! id) (catch Exception _ nil)))
  (put! :playing? false :playhead nil))

;; ============================================================
;; The view
;; ============================================================

(def cell-style
  "The look of each cell: a colour for each state, the character on it."
  {\. "-fx-background-color: #4a4a4a; -fx-text-fill: #8a8a8a;"
   \- "-fx-background-color: #5c7fa3; -fx-text-fill: white;"
   \x "-fx-background-color: #4f9d69; -fx-text-fill: white;"
   \> "-fx-background-color: #d99a2b; -fx-text-fill: white;"
   \^ "-fx-background-color: #cc4b45; -fx-text-fill: white;"})

(def ^:private cell-size 24)

(defn cell-button
  "One cell: its character on a coloured button, a white frame where the playhead is."
  [k i c playhead?]
  {:fx/type :button
   :text (str c)
   :min-width cell-size :pref-width cell-size :max-width cell-size
   :min-height cell-size :pref-height cell-size
   :padding {:fx/type :insets :top 0 :right 0 :bottom 0 :left 0}
   :style (str (cell-style c) " -fx-font-family: monospace; -fx-background-radius: 2;"
               (when playhead? " -fx-border-color: white; -fx-border-width: 2; -fx-border-radius: 2;"))
   :on-action {:event/type :pattern-cell :drum k :index i}})

(defn- chunks [n coll] (partition-all n coll))

(defn row-view
  "A drum's row: its name and a button to take it away, then its cells, a gap between beats and a wider
   one between measures."
  [node t playhead]
  (let [per-measure (p/cells-per-measure (p/meter-map node))
        k (:program t)
        cells (map-indexed vector (:values t))]
    {:fx/type :h-box :spacing 8 :alignment :center-left
     :children
     (into [{:fx/type :h-box :spacing 4 :alignment :center-left :min-width 170 :pref-width 170
             :children [(ui/button {:text "×" :tooltip (str "take away " (p/drum-name k))
                                    :on-action {:event/type :pattern-remove-track :drum k}})
                        {:fx/type :label :text (p/drum-name k)
                         :tooltip {:fx/type :tooltip :text (p/drum-abbr k)}}]}]
           (for [measure (chunks per-measure cells)]
             {:fx/type :h-box :spacing 8
              :children (vec (for [beat (chunks 4 measure)]
                               {:fx/type :h-box :spacing 1
                                :children (vec (for [[i c] beat] (cell-button k i c (= i playhead))))}))}))}))

(defn grid-view
  "The rows of the pattern from the top, in a scroll pane both ways."
  [node playhead]
  {:fx/type :scroll-pane
   :pref-height 360
   :content {:fx/type :v-box :spacing 2 :style "-fx-padding: 6;"
             :children (if (seq (p/tracks node))
                         (mapv #(row-view node % playhead) (p/ordered node))
                         [{:fx/type :label :text "no rows yet: add a drum below"}])}})

(defn drum-names
  "The drums a row can be added for: their full names, in the order of their MIDI keys (as the rows are)."
  []
  (mapv p/drum-name (sort (keys data/drums))))

(defn content
  "The window's contents for window state w."
  [{:keys [id node loop? playing? playhead message new-id new-meter new-measures drum latency tempo]}]
  {:fx/type :v-box :spacing 8 :style "-fx-padding: 8;"
   :children
   [(ui/button-row
      {:children
       [{:fx/type :label :text "pattern"}
        {:fx/type :combo-box :items (stored-ids) :value (when id (name id)) :pref-width 160
         :on-value-changed {:event/type :pattern-select}}
        (ui/text-field {:text new-id :prompt "new name" :on-text-changed {:event/type :pattern-field :key :new-id}
                        :on-action {:event/type :pattern-new}})
        (assoc (ui/text-field {:text new-meter :prompt "meter" :on-text-changed {:event/type :pattern-field :key :new-meter}})
               :pref-width 60)
        (assoc (ui/text-field {:text new-measures :prompt "measures" :on-text-changed {:event/type :pattern-field :key :new-measures}})
               :pref-width 50)
        (ui/button {:text "New" :tooltip "an empty pattern of this meter and number of measures"
                    :on-action {:event/type :pattern-new}})]})
    (ui/button-row
      {:children
       [(ui/button {:text (if playing? "Restart" "Play") :disabled? (nil? node) :on-action {:event/type :pattern-play}})
        (ui/button {:text "Stop" :disabled? (not playing?) :on-action {:event/type :pattern-stop}})
        (ui/toggle-button {:text "Loop" :selected? loop? :on-action {:event/type :pattern-loop}})
        {:fx/type :label :text "tempo"}
        {:fx/type :slider
         :min (:min tempo-range) :max (:max tempo-range)
         :value (double (or tempo (:default tempo-range)))
         :disable (nil? node)
         :min-width 200 :pref-width 200
         :on-value-changed {:event/type :pattern-tempo}}
        {:fx/type :label :min-width 30 :text (str (or tempo (:default tempo-range)))}
        (ui/button {:text "Save..." :disabled? (nil? node) :tooltip "write the pattern to a .mus file"
                    :on-action {:event/type :pattern-save}})
        {:fx/type :label :text "latency ms"}
        (assoc (ui/text-field {:text latency :prompt "ms" :on-text-changed {:event/type :pattern-field :key :latency}})
               :pref-width 50
               :tooltip {:fx/type :tooltip :text "the delay of the sound after the playhead: the audio output's, the playhead waits this long"})
        {:fx/type :label :text (or message "")}]})
    (if node
      (grid-view node playhead)
      {:fx/type :label :text "pick a pattern, or make a new one"})
    (ui/button-row
      {:children
       [{:fx/type :label :text "add a drum"}
        {:fx/type :combo-box :items (drum-names) :value drum :editable true :pref-width 180
         :on-value-changed {:event/type :pattern-field :key :drum}}
        (ui/button {:text "Add" :disabled? (nil? node) :on-action {:event/type :pattern-add-track}})]})]})

(defn stage
  "The pattern window, for the whole GUI state s."
  [s]
  (let [w (win s)]
    {:fx/type :stage
     :showing (boolean (:open? w))
     :title (str "Musics — Pattern" (when-let [id (:id w)] (str " " (name id))))
     :width 1060
     :height 560
     :on-close-request {:event/type :pattern-close}
     :scene {:fx/type :scene
             :stylesheets [(theme/stylesheet (:theme s))]
             :root (content w)}}))
