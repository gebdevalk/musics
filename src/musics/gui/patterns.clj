(ns musics.gui.patterns
  "The pattern window: a drum pattern as a grid, a row for each drum, named in full, in the order of the MIDI keys,
   a cell for each sixteenth note. A click on a cell goes to its next state (off, hit, accent, marcato,
   ghost, off) and sounds it; Play plays the pattern (round and round while Loop is on) and a playhead shows
   where it is; a drum is added or taken away at the bottom, a pattern made or picked at the top.

   The pattern is a part of the repo (a :PATTERN node, musics.pattern), edited in place: every click
   commits the changed node, so what the window shows is what is stored, and what mu says (`R!` of the
   same name) shows up here too (start-sync!). While the window plays it, a change is heard from the next
   pass.

   Built as data, with no cljfx.api (a namespace that loads it opens the toolkit, and needs a display,
   which the CI has not): musics.gui.core puts `stage` on the screen, the tests read it."
  (:require [clojure.string :as str]
            [musics.common.music-data :as data]
            [musics.compose :as compose]
            [musics.domain :as d]
            [musics.domain.context :as c]
            [musics.engine :as engine]
            [musics.gui.components :as ui]
            [musics.gui.state :as state]
            [musics.gui.theme :as theme]
            [musics.mu.material :as mt]
            [musics.mu.print :as pr]
            [musics.mu.value :as v]
            [musics.pattern :as p]
            [musics.repo :as repo]))

;; ============================================================
;; The window's own state, in the GUI's one state atom under :pattern-win
;; ============================================================

(def initial
  {:open? false :id nil :node nil :loop? true
   :playing? false :playhead nil :tempo 100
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

(declare voices reached)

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
    (put! :id k :node (repo/current k) :message "" :playhead nil :playing? (contains? @voices k))
    (reset! reached clojure.lang.PersistentQueue/EMPTY)))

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
          (put! :id id :node (repo/current id) :message "" :new-id ""))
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
;; Tempo: how fast the window plays, no part of any pattern
;; ============================================================

(defonce ^{:doc "The context the window plays its patterns under; the voice reads it as it goes."}
  tempo-context (c/context))

(def ^:private tempo-id :patternwindowtempo)

(defn tempo-material
  "The window's tempo as a context to play under, set to bpm."
  [bpm]
  (c/ctx-append tempo-context "Tempo" 0 bpm :fixed)
  (v/->Material tempo-id {tempo-id {:type :CONTEXT :id tempo-id :context tempo-context :children []}}))

(defn set-tempo!
  "The tempo (quarter notes a minute) the window plays at: heard at once, stored in no pattern."
  [bpm]
  (let [bpm (long (Math/round (double bpm)))]
    (tempo-material bpm)
    (put! :tempo bpm))
  nil)

;; ============================================================
;; Playing and the playhead
;; ============================================================

(defn latency-secs
  "The audio output's delay in seconds, from the window's latency field (milliseconds); 0 for a field that is no number."
  [w]
  (let [ms (try (Double/parseDouble (str/trim (str (:latency w)))) (catch NumberFormatException _ 0.0))]
    (/ (max 0.0 ms) 1000.0)))

(defonce ^{:doc "[cell at-ns] for each cell the engine has reached that the playhead has not shown yet."}
  reached (atom clojure.lang.PersistentQueue/EMPTY))

(defonce ^{:doc "The patterns the window plays, id -> {:per cells-in-a-measure :origin ns-it-starts-at
   :last [cell at-ns] the last cell the engine reached :gone ns-it-was-found-ended}."}
  voices (atom {}))

(defn hear!
  "A cell the engine reports (musics.engine/on-cell): where that pattern is, and for the shown one a
   cell for the playhead."
  [{:keys [id cell at]}]
  (swap! voices #(if (contains? % id) (assoc-in % [id :last] [cell at]) %))
  (when (= id (:id (win)))
    (swap! reached conj [cell at])))

(defn next-bar
  "When (ns) the playing voice v is at its next bar line, now-ns being now and a cell cell-ns long:
   its start when it has not got there yet, else counted on from the last cell it reached."
  [{:keys [per origin] [cell at] :last} now-ns cell-ns]
  (if cell
    (let [bar (* per cell-ns)]
      (loop [t (+ at (* (- per (mod cell per)) cell-ns))]
        (if (< t now-ns) (recur (+ t bar)) t)))
    (max origin now-ns)))

(defn join-at
  "When a pattern started at now-ns has to start to be on the bar with what the window plays already
   (playing: voices' values but its own), at bpm; nil for at once, nothing playing."
  [playing now-ns bpm]
  (when-let [v (first (sort-by :origin playing))]
    (next-bar v now-ns (long (/ 15e9 bpm)))))

(defn heard
  "[i left] at now-ns (System/nanoTime) with the sound latency-secs behind the engine: the last cell
   of queue q to have reached the ear, or nil when none has since the last look, and what is left."
  [q now-ns latency-secs]
  (let [limit (- now-ns (long (* latency-secs 1e9)))]
    (loop [q q i nil]
      (if-let [[cell at] (peek q)]
        (if (<= at limit)
          (recur (pop q) cell)
          [i q])
        [i q]))))

(defn- show-heard! [latency]
  (let [now (System/nanoTime)
        q   @reached
        [i left] (heard q now latency)]
    (when i
      (swap! reached (fn [cur] (nth (iterate pop cur) (- (count q) (count left)))))
      (put! :playhead i))))

(defonce ^:private timer-running? (atom false))

(defn- follow!
  "One look at what the window plays: a voice that has ended is dropped once its sound has reached
   the ear too, and the window shows whether the shown pattern is playing, and where."
  []
  (let [now (System/nanoTime)
        latency (latency-secs (win))]
    (doseq [[id {:keys [origin gone]}] @voices]
      (cond
        (or (engine/voice-at id) (< now (+ origin 500000000))) (swap! voices update id dissoc :gone)
        (nil? gone) (swap! voices assoc-in [id :gone] now)
        (> (/ (- now gone) 1e9) latency) (swap! voices dissoc id)))
    (show-heard! latency)
    (if (contains? @voices (:id (win)))
      (when-not (:playing? (win)) (put! :playing? true))
      (when (or (:playing? (win)) (:playhead (win)))
        (put! :playing? false :playhead nil)))))

(defn- start-timer!
  "Follow what the window plays for as long as it plays anything."
  []
  (when (compare-and-set! timer-running? false true)
    (future
      (try
        (while (seq @voices)
          (follow!)
          (Thread/sleep 15))
        (follow!)
        (finally
          (reset! timer-running? false)
          ;; one started while this was ending
          (when (seq @voices) (start-timer!)))))))

(defn pass-source
  "The shown pattern as a voice that is asked for its next pass at the end of each: the pattern as it
   is stored then, for the first pass and as long as Loop is on."
  [id]
  (compose/source (fn [onset _]
                    (when (or (zero? onset) (:loop? (win)))
                      (repo/current id)))))

(defn play!
  "Play the shown pattern, round and round while Loop is on, as the voice of its own name. With other
   patterns of the window playing it starts on their next bar line, else at once. Loop and the cells
   can be changed while it plays: both count from the next pass."
  []
  (let [{:keys [id tempo]} (win)]
    (if-not (and id (current-node))
      (say! "no pattern picked")
      (try
        ;; listening before it starts, so its first cell is not missed
        (reset! reached clojure.lang.PersistentQueue/EMPTY)
        (reset! engine/on-cell hear!)
        (let [now (System/nanoTime)
              others (vals (dissoc (into {} (filter #(engine/voice-at (key %))) @voices) id))
              waiting (for [[k v] @voices :when (and (not= k id) (< now (:origin v)))] v)
              at (join-at (distinct (concat others waiting)) now tempo)]
          (swap! voices assoc id {:per (p/cells-per-measure (p/meter-map (current-node))) :origin (or at now)})
          (mt/play-source! (pass-source id) (mt/fetch id) id (tempo-material tempo) at))
        (put! :playing? true :playhead nil :message "")
        (start-timer!)
        (catch Exception e (say! (str "can't play: " (ex-message e))))))
    nil))

(defn stop! []
  (when-let [id (:id (win))]
    (swap! voices dissoc id)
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
        (ui/toggle-button {:text (if loop? "Looping" "Loop") :selected? loop? :on-action {:event/type :pattern-loop}})
        (ui/button {:text "Save..." :disabled? (nil? node) :tooltip "write the pattern to a .mus file"
                    :on-action {:event/type :pattern-save}})
        {:fx/type :label :text "latency ms"}
        (assoc (ui/text-field {:text latency :prompt "ms" :on-text-changed {:event/type :pattern-field :key :latency}})
               :pref-width 50
               :tooltip {:fx/type :tooltip :text "the delay of the sound after the playhead: the audio output's, the playhead waits this long"})
        {:fx/type :label :text "tempo"}
        {:fx/type :slider
         :min (:min tempo-range) :max (:max tempo-range)
         :value (double tempo)
         :min-width 200 :pref-width 200
         :on-value-changed {:event/type :pattern-tempo}}
        {:fx/type :label :min-width 30 :text (str tempo)}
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
