(ns musics.gui.state
  "The Model layer for the new GUI: a plain cljfx render-state atom
  (*state) whose :watched containers mirror real musics.repo containers'
  own Context envelopes, plus write-through functions that edit the
  REAL, live Context object directly (musics.domain.context/ctx-append),
  not just *state -- *state only exists because cljfx re-renders from
  a plain data snapshot, it is never the source of truth.

  This is deliberately last-write-wins, per the existing GUI vision
  (see the 'GUI real-time context vision' project note): a Context's
  envelope is exactly the same atom the live engine samples from at
  fire-time (musics.domain.resolve/resolve-event, via ctx-value-chain),
  so a slider edit here takes effect on already-playing material the
  next time the engine reads that key, with no separate sync step --
  PROVIDED that container is armed 'hot' (see toggle-hot!/hot?, ported
  from the original JavaFX GUI's green/red record-arm button): while
  cold, set-param!/set-combo! still update *state's preview (so the
  slider/dropdown itself is responsive) but never touch the real
  Context, letting you rehearse values before committing them live.
  zoom-cycle! is the other ported feature, a per-slider display-range-only
  concern with no Context interaction at all -- see its own docstring.

  Three more features ported from the same original JavaFX GUI, U/S/L,
  but reinterpreted: that GUI's model (in turn inherited from a Forth-
  hosted predecessor with no :PAR-shaped tree, just a fixed set of
  named voices) had U/S/L gang/collapse/label N per-VOICE sliders of
  ONE param. This app's :PAR makes the tree shape arbitrary, so there
  is no fixed voice axis to index sliders by -- the closest real
  analogue is the set of currently-WATCHED CONTEXT PATHS (container
  ids), so U/S/L here operate across THAT set instead:
    unified?     (U) -- see toggle-unified!/set-param!'s fanout
    collapsed?   (S) -- see toggle-collapsed! (musics.gui.core reads it)
  Each is a per-watched-id flag rather than global, so different
  windows can be ganged/collapsed independently.

  playing-ids/waiting-ids/start-voice-poll! are the other half of this
  turn's work: 'access to the actually playing voices and the
  committed voices that wait for activation'. musics.engine now
  keeps a live id -> voice-count registry (see that ns's own
  docstring); start-voice-poll! mirrors its playing-ids into *state's
  own :playing-ids every ~200ms rather than add-watch-ing the engine's
  :active-voices atom directly, since THAT atom's identity is rebuilt
  fresh on every (connect!) (a new engine map each time) -- a one-time
  add-watch wouldn't survive a reconnect the way a poll naturally does.
  waiting-ids is just musics.repo/root-children minus :playing-ids.

  :ROOT IS a valid, live-editable watch target, via a different write
  path than every other container (see set-param!): :ROOT's own
  values are grammar-guaranteed write-once ONLY from parsed musics
  text (TopElement excludes every construct that could reach it a
  second time -- see CLAUDE.md's 'ROOT read-only' section) -- that
  restriction is enforced by the grammar/walker, not by the Context
  object itself, which is exactly as mutable as any other. This GUI is
  the 'external actor' the 'GUI real-time context vision' project note
  already anticipated needing raw atom access for. context-root
  (musics.domain.context) stores each of ROOT's values BARE, never as a
  real Envelope (see that ns's own ValueSource comment -- there's
  never a second point to accommodate from parsed text), so editing it
  live is a direct swap! of the bare value, not a timed ctx-append."
  (:refer-clojure :exclude [reset!])
  (:require
    [clojure.edn :as edn]
    [clojure.string :as str]
    [musics.repo :as repo]
    [musics.registries :as reg]
    [musics.domain.context :as c]
    [musics.domain.resolve :as resolve]
    [musics.engine :as engine]
    [musics.assist :as assist]
    [musics.common.context-keys :as ck]
    [musics.common.music-elements :as el]
    [musics.gui.data :as data]
    [musics.gui.envelope :as envelope]
    [musics.input.midi-record :as rec]
    [musics.input.midi :as midi-in]
    [musics.mu.store :as store]
    [musics.compose :as compose]
    [musics.conductor :as conductor]
    [musics.domain :as d]
    [musics.persist :as persist]
    [musics.wall :as wall]
    [musics.algo.numeric.random :as rnd]
    [musics.mu.inputs :as inputs]))

(defn- humanize-label
  "accentDepth -> \"Accent Depth\", volume -> \"Volume\", Tempo -> \"Tempo\" --
   a readable slider label derived from a context key's own registered
   name, not a second hand-typed label per key."
  [kw]
  (let [n (name kw)
        spaced (str/replace n #"(?<=[a-z])(?=[A-Z])" " ")]
    (str (str/upper-case (subs spaced 0 1)) (subs spaced 1))))

(def ^:private combo-keys
  "Keys shown as a name dropdown (combo-specs), never a slider."
  #{:instrument :kit :accent :Key :Meter :accidentals})

(def ^:private off-at
  "Sliders whose one end switches the feature off, read out as \"off\"
   there: key -> that value."
  {:swing 0.5})

(def ^:private unused-keys
  "Keys the GUI leaves out for now: no slider. Take one out of this set
   to show it again (it lands under Other unless a group names it)."
  #{:timing})

(def param-specs
  "Context keys this GUI shows as a slider -- canonical key -> slider
   bounds/format, computed directly from musics.common.context-keys/context-keys
   (itself built from the SAME registration calls that give !key:
   instructions their bounds/defaults), not a hand-typed, independently
   maintained copy of those numbers -- exactly the kind of drift that
   let an earlier version of this list hardcode :volume's own bounds
   wrong (0-128 against the registry's real 0-100) in the first place.
   Every registered key with a real numeric :range that playback reads
   (musics.domain.resolve/played-keys) is included automatically -- a key
   nothing reads gets no slider, and gains one the moment resolve
   samples it, with no GUI-side change at all; its :scale (:log for tempo/ratios) is passed
   on to the slider -- EXCEPT
   the combo-keys, deliberately excluded: they get a name-based dropdown
   (see combo-specs) rather than a raw slider (:kit's 0-127).
   :label is derived from the key's own name (see humanize-label);
   :fmt is %.0f when the registered range is all-integer bounds, %.2f
   otherwise; :zoom-floor (a GUI-only interaction concern with no
   registry equivalent -- see zoom!) defaults to a sixteenth of the
   registered span: four zoom steps.
   Ordered :world keys first (Tempo/Delay/Reverb/Width -- reg!'s own
   :category, exactly the 'toplevel', uppercase-named group CLAUDE.md's
   Grammar section describes), then :leaf keys, alphabetically by name
   within each group -- a real sorted-map-by on each key's own
   registered :category, not an accident of ASCII (capital letters
   happening to sort before lowercase ones) that a differently-cased
   future key could quietly break."
  (let [registry     (ck/context-keys)
        category-of  #(:category (get registry %))
        rank         (fn [k] [(if (= :world (category-of k)) 0 1) (name k)])]
    (into (sorted-map-by #(compare (rank %1) (rank %2)))
          (for [[key {:keys [range scale default]}] registry
                :when (and range (not (combo-keys key)) (not (unused-keys key)) (resolve/played-keys key))]
            (let [[lo hi] range
                  lo (double lo)
                  hi (double hi)
                  integral? (and (integer? (first range)) (integer? (second range)))]
              [key {:label (humanize-label key)
                    :min lo
                    :max hi
                    :fmt (if integral? "%.0f" "%.2f")
                    :scale scale
                    :default (when (number? default) (double default))
                    :off (off-at key)
                    :zoom-floor (/ (- hi lo) 16.0)}])))))

(def ^:private tonics
  "A key's tonic as !K: spells it, chromatically, both spellings of a
   black key (D& for a major key, C# for a minor one)."
  ["C" "C#" "D&" "D" "D#" "E&" "E" "F" "F#" "G&" "G" "G#" "A&" "A" "A#" "B&" "B" "C&"])

(def ^:private scale-names
  "The scales a key takes, the common ones first."
  (let [first-ones ["major" "minor" "harmonic-minor" "melodic-minor" "dorian" "phrygian"
                    "lydian" "mixolydian" "aeolian" "locrian" "ionian"]]
    (into first-ones (sort (remove (set first-ones) (map name (keys el/scale-steps)))))))

(def ^:private meters
  "Meters offered; any other !M: spelling can be typed (7/8(2+2+3), 223)."
  ["4/4" "3/4" "2/4" "2/2" "6/8" "9/8" "12/8" "5/4" "5/8" "7/8"])

(defn- key-from
  "The Key a tonic and a scale name make, or nil."
  [tonic scale]
  (el/parse-key (str tonic "." scale)))

(def combo-specs
  "Categorical context keys this GUI shows as a name dropdown instead
   of a slider -- each backed by a REAL musics.gui.data lookup (which is
   itself backed by musics.common.music-data, see that ns's own docstring),
   never a GUI-side copy of instrument/dynamic names. Adding another
   picker is one more entry here, no other code changes needed.
   :volume's own named-dynamic picker (pp/mf/ff/...) used to live here
   too, dropped: it only ever reached the ~11 discrete values in
   musics.common.music-data/dynamics, while :volume's own param-specs slider
   already reaches every value in its real 0-100 range -- a strictly
   more restrictive alternative sitting right next to the slider that
   already subsumes it, not a second, independently useful control."
  {:instrument {:label "Instrument" :lookup data/instruments}
   :kit        {:label "Kit" :lookup data/kits}
   :accent     {:label "Accent" :lookup data/accents}
   ;; the key as two dropdowns, both writing the one :Key context value:
   ;; :read gives a control's name of the context's value, :write the
   ;; value of a name, given the other controls' names
   :key-tonic  {:label "Tonic" :ctx-key :Key :items tonics
                :read  #(some-> % :signature :display)
                :write (fn [t combos] (key-from t (:key-scale combos "major")))}
   :key-scale  {:label "Scale" :ctx-key :Key :items scale-names
                :read  #(some-> % :scale :name name)
                :write (fn [s combos] (key-from (:key-tonic combos "C") s))}
   :accidentals {:label "Accidentals" :switch "explicit" :items ["implied" "explicit"]
                 :read  #(name (or % :implied))
                 :write (fn [n _] (keyword n))}
   :Meter      {:label "Meter" :items meters :editable? true
                :read  #(some-> % el/meter->str)
                :write (fn [text _] (try (el/parse-meter-str (str/trim text)) (catch Exception _ nil)))}})

(def control-groups
  "The controls of a context window (and the root panel), by importance,
   under a heading each: [heading [item ...]]. An item is a control key,
   or a row of controls shown on one line, [\"Row label\"? key ...] (the
   label, when given, stands before the controls' own). A slider or a
   dropdown a later key gets that no group names lands under Other."
  (let [groups [["General" [:Tempo ["Key" :key-tonic :key-scale] :Meter :volume
                            :accidentals :panning :Reverb :Chorus :Vibrato :Expression :Echo :bend [:instrument :kit]]]
                ["Pedals"  [:Pedal :Sostenuto :Soft]]
                ["Sound"   [:Brightness :Resonance :Attack :Decay :Release]]
                ["Playing" [:articulation :transposition :octave :augment]]
                ["Feel"    [:accent :accentDepth :humanize :swing :swingUnit :groove]]]
        keys-of (fn [items] (mapcat #(if (vector? %) (remove string? %) [%]) items))
        placed (set (mapcat (comp keys-of second) groups))
        known  (fn [k] (or (contains? param-specs k) (contains? combo-specs k)))
        keep-known (fn [items]
                     (vec (keep #(if (vector? %)
                                   (let [ks (filter known (remove string? %))]
                                     (when (seq ks) (into (vec (filter string? %)) ks)))
                                   (when (known %) %))
                                items)))
        other  (remove placed (concat (keys param-specs) (keys combo-specs)))]
    (cond-> (vec (for [[h items] groups :let [items (keep-known items)] :when (seq items)] [h items]))
      (seq other) (conj ["Other" (vec other)]))))

(def *state
  (atom {:transport :stopped
         :new-id ""
         ;; :dark or :light -- see musics.gui.theme/stylesheet, applied to
         ;; every window's Scene. Set via mu's gui word -> launch!, or
         ;; live via set-theme!/a state-window toggle. Defaults to
         ;; :dark per the user's own request.
         :theme :dark
         ;; Whether the dedicated :ROOT window (see musics.gui.core) is
         ;; currently showing -- :ROOT stays in :watched once opened
         ;; (its values are cheap to keep around), this only toggles
         ;; that window's own visibility.
         :root-open? false
         ;; The state window itself: closing it only hides it, launch! shows it again.
         :state-open? false
         ;; {[id key] {:x :y :keys [key …]}}: the small editor windows open on a key of a watched id, where they
         ;; were asked for (screen coordinates). musics.gui.core mounts one window for each.
         :popups {}
         ;; Mirrored from musics.engine/playing-ids by
         ;; start-voice-poll! -- see ns docstring.
         :playing-ids #{}
         ;; id -> {:algo}, one entry per currently-playing id,
         ;; mirrored alongside :playing-ids by the same poll (see
         ;; voice-detail/start-voice-poll! below) -- the Voices panel's
         ;; own per-voice detail.
         :voice-details {}
         ;; Whether the Editor/Browser/Play Builder windows (see their
         ;; own sections below) are currently showing -- same toggle
         ;; pattern as :root-open?.
         :editor-open? false
         :browser-open? false
         :play-builder-open? false
         :wall-open? false
         ;; Editor panel -- write/parse musics text, which commits
         ;; immediately (see musics.mu.store/read!'s own docstring -- no
         ;; separate stage/commit step). :ids is whatever the most
         ;; recent parse introduced/changed, :message the panel's own
         ;; status/error seq. See the Editor section below.
         :editor {:text "" :load-path "" :ids nil :message nil}
         ;; Repo browser panel -- :ids is kept live-synced with
         ;; musics.repo's own registry (see start-browser-sync!, unlike
         ;; the engine's :voices/:playing-ids which must be polled --
         ;; see ns docstring). :selected-id addresses what :detail
         ;; (structure/ctx text, or :error) currently shows -- always
         ;; whatever's currently committed, there's no history to pin
         ;; a selection against.
         :browser {:ids [] :query "" :selected-id nil :detail {}}
         ;; Play Builder panel -- assembles a real play/play-add/
         ;; play-change Form from an ordered list of ids. :mode is
         ;; :seq ([] Form) or :par ((par ...) Form, via musics.compose/par
         ;; so a repeated id is legal here too, not just at the REPL).
         ;; :musics/algo/:change-path are free text, resolved only when an
         ;; action button actually fires.
         :play-builder {:ids [] :mode :seq :algo "" :query ""
                         :change-path "" :message nil}
         ;; Wall algorithms panel -- the algo registry is kept
         ;; live-synced via add-watch on musics.registries' own atom
         ;; (see start-wall-sync!, same
         ;; reasoning as the Browser panel's :ids above -- these are
         ;; stable defonce atoms, not rebuilt on reconnect the way
         ;; the engine's own :voices is). :assignments (the PREPARED
         ;; algo-assignments table) lives on the engine instead, so
         ;; it's polled alongside :playing-ids/:voice-details instead
         ;; (see start-voice-poll!). :algos-text is already a
         ;; pre-formatted display string (see refresh-wall!) rather
         ;; than raw maps, so the view layer has no formatting of its
         ;; own to do -- same reasoning musics.gui.state already applies
         ;; to the Browser panel's :structure/:ctx text.
         :wall {:algos-text "" :trees [] :assign-path "" :assign-algo ""
                :assignments {} :message nil}
         ;; Conductor / scheduling panel -- musics.conductor's action-
         ;; registry/schedule/repeating tables, all three live-synced
         ;; via add-watch (see start-conductor-sync!, same stable-
         ;; defonce-atom reasoning as the Wall panel's own).
         ;; Registering a brand NEW action isn't exposed here at all --
         ;; register-action! needs a real Clojure function, which has
         ;; no generic GUI representation; this panel only lists/triggers already-REPL-registered
         ;; actions and arms/disarms schedule entries against them.
         :conductor-open? false
         :conductor {:actions-text "" :scheduled-text "" :scheduled-repeating-text ""
                     :trigger-id "" :trigger-args ""
                     :schedule-id "" :schedule-phase "enter" :schedule-action-id ""
                     :tx-id "" :tx-phase "enter"
                     :message nil}
         ;; Assist popup -- musics.assist/explain's text, opened/refreshed
         ;; by the Assist button (see assist! below).
         :assist-open? false
         :assist {:text ""}
         ;; Persistence popup -- musics.persist's write/load (plain repo
         ;; material) and persist-session/restore-session (also mu's
         ;; words and bindings), previously REPL-only. Each op runs in a background future (see
         ;; run-persistence-op! below) since a full repo walk can be
         ;; non-trivial for a large session -- :busy? gates the panel's
         ;; own buttons meanwhile.
         :persistence-open? false
         :persistence {:write-path "" :load-path "" :busy? false :message nil}
         ;; record-midi's own panel state -- see start-record!/
         ;; write-record! below. :text is what the panel's text area
         ;; shows/edits; :recording? gates the Start button's own
         ;; label/disable state while a background future (see
         ;; start-record!) is blocked in musics.input.midi-record/open-record;
         ;; :collapsed? drives the panel's own ▾/▸ toggle (see
         ;; toggle-record-collapsed! and musics.gui.components/titled-panel).
         :record {:recording? false :text "" :name "" :instrument "" :collapsed? true
                  :auto-commit? false}
         ;; MIDI Input -- musics.input.midi's open-midi/close-midi/
         ;; list-midi-inputs (musics.input.midi), previously reachable only
         ;; by requiring that namespace directly (this record panel
         ;; itself already does, for musics.input.midi-record). :device-
         ;; substring matches a source's name/description as a case-
         ;; insensitive regexp (blank -> overtone's own GUI chooser);
         ;; :open? gates the panel's own Open/Close toggle button and
         ;; is deliberately separate from :record :recording? --
         ;; opening MIDI input (audible thru + event delivery) and
         ;; actually recording it to text are two different actions
         ;; now, where record-midi's own open-record used to require
         ;; a device to already be open with no GUI path to do that at
         ;; all (confirmed live: Start Recording would always fail
         ;; with \"No MIDI input open\" otherwise)."
         :midi-input {:devices-text "" :device-substring "" :open? false :message nil}
         ;; Transform workbench -- generative transforms
         ;; (times/transpose/invert/stretch/reverse/shuffle/tonal-*),
         ;; previously REPL-only. :last-result stashes Preview's own
         ;; already-computed material for Commit to reuse (NOT
         ;; recomputed -- some transforms, shuffle in particular,
         ;; aren't idempotent, so re-running the transform for Commit
         ;; could commit something different from what Preview showed).
         :transform-open? false
         :transform {:source-id "" :transform-name "" :params ""
                     :preview-text "" :new-id "" :last-result nil :message nil}
         ;; id -> {:params {canonical-key double} :combos {canonical-key display-name}
         ;;        :hot? bool :zoom {key {:min :max}}
         ;;        :unified? bool :collapsed? bool}
         ;; :params/:combos kept as two separate maps rather than one,
         ;; even for a key like :volume that appears in BOTH param-specs
         ;; (a raw fader) and combo-specs (a named-dynamic picker) -- a
         ;; single {key -> value} map couldn't hold both a double and
         ;; a display string under the same key at once.
         :watched (sorted-map)}))

(defn- container-context
  "The real, live Context for id (whatever's currently committed),
   :ROOT included, or nil if id doesn't resolve to a container at all."
  [id]
  (get-in @(repo/registry) [id :context]))

(defn- read-value
  [id key]
  (let [v (resolve/ctx-value id key 0)]
    (if (number? v) (double v) v)))

(defn- read-envelope
  "The points of id's own envelope of key, [[time value ip] …], when it has two or more points of
   numbers (a value that changes over time), else nil. The root's values are bare, never a curve."
  [id key]
  (when-let [ctx (container-context id)]
    (let [e (get @(:envelopes-atom ctx) (name (ck/canonical-key key)))]
      (when (instance? musics.domain.context.Envelope e)
        (let [pts (envelope/points e)]
          (when (and (> (count pts) 1) (envelope/numeric? pts)) pts))))))

(defn- read-combo
  "The display name for id's current value of key, per lookup's own
   :value->name -- falls back to lookup's first item if the raw value
   doesn't match any known name. A list of programs (!i:40,73, several
   instruments at once) shows its first; a number is matched as an int,
   anything else (accent's :metric, nil) as itself."
  [id key {:keys [lookup read ctx-key items]}]
  (let [v (resolve/ctx-value id (or ctx-key key) 0)
        v (if (sequential? v) (first v) v)]
    (if read
      (or (read v) (first items))
      (get (:value->name lookup) (if (number? v) (int v) v)
           (first (:items lookup))))))

(defn- write-value!
  "The one place that actually mutates a real Context: root? picks
   between :ROOT's bare-swap path and every other container's timed
   ctx-append path -- see set-param!'s own docstring for why each
   exists. Shared by set-param! (a raw slider write) and set-combo!
   (a picked-name write, already resolved to its real numeric value
   by the caller)."
  [ctx root? k value]
  (if root?
    (swap! (:envelopes-atom ctx) assoc (name k) value)
    (let [env (get @(:envelopes-atom ctx) (name k))
          time (if (instance? musics.domain.context.Envelope env)
                 (or (:time (last @(:points-atom env))) 0)
                 0)]
      (c/ctx-append ctx (name k) time value :fixed))))

(defn watch!
  "Start showing sliders/dropdowns for id-str's own context values
   (the keys in param-specs/combo-specs). :ROOT is a valid target --
   watching it edits the session-wide defaults everything else falls
   through to (see set-param!). No-op (prints why) if id-str is blank
   or doesn't resolve to a real container.
   If id is ALREADY watched, this only clears the input field --
   re-reading fresh values would also silently reset that container's
   own :hot?/:zoom state (e.g. every time open-root! re-ensures :ROOT
   is watched), which is surprising for a window that's just sitting
   open."
  [id-str]
  (when (seq (str/trim id-str))
    (let [id (keyword (str/trim id-str))]
      (cond
        (contains? (:watched @*state) id)
        (swap! *state assoc :new-id "")

        (container-context id)
        (swap! *state
               (fn [s]
                 (-> s
                     (assoc-in [:watched id]
                               {:hot? false
                                :zoom {}
                                :unified? false
                                :collapsed? false
                                ;; key -> [[time value ip] …] of the keys that change over time, to draw
                                :envelopes (into {} (keep (fn [[k _]] (when-let [p (read-envelope id k)] [k p])) param-specs))
                                :params (into {} (for [[k _] param-specs] [k (read-value id k)]))
                                :combos (into {} (for [[k spec] combo-specs] [k (read-combo id k spec)]))})
                     (assoc :new-id ""))))

        :else
        (println "[gui] Not a watchable container:" id-str))))
  nil)

(defn- drop-popups
  "s without the editor windows of id."
  [s id]
  (update s :popups #(into {} (remove (fn [[[pid _] _]] (= pid id))) %)))

(defn open-popup!
  "Open the small editor of key on id, at screen position x y (a window already open for it stays
   where it is). ks are the keys of the row it was opened from, [key] for a row of one."
  [id key x y ks]
  (swap! *state
         (fn [s]
           (if (contains? (:popups s) [id key])
             s
             (let [pts (get-in s [:watched id :envelopes key])]
               (assoc-in s [:popups [id key]]
                         (cond-> {:x x :y y :keys (vec (or (seq ks) [key]))}
                           ;; the editor of a curve: a time span fixed while it is open, so that
                           ;; dragging a point does not move the picture under the pointer
                           pts (assoc :t-max (max 4 (* 2 (apply max (map first pts)))) :selected nil)))))))
  nil)

(defn close-popup! [id key]
  (swap! *state update :popups dissoc [id key])
  nil)

(defn unwatch!
  [id]
  (swap! *state #(-> % (update :watched dissoc id) (drop-popups id)))
  nil)

(defn open-state!
  "Show the state window."
  []
  (swap! *state assoc :state-open? true)
  nil)

(defn close-state!
  []
  (swap! *state assoc :state-open? false)
  nil)

(defn open-root!
  "Show the dedicated :ROOT window -- watches :ROOT first if it isn't
   already (idempotent, see watch!)."
  []
  (watch! "ROOT")
  (swap! *state assoc :root-open? true)
  nil)

(defn close-root!
  []
  (swap! *state #(-> % (assoc :root-open? false) (drop-popups :ROOT)))
  nil)

(defn set-new-id!
  [s]
  (swap! *state assoc :new-id s)
  nil)

(defn set-theme!
  "Switch every window's stylesheet -- theme is :dark or :light (see
   musics.gui.theme/stylesheet)."
  [theme]
  (swap! *state assoc :theme theme)
  nil)

(defn toggle-theme!
  []
  (set-theme! (if (= :dark (:theme @*state)) :light :dark)))

(defn- hot?
  "Is id armed: its window's HOT button (the root panel's too) says so. A write is heard when it is."
  [id]
  (boolean (get-in @*state [:watched id :hot?])))

(defn- apply-param!
  "The actual per-id write: *state preview always, real Context only
   while id is hot. No fanout -- see set-param! for the unified? group
   broadcast, which calls this directly (once per group member) rather
   than recursing back through set-param! itself, to avoid a unified
   member's own fanout cascading into every other member repeatedly."
  [id key value]
  (when (hot? id)
    (when-let [ctx (container-context id)]
      (write-value! ctx (= id :ROOT) (ck/canonical-key key) value)))
  (swap! *state assoc-in [:watched id :params key] value))

(defn- apply-combo!
  "A picked (or typed) name, written as the value it stands for: a
   lookup's, or what the spec's :write makes of it and the other
   controls' names (the key's tonic and scale, both one :Key). A name
   that makes no value (a meter that doesn't read) changes nothing."
  [id key display-name]
  (when-let [{:keys [lookup write ctx-key]} (get combo-specs key)]
    (let [combos (assoc (get-in @*state [:watched id :combos]) key display-name)
          value  (if write
                   (write display-name combos)
                   (get (:name->value lookup) display-name ::none))]
      (when-not (or (nil? display-name) (= ::none value) (and write (nil? value)))
        (when (hot? id)
          (when-let [ctx (container-context id)]
            (write-value! ctx (= id :ROOT) (ck/canonical-key (or ctx-key key)) value)))
        (swap! *state assoc-in [:watched id :combos key] display-name)))))

(defn- unified-peers
  "Every OTHER watched id that's also unified? and also exposes key --
   see toggle-unified!/set-param!'s own docstring for why this is the
   context-path analogue of the original per-voice 'U' gang control."
  [id key entry-key]
  (for [[other-id entry] (:watched @*state)
        :when (and (not= other-id id)
                   (:unified? entry)
                   (contains? (get entry entry-key) key))]
    other-id))

(defn set-param!
  "Update *state's preview value for key on id -- always, so a slider
   drag is responsive even while cold -- and, only while id is HOT
   (see toggle-hot!), also write value onto its REAL Context
   (canonicalized the same way an authored !key: instruction is, so
   this reads back under whatever alias set-param!/ctx-value are both
   called with).

   :ROOT takes a different path than every other container: its own
   values are always bare (never a real Envelope, see ns docstring),
   so this is a direct swap! of the bare value -- no time coordinate,
   no points, takes effect everywhere that falls through to :ROOT the
   instant it lands.

   Every other container writes at its own envelope's latest point
   time (or 0 if it has none yet) -- env-append replaces a same-instant
   point rather than adding a new one (see env-append's own docstring
   on ==), so repeated drags move ONE point rather than building up a
   new point per tick. Placing new points at chosen future beats to
   author a ramp from the GUI is not this function's job -- it only
   ever edits 'the current value'.

   If id is unified? (see toggle-unified!, the 'U' control), the SAME
   value also fans out to every other unified?+param-specs[key]-having
   watched id, each independently gated by ITS OWN hot? -- so dragging
   one member's Tempo slider moves every ganged member's Tempo slider
   together, but only the ones also armed hot actually sound the
   change, exactly mirroring the original per-voice U+R combination."
  [id key value]
  (apply-param! id key value)
  (doseq [peer (unified-peers id key :params)]
    (apply-param! peer key value))
  nil)

(defn set-combo!
  "Like set-param!, but for a combo-specs key: display-name is looked
   up against key's own musics.gui.data lookup (:name->value) to recover
   the real value BEFORE writing it through -- *state and the slider/
   combo-facing code never juggle raw MIDI program numbers or velocity
   values for these keys directly, only names. Also gated by hot?, and
   fanned out to unified? peers, exactly like set-param!."
  [id key display-name]
  (apply-combo! id key display-name)
  (doseq [peer (unified-peers id key :combos)]
    (apply-combo! peer key display-name))
  nil)

;; ---------------------------------------------------------------------------
;; The envelope editor: the points of a key that changes over time, moved, added, removed, given a
;; shape. The preview is [:watched id :envelopes key]; the real Context is written while id is hot.
;; ---------------------------------------------------------------------------

(defn- write-envelope!
  "Replace id's own envelope of key in its real Context by one of pts."
  [id key pts]
  (when-let [ctx (container-context id)]
    (swap! (:envelopes-atom ctx) assoc (name (ck/canonical-key key))
           (c/envelope-from (map (fn [[t v ip]] {:time t :value v :ip ip}) pts)))))

(defn- edit-envelope!
  "Make pts the points of key on id: the preview always, the Context while id is hot."
  [id key pts]
  (swap! *state assoc-in [:watched id :envelopes key] (vec pts))
  (when (hot? id) (write-envelope! id key pts)))

(defn- edit-opts [key]
  (let [{:keys [min max fmt]} (get param-specs key)]
    {:v-min min :v-max max :integral? (= "%.0f" fmt)}))

(defn envelope-bounds
  "The {:t-max :v-min :v-max} the editor of key on id is drawn in, fixed while its window is open."
  [id key]
  (let [{:keys [min max]} (get param-specs key)]
    {:t-max (get-in @*state [:popups [id key] :t-max] 4) :v-min min :v-max max}))

(defn env-select! [id key idx]
  (swap! *state assoc-in [:popups [id key] :selected] idx)
  nil)

(defn env-move!
  "Move point idx of key on id to pixel px py of the editor, laid out as geometry says."
  [id key idx geometry px py]
  (when-let [pts (get-in @*state [:watched id :envelopes key])]
    (let [[t v] (envelope/unlayout geometry (envelope-bounds id key) px py)]
      (edit-envelope! id key (envelope/move-point pts idx t v (edit-opts key)))))
  nil)

(defn env-add!
  "A new point at pixel px py of the editor, selected."
  [id key geometry px py]
  (when-let [pts (get-in @*state [:watched id :envelopes key])]
    (let [[t v]      (envelope/unlayout geometry (envelope-bounds id key) px py)
          [pts' idx] (envelope/insert-point pts t v (edit-opts key))]
      (when idx
        (edit-envelope! id key pts')
        (env-select! id key idx))))
  nil)

(defn env-remove!
  "Take away the selected point of key on id (never down to one)."
  [id key]
  (let [idx (get-in @*state [:popups [id key] :selected])
        pts (get-in @*state [:watched id :envelopes key])]
    (when (and idx pts (> (count pts) 2))
      (edit-envelope! id key (envelope/remove-point pts idx))
      (env-select! id key nil)))
  nil)

(defn env-shape!
  "The line that leaves the selected point of key on id takes shape ip."
  [id key ip]
  (let [idx (get-in @*state [:popups [id key] :selected])
        pts (get-in @*state [:watched id :envelopes key])]
    (when (and idx pts)
      (edit-envelope! id key (envelope/set-shape pts idx ip))))
  nil)

(defn toggle-hot!
  "Flip id's hot/cold arm state (see ns docstring: cold means slider/
   combo drags only update the *state preview; hot means they also
   write through to the real Context). Arming (cold -> hot) also
   immediately pushes every currently-PREVIEWED param/combo value
   through, same as the original JavaFX record-arm button did -- so
   values you dragged while cold aren't silently dropped the moment
   you arm."
  [id]
  (let [now-hot? (not (hot? id))]
    (swap! *state assoc-in [:watched id :hot?] now-hot?)
    (when now-hot?
      (when-let [ctx (container-context id)]
        (let [{:keys [params combos]} (get-in @*state [:watched id])]
          (doseq [[key value] params
                  :when (not (contains? (get-in @*state [:watched id :envelopes]) key))]
            (write-value! ctx (= id :ROOT) (ck/canonical-key key) value))
          ;; a value that changes over time goes as its curve: one value written at its last
          ;; point would be taken for the whole of it
          (doseq [[key pts] (get-in @*state [:watched id :envelopes])]
            (write-envelope! id key pts))
          (doseq [[key display-name] combos]
            (when-let [{:keys [lookup]} (get combo-specs key)]
              (when-let [value (get (:name->value lookup) display-name)]
                (write-value! ctx (= id :ROOT) (ck/canonical-key key) value))))))))
  nil)

(defn reset-param!
  "Set key on id back to its registered default (a click on its slider's
   label), as a drag to that value would."
  [id key]
  (when-let [d (:default (get param-specs key))]
    (set-param! id key d))
  nil)

(defn toggle-unified!
  "Flip id's membership in the unified? ('U') group -- see set-param!'s
   own docstring for the fanout this drives."
  [id]
  (swap! *state update-in [:watched id :unified?] not)
  nil)

(defn toggle-collapsed!
  "Flip id's collapsed? ('S', show/hide) flag -- musics.gui.core reads
   this to omit that window's slider/combo body, leaving just its
   title bar and hot/unified controls."
  [id]
  (swap! *state update-in [:watched id :collapsed?] not)
  nil)

(defn zoom-cycle!
  "The one zoom button ('Z') of an editor window, a cycle of four views of key's slider on id: the
   whole range, then a half, a quarter and an eighth of it, each around the value the slider has
   now, and the whole range again; each click is the next. A window of the range that would run past
   its end is slid back inside, so a value at an end (or outside the range) zooms as well as one in
   the middle, and every click changes the view. Display range only, never the real Context: it is
   [:watched id :zoom key] that the window reads instead of the spec's bounds when it is there."
  [id key]
  (let [{:keys [min max]} (get param-specs key)]
    (swap! *state
           (fn [s]
             (let [level (mod (inc (get-in s [:watched id :zoom-level key] 0)) 4)]
               (if (zero? level)
                 (-> s (update-in [:watched id :zoom] dissoc key)
                       (update-in [:watched id :zoom-level] dissoc key))
                 (let [value (get-in s [:watched id :params key] min)
                       width (/ (- max min) (Math/pow 2 level))
                       v     (clojure.core/max min (clojure.core/min max value))
                       lo    (clojure.core/max min (clojure.core/min (- v (/ width 2)) (- max width)))]
                   (-> s (assoc-in [:watched id :zoom key] {:min lo :max (+ lo width)})
                         (assoc-in [:watched id :zoom-level key] level))))))))
  nil)

;; ============================================================
;; Transport -- thin wrappers over musics.engine's transport.
;; Reset (musics/reset) wipes the ENTIRE session/history, not just
;; playback -- wired here because the user asked for it explicitly,
;; but it is genuinely destructive, unlike the other three.
;; ============================================================

(defn connect!
  "Open the MIDI receiver and warm up the engine explicitly -- play!
   would do this lazily on first use anyway, but a visible Connect
   step lets the warm-up burst happen ahead of a real Play click."
  []
  (engine/connect!)
  nil)

(defn play!
  "Play every currently-watched container id, in watch order. Wrapped
   into a single [] Form -- play's own single-Form call shape no longer
   accepts several top-level ids directly -- [] is always sequential,
   so the 'in watch order' behavior is unchanged."
  []
  (let [ids (keys (:watched @*state))]
    (if (seq ids)
      (do (engine/play-connected (vec ids))
          (swap! *state assoc :transport :playing))
      (println "[gui] Nothing watched yet -- type an id and hit Watch first.")))
  nil)

(defn stop!
  []
  (engine/stop!)
  (swap! *state assoc :transport :stopped)
  nil)

(defn pause!
  []
  (engine/pause!)
  (swap! *state assoc :transport :paused)
  nil)

(defn resume!
  []
  (engine/resume!)
  (swap! *state assoc :transport :playing)
  nil)

(defn abort!
  "Hard cutoff: silence every MIDI channel immediately, distinct from
   stop! (which halts scheduling but relies on the engine's own ~20ms
   note-off check) -- the GUI's panic button."
  []
  (engine/all-notes-off!)
  (swap! *state assoc :transport :stopped)
  nil)

(defn reset!
  "Wipe the whole session -- see musics/reset's own docstring. Clears
   :watched too, since every watched Context just stopped existing."
  []
  (store/reset-all!)
  (swap! *state assoc :transport :stopped :watched (sorted-map))
  nil)

;; ============================================================
;; Voices -- "actually playing" vs. "committed, waiting for
;; activation". See ns docstring for why this is a poll, not a watch.
;; ============================================================

(defonce ^:private voice-poll-running? (atom false))

(defn waiting-ids
  "Committed top-level ids (musics.repo/root-children) that are NOT
   currently in :playing-ids -- 'waiting for activation'."
  []
  (into (sorted-set) (remove (:playing-ids @*state)) (repo/root-children)))

(defn connected?
  "Whether the current session has an open MIDI receiver -- true the
   moment ANY connect has succeeded (the Connect button, or play/
   play-add/play!'s own auto-connect), not just after this button
   specifically. Read fresh at render time (see musics.gui.core's own
   status-bar) rather than tracked as its own :state key -- same
   pattern waiting-ids above already uses; the voice poll's own
   ~200ms tick already forces a re-render regularly enough to pick
   this up without a dedicated poll of its own."
  []
  (some? @engine/receiver))

(defn assist-facts
  "What holds now and the next step toward hearing something (see
   musics.assist) -- read fresh at render time, like connected? above:
   the transport buttons are enabled by the first and coloured by the
   second."
  []
  (let [have (assist/facts)]
    {:have have :next (assist/next-step have)}))

(defn- live-voice-details
  "path -> {:algo} for every CURRENTLY LIVE voice on the engine -- NOT
   keyed by the repo container id a naive reading of playing-ids might
   suggest. Confirmed live (a real bug, not a hypothetical): a played
   container's own id (:testMelody) is never itself a registered voice
   path -- play/play-add always mint a fresh :TA/:TB/... path, so
   voice-at only ever resolves a real path, never the id material was
   played FROM (that's what playing-ids, tracked completely separately
   via :active-voices, is for). Built from musics.engine/live-algos
   (already path -> algo, read straight off each voice's own immutable
   :algo field -- see that fn's own docstring)."
  []
  (into {}
        (map (fn [[path algo]] [path {:algo algo}]))
        (engine/live-algos)))

(defn start-voice-poll!
  "Begin mirroring musics.engine's live playing-ids (repo container
   ids currently sounding), live-voice-details (voice paths currently
   live, each with its own algo), AND algo-assignments (the wall
   panel's own PREPARED-not-live table -- lives on the engine
   instance, same identity-churns-on-reconnect reason :voices does, so
   it has to ride this same poll rather than an add-watch) into
   *state's own :playing-ids/:voice-details/[:wall :assignments] every
   ~200ms. Idempotent -- a second call while already running is a
   no-op."
  []
  (when (compare-and-set! voice-poll-running? false true)
    (future
      (while @voice-poll-running?
        (swap! *state
               (fn [s]
                 (-> s
                     (assoc :playing-ids (engine/playing-ids)
                            :voice-details (live-voice-details)
                            :hushed (engine/hushed))
                     (assoc-in [:wall :assignments] (engine/algo-assignments)))))
        (Thread/sleep 200))))
  nil)

(defn stop-voice-poll!
  []
  ;; clojure.core/reset! is excluded from this ns (see ns form) so
  ;; musics.gui.state/reset! -- the 0-arg session-wipe -- can have that
  ;; name; fully-qualify to reach the atom primitive here instead.
  (clojure.core/reset! voice-poll-running? false)
  nil)

;; ============================================================
;; record-midi -- thin GUI wrapper over musics.input.midi-record. The actual
;; blocking (musics.input.midi-record/open-record) call runs in a `future`,
;; same pattern start-voice-poll! already uses to keep a background
;; loop off cljfx's own render thread -- a plain swap! from that
;; future's own thread is enough for cljfx to pick the change up (see
;; ns docstring's own note on this, and the "GUI real-time context
;; vision" project memory this app was built from).
;; ============================================================

(defn set-record-text!
  "Update the panel's own text area -- both live typing (a hand edit
   before Write) and open-record's own eventual result land here, the
   same key either way."
  [text]
  (swap! *state assoc-in [:record :text] text)
  nil)

(defn set-record-name!
  [name]
  (swap! *state assoc-in [:record :name] name)
  nil)

(defn set-record-instrument!
  [instrument]
  (swap! *state assoc-in [:record :instrument] instrument)
  nil)

(defn toggle-record-collapsed!
  "Flip the Record MIDI panel's own ▾/▸ collapse state -- purely a
   display concern, no effect on an in-progress recording (start-
   record!'s own future keeps running collapsed or not)."
  []
  (swap! *state update-in [:record :collapsed?] not)
  nil)

(defn start-record!
  "Start a background recording -- see musics.input.midi-record/open-record's
   own docstring for start/stop and quantization. :instrument, if
   non-blank, is passed through as-is (a GM program number OR name
   string, open-record's own resolve-instrument accepts either). A
   second call while already recording is a no-op (recording is a
   single global musics.input.midi-record/*cancel-chan, not per-panel state)."
  []
  (when-not (:recording? (:record @*state))
    (swap! *state assoc-in [:record :recording?] true)
    (let [instrument (let [i (str/trim (:instrument (:record @*state) ""))]
                        (when (seq i) i))]
      (future
        (let [text (try
                     (rec/open-record instrument)
                     (catch Exception e
                       (str "// record-midi failed: " (ex-message e))))]
          (swap! *state (fn [s] (-> s
                                     (assoc-in [:record :recording?] false)
                                     (assoc-in [:record :text] text)))))))
    nil))

(defn stop-record!
  "Manually end whatever recording is currently running -- see
   musics.input.midi-record/stop-record!'s own docstring. No-op if nothing is
   currently recording."
  []
  (rec/stop-record!)
  nil)

(defn toggle-record-auto-commit!
  []
  (swap! *state update-in [:record :auto-commit?] not)
  nil)

(defn write-record!
  "Save the panel's current text (whatever's in the text area right
   now, hand edits included) to <name>.mus in the current working
   directory -- same as any other .mus a user might load via
   (musics/parse-file). No-op (prints why) if name is blank. When
   :auto-commit? is on, also immediately parse-file the written file
   (which commits immediately, same as any other parse), so a recorded
   phrase becomes playable without leaving the GUI at all -- off by
   default, since a plain disk write with no further side effect is
   what this button has always done."
  []
  (let [{:keys [name text auto-commit?]} (:record @*state)
        name (str/trim (or name ""))]
    (if (seq name)
      (let [path (str name ".mus")]
        (spit path text)
        (println "[gui] Wrote" path)
        (when auto-commit?
          (let [{:keys [ids]} (or (store/read-file! path) {})]
            (if ids
              (println "[gui] Auto-committed" path "->" ids)
              (println "[gui] Auto-commit skipped -- parse failed, see console.")))))
      (println "[gui] Nothing written -- type a name first.")))
  nil)

;; ============================================================
;; MIDI Input -- musics.input.midi's open-midi/close-midi/list-inputs
;; (musics.input.midi), previously REPL-only. Deliberately separate from
;; record-midi's own :recording? -- opening MIDI input (audible thru
;; + event delivery) and actually recording it to text are two
;; different actions; open-midi's own no-arg/blank-substring form can
;; pop a blocking Swing device chooser (same hazard musics.midi.midi-
;; live/open-receiver already has on the output side), so this runs in
;; a background future too, same pattern as start-record!.
;; ============================================================

(defn refresh-midi-devices!
  []
  (swap! *state assoc-in [:midi-input :devices-text]
         (str/join "\n" (map :name (midi-in/list-inputs))))
  nil)

(defn set-midi-device-substring!
  [s]
  (swap! *state assoc-in [:midi-input :device-substring] s)
  nil)

(defn open-midi-input!
  []
  (swap! *state assoc-in [:midi-input :message] "Opening…")
  (let [sub (str/trim (:device-substring (:midi-input @*state) ""))]
    (future
      (let [result (try (midi-in/open-midi (when (seq sub) sub)) {:ok true}
                         (catch Exception e {:error (ex-message e)}))]
        (swap! *state (fn [s]
                         (-> s
                             (assoc-in [:midi-input :open?] (not (:error result)))
                             (assoc-in [:midi-input :message]
                                       (if (:error result)
                                         (str "Failed: " (:error result))
                                         "MIDI input open -- audible through (connect)'s own receiver."))))))))
  nil)

(defn close-midi-input!
  []
  (midi-in/close-midi)
  (swap! *state (fn [s] (-> s
                            (assoc-in [:midi-input :open?] false)
                            (assoc-in [:midi-input :message] "MIDI input closed."))))
  nil)

(defn toggle-midi-input!
  []
  (if (:open? (:midi-input @*state))
    (close-midi-input!)
    (open-midi-input!)))

;; ============================================================
;; Editor panel -- write/parse musics text, the GUI's own path to
;; musics.mu.store/read! (previously REPL-only), which commits immediately
;; -- no separate stage/commit step. Toggled open/closed the same way
;; as the :ROOT window (see open-root!/close-root! above) rather than
;; tied to any watch!/unwatch! -- it isn't a container's context, so it
;; doesn't belong in :watched.
;; ============================================================

(defn open-editor! [] (swap! *state assoc :editor-open? true) nil)
(defn close-editor! [] (swap! *state assoc :editor-open? false) nil)

(defn set-editor-text!
  [text]
  (swap! *state assoc-in [:editor :text] text)
  nil)

(defn set-editor-load-path!
  [path]
  (swap! *state assoc-in [:editor :load-path] path)
  nil)

(defn- capture-out
  "Calls f with *out* rebound to a fresh StringWriter -- returns
   [return-value printed-string]. musics.mu.store/read! only ever PRINTS
   its error text, it never returns it -- with no visible console in
   front of a GUI user (confirmed live: 'Parse failed -- see the REPL
   console' was useless advice when there's no REPL console reachable
   at all in this workflow), this is what lets a caller show that same
   text directly in the panel instead. Same technique the Browser
   panel's own refresh-browser-detail! already uses via with-out-str,
   just also keeping the return value that with-out-str alone
   discards."
  [f]
  (let [sw (java.io.StringWriter.)
        result (binding [*out* sw] (f))]
    [result (str sw)]))

(defn- apply-editor-parse-result!
  "Shared by editor-parse!/editor-load-file! -- result is whatever
   musics.mu.store/read! or parse-file just returned (nil on failure, else
   {:ids ids} -- already committed by the time this runs, parse never
   leaves anything staged); printed is whatever it printed along the
   way (see capture-out) -- the actual error text on failure, empty on
   success."
  [{:keys [ids]} printed]
  (swap! *state update :editor merge
         {:ids ids
          :message (if ids
                     (str "Committed, ids: " (pr-str ids))
                     (let [p (str/trim (or printed ""))]
                       (if (seq p)
                         (str "Parse failed: " p)
                         "Parse failed (no error message available).")))})
  nil)

(defn editor-parse!
  "Parse the editor's current text -- see musics.mu.store/read!. Commits
   immediately, visible the instant this call returns."
  []
  (let [[result printed] (capture-out #(store/read! (:text (:editor @*state))))]
    (apply-editor-parse-result! (or result {}) printed)))

(defn editor-clear!
  "Reset the Editor panel back to blank -- text, load path, and any
   previous ids/message -- the panel's own \"new file\" button. Never
   touches musics.repo itself: whatever was last parsed here is already
   committed, same as any other parse, so there's nothing to discard."
  []
  (swap! *state assoc :editor {:text "" :load-path "" :ids nil :message nil})
  nil)

(defn editor-load-file!
  "Read the editor's :load-path, show its own contents in the text area
   (musics.mu.store/read-file! alone never surfaces the text it read, only
   its parse result -- calling that directly here left the editor
   showing nothing after a load, a real gap), and parse it via
   musics.mu.store/read! on that same text -- commits immediately, same as
   Parse above."
  []
  (let [path (str/trim (:load-path (:editor @*state) ""))]
    (if (seq path)
      (let [text (try (slurp path) (catch Exception _ ::read-failed))]
        (if (= text ::read-failed)
          (swap! *state assoc-in [:editor :message] (str "Could not read file: " path))
          (do (swap! *state assoc-in [:editor :text] text)
              (let [[result printed] (capture-out #(store/read! text))]
                (apply-editor-parse-result! (or result {}) printed)))))
      (swap! *state assoc-in [:editor :message] "Type a file path first.")))
  nil)

(defn editor-save-to-path!
  "Write the editor's current text (hand edits included) to path,
   overwriting whatever's already there -- a plain disk save, same
   spirit as the record panel's write-record!, and deliberately
   separate from Parse (a Save never touches musics.repo at all, just
   like a text editor's own Save doesn't imply anything about the
   running session). Also updates :load-path to path, so this
   is what a following plain Save reuses -- see musics.gui.core's own
   editor-save! for the \"no path yet -> fall back to a Save dialog\"
   decision, which belongs on the Controller side (it needs a Window)."
  [path]
  (spit path (:text (:editor @*state) ""))
  (swap! *state update :editor merge {:load-path path :message (str "Saved " path ".")})
  nil)

;; ============================================================
;; Play Builder panel -- assembles a real play/play-add/play-change
;; Form (musics.engine/play's mini-language, see its docstring)
;; from an ordered list of ids instead of the state window's own
;; fixed, always-sequential "play everything watched" button.
;; ============================================================

(defn open-play-builder! [] (swap! *state assoc :play-builder-open? true) nil)
(defn close-play-builder! [] (swap! *state assoc :play-builder-open? false) nil)

(defn play-builder-add-id!
  "Append id to the builder's own ordered id list, unless it's already
   there (:par mode -- see musics.compose/par -- is the way to actually
   repeat an id; a plain Add click adding it twice by accident would
   silently double it instead)."
  [id]
  (when id
    (swap! *state update-in [:play-builder :ids]
           (fn [ids] (if (some #{id} ids) ids (conj (vec ids) id)))))
  nil)

(defn set-play-builder-query!
  [s]
  (swap! *state assoc-in [:play-builder :query] s)
  nil)

(defn play-builder-add-from-text!
  []
  (let [q (str/trim (:query (:play-builder @*state) ""))]
    (when (seq q)
      (play-builder-add-id! (keyword q))
      (swap! *state assoc-in [:play-builder :query] "")))
  nil)

(defn play-builder-remove-id!
  [id]
  (swap! *state update-in [:play-builder :ids] (fn [ids] (vec (remove #{id} ids))))
  nil)

(defn play-builder-remove-from-text!
  "Remove whatever id is currently typed in the same query field Add
   reads from -- the panel's own Remove button."
  []
  (let [q (str/trim (:query (:play-builder @*state) ""))]
    (when (seq q)
      (play-builder-remove-id! (keyword q))
      (swap! *state assoc-in [:play-builder :query] "")))
  nil)

(defn play-builder-clear!
  []
  (swap! *state assoc-in [:play-builder :ids] [])
  nil)

(defn toggle-play-builder-mode!
  []
  (swap! *state update-in [:play-builder :mode] #(if (= % :par) :seq :par))
  nil)

(defn set-play-builder-algo!
  [s]
  (swap! *state assoc-in [:play-builder :algo] s)
  nil)

(defn set-play-builder-change-path!
  [s]
  (swap! *state assoc-in [:play-builder :change-path] s)
  nil)

(defn- play-builder-form
  "The one Form play/play-add/play-change all expect -- a plain vector
   ([] Form, always sequential) for :seq mode, or musics.compose/par's
   metadata-tagged vector ((par ...) Form, always parallel and,
   unlike a literal #{...}, fine with a repeated id) for :par mode."
  [{:keys [ids mode]}]
  (if (= mode :par)
    (apply compose/par ids)
    (vec ids)))

(defn- play-builder-algo-name
  [{:keys [algo]}]
  (let [a (str/trim (or algo ""))]
    (when (seq a) (keyword a))))

(defn- play-builder-args
  "form plus play/play-add/play-change's own OPTIONAL trailing
   :algo Name -- omitted entirely when the panel's algo field is
   blank, same as calling (play form) with no :algo at all."
  [pb]
  (let [form (play-builder-form pb)
        algo (play-builder-algo-name pb)]
    (if algo [form :algo algo] [form])))

(defn play-builder-play!
  "(play Form), replacing everything currently sounding -- see
   musics.engine/play-connected."
  []
  (let [pb (:play-builder @*state)]
    (if (seq (:ids pb))
      (let [result (apply engine/play-connected (play-builder-args pb))]
        (swap! *state assoc :transport :playing)
        (swap! *state assoc-in [:play-builder :message] (str "Playing: " (pr-str result))))
      (swap! *state assoc-in [:play-builder :message] "Add at least one id first.")))
  nil)

(defn play-builder-play-add!
  "(play-add Form), joining whatever's already sounding -- see
   musics.engine/play-add-connected."
  []
  (let [pb (:play-builder @*state)]
    (if (seq (:ids pb))
      (let [result (apply engine/play-add-connected (play-builder-args pb))]
        (swap! *state assoc :transport :playing)
        (swap! *state assoc-in [:play-builder :message] (str "Added: " (pr-str result))))
      (swap! *state assoc-in [:play-builder :message] "Add at least one id first.")))
  nil)

(defn play-builder-play-change!
  "(play-change path Form), superseding only whichever voice is
   currently registered at :change-path -- see musics.engine/play-change.
   path is typed free-form (e.g. \"TA\", whatever play/play-add last
   returned) -- there's no public way to enumerate every live voice
   path to pick from instead, only look one up once you already have
   it (voice-at)."
  []
  (let [pb (:play-builder @*state)
        path-text (str/trim (:change-path pb ""))]
    (cond
      (empty? (:ids pb))
      (swap! *state assoc-in [:play-builder :message] "Add at least one id first.")

      (empty? path-text)
      (swap! *state assoc-in [:play-builder :message] "Type a target path first, e.g. TA.")

      :else
      (let [path (keyword path-text)
            result (apply engine/play-change path (play-builder-args pb))]
        (swap! *state assoc :transport :playing)
        (swap! *state assoc-in [:play-builder :message] (str "Changed " path " -> " (pr-str result))))))
  nil)

;; ============================================================
;; Repo browser panel -- the repo's inspection surface
;; (ids/children/leaves/print-structure/ctx), previously REPL-only.
;; :ids is kept live-synced with musics.repo's own registry atom via
;; add-watch, deliberately NOT a poll: unlike musics.engine's
;; :voices (a fresh map every (connect!), see ns docstring), musics.repo's
;; registry (musics.registries/*repo-registry*) is a stable defonce whose
;; identity survives a reconnect, so a plain add-watch here genuinely
;; reflects a concurrent REPL parse! immediately
;; -- a real improvement over polling, not just a style choice.
;; ============================================================

(defn open-browser! [] (swap! *state assoc :browser-open? true) nil)
(defn close-browser! [] (swap! *state assoc :browser-open? false) nil)

(defn- refresh-browser-ids!
  [& _]
  (swap! *state assoc-in [:browser :ids] (vec (repo/ids)))
  nil)

(defonce ^:private browser-watch-installed? (atom false))

(defn start-browser-sync!
  "Install the add-watch described above and do one initial sync.
   Idempotent -- a second call is a no-op."
  []
  (when (compare-and-set! browser-watch-installed? false true)
    (add-watch reg/*repo-registry* ::browser-sync refresh-browser-ids!)
    (refresh-browser-ids!))
  nil)

(defn set-browser-query!
  [s]
  (swap! *state assoc-in [:browser :query] s)
  nil)

(defn- refresh-browser-detail!
  "Re-render :browser :detail from :selected-id -- structure/ctx are
   captured via with-out-str straight off musics.domain/print-structure
   and musics.domain.resolve/ctx (both already-console-printing REPL fns) rather
   than re-implementing either's own tree/chain rendering a second time
   for the GUI. Always whatever's currently committed -- there's no
   history to pin a selection against."
  []
  (let [{:keys [selected-id]} (:browser @*state)]
    (when selected-id
      (if (repo/lookup selected-id)
        (swap! *state assoc-in [:browser :detail]
               {:structure (with-out-str (d/print-structure @(repo/registry) (keyword selected-id)))
                :ctx (with-out-str (resolve/ctx selected-id))
                :error nil})
        (swap! *state assoc-in [:browser :detail]
               {:error (str "Not found: " (name selected-id))}))))
  nil)

(defn browser-inspect!
  []
  (let [q (str/trim (:query (:browser @*state) ""))]
    (if (seq q)
      (do (swap! *state update :browser assoc :selected-id (keyword q) :query "")
          (refresh-browser-detail!))
      (swap! *state assoc-in [:browser :detail] {:error "Type an id first."})))
  nil)

(defn browser-watch!
  "Open a context-editor window for the currently-selected id -- see
   watch! above."
  []
  (when-let [id (:selected-id (:browser @*state))]
    (watch! (name id)))
  nil)

(defn browser-add-to-play-builder!
  []
  (when-let [id (:selected-id (:browser @*state))]
    (play-builder-add-id! id))
  nil)

;; ============================================================
;; Wall algorithms panel -- the registered algos (read-only, pre-
;; formatted text, see fmt-registered) plus assign-algo!, live-synced
;; via add-watch on musics.registries' own atom exactly like the Browser
;; panel's :ids --
;; see start-wall-sync!. :assignments (PREPARED, not live) is polled
;; alongside :playing-ids instead, since it lives on the engine
;; instance -- see start-voice-poll! above.
;; ============================================================

(defn open-wall! [] (swap! *state assoc :wall-open? true) nil)
(defn close-wall! [] (swap! *state assoc :wall-open? false) nil)

(defn- fmt-registered
  "musics.wall/registered's {name -> entry} as one line per algo: its
   name and doc -- for a live voice, what it follows."
  [m]
  (str/join "\n"
            (for [[k {:keys [doc]}] (sort-by (comp str first) m)]
              (str (name k) " — " (or doc "(no doc)")))))

(defn- tree-controls
  "Every live voice with its inputs, one control each:
   [{:name kw :tree text :params [{:key :value :spec}]}]."
  [m]
  (vec (for [[nm {:keys [label inputs]}] (sort-by (comp str first) m) :when inputs]
         {:name   nm
          :tree   (or label (str nm))
          :params (let [{:keys [params specs]} (inputs/state nm)]
                    (vec (for [[k spec] (sort-by (comp :order val) specs)]
                           {:key k :value (get params k) :spec spec})))})))

(defn- refresh-wall!
  [& _]
  (let [r (wall/registered)]
    (swap! *state update :wall merge
           {:algos-text (fmt-registered r) :trees (tree-controls r)}))
  nil)

(defn set-tree-param!
  "Set one input of live voice `nm` -- heard on the next note. A
   value its spec rejects is reported in the window, not applied. A
   string (from a text field) is read as EDN first."
  [nm k v]
  (try
    (let [v (if (string? v) (edn/read-string v) v)]
      (inputs/put! nm k v)
      (swap! *state assoc-in [:wall :message] nil))
    (catch Exception e
      (swap! *state assoc-in [:wall :message] (.getMessage e))))
  (refresh-wall!)
  nil)

(defonce ^:private wall-watch-installed? (atom false))

(defn start-wall-sync!
  "Install add-watch on the algo registry and do one initial sync.
   Idempotent -- a second call is a no-op."
  []
  (when (compare-and-set! wall-watch-installed? false true)
    (add-watch reg/*algo-registry* ::wall-sync refresh-wall!)
    (refresh-wall!))
  nil)

(defn set-wall-assign-path!
  [s]
  (swap! *state assoc-in [:wall :assign-path] s)
  nil)

(defn set-wall-assign-algo!
  [s]
  (swap! *state assoc-in [:wall :assign-algo] s)
  nil)

(defn wall-assign!
  "Prepare path so the NEXT voice minted there picks up the typed algo
   name -- musics.engine/assign-algo!. A blank algo field clears
   whatever's currently prepared for path (assign-algo!'s own
   nil-clears contract)."
  []
  (let [{:keys [assign-path assign-algo]} (:wall @*state)
        path-text (str/trim (or assign-path ""))
        algo-text (str/trim (or assign-algo ""))]
    (if (empty? path-text)
      (swap! *state assoc-in [:wall :message] "Type a target path first, e.g. TA.")
      (let [path (keyword path-text)
            algo (when (seq algo-text) (keyword algo-text))]
        (engine/assign-algo! path algo)
        (swap! *state assoc-in [:wall :message]
               (str "Prepared " path " -> " (or algo "(cleared)") ".")))))
  nil)

;; ============================================================
;; Conductor / scheduling panel -- musics.conductor's action-registry/
;; schedule/repeating tables (musics.conductor's register-action!/trigger!/
;; schedule!/unschedule!/schedule-tx!/unschedule-repeating!),
;; previously REPL-only. Nothing lists every registered
;; action id the way algos does for the Wall panel -- read
;; straight off musics.registries' own atom for that one display, same
;; as musics.gui.state already does for musics.engine's :voices where
;; no wrapper exists either.
;; ============================================================

(defn open-conductor! [] (swap! *state assoc :conductor-open? true) nil)
(defn close-conductor! [] (swap! *state assoc :conductor-open? false) nil)

(defn- fmt-ids
  [ids]
  (str/join "\n" (sort (map name ids))))

(defn- fmt-schedule-table
  "{[id phase] -> action-id} -> one \"id phase -> action-id\" seq per
   entry, sorted -- shared by the one-shot and repeating displays,
   both the same shape (musics.conductor/scheduled, scheduled-repeating)."
  [m]
  (str/join "\n"
            (for [[[id phase] action-id] (sort-by (comp str first) m)]
              (str (name id) " " (name phase) " -> " (name action-id)))))

(defn- refresh-conductor!
  [& _]
  (swap! *state update :conductor merge
         {:actions-text (fmt-ids (keys @reg/*conductor-action-registry*))
          :scheduled-text (fmt-schedule-table (conductor/scheduled))
          :scheduled-repeating-text (fmt-schedule-table (conductor/scheduled-repeating))})
  nil)

(defonce ^:private conductor-watch-installed? (atom false))

(defn start-conductor-sync!
  "Install add-watch on all three musics.registries atoms this panel
   displays and do one initial sync. Idempotent -- a second call is a
   no-op."
  []
  (when (compare-and-set! conductor-watch-installed? false true)
    (add-watch reg/*conductor-action-registry* ::conductor-sync refresh-conductor!)
    (add-watch reg/*conductor-schedule* ::conductor-sync refresh-conductor!)
    (add-watch reg/*conductor-repeating* ::conductor-sync refresh-conductor!)
    (refresh-conductor!))
  nil)

(defn set-conductor-trigger-id!
  [s]
  (swap! *state assoc-in [:conductor :trigger-id] s)
  nil)

(defn set-conductor-trigger-args!
  [s]
  (swap! *state assoc-in [:conductor :trigger-args] s)
  nil)

(defn conductor-trigger!
  "Apply the action registered under the typed id to the typed args
   (an EDN vector, e.g. [1 2 3] -- blank means no args) -- musics.conductor/
   trigger!. A no-op (message only) if the id is blank; trigger! itself
   already no-ops silently on an unregistered id, so nothing further
   to guard there."
  []
  (let [{:keys [trigger-id trigger-args]} (:conductor @*state)
        id-text (str/trim (or trigger-id ""))]
    (if (empty? id-text)
      (swap! *state assoc-in [:conductor :message] "Type an action id first.")
      (let [id (keyword id-text)
            args-text (str/trim (or trigger-args ""))
            args (try (if (seq args-text) (edn/read-string args-text) [])
                       (catch Exception _ ::bad-edn))]
        (if (or (= args ::bad-edn) (not (vector? args)))
          (swap! *state assoc-in [:conductor :message] "Args must be a valid EDN vector, e.g. [1 2 3]")
          (do (apply conductor/trigger! id args)
              (swap! *state assoc-in [:conductor :message] (str "Triggered " id ".")))))))
  nil)

(defn set-conductor-schedule-id!
  [s]
  (swap! *state assoc-in [:conductor :schedule-id] s)
  nil)

(defn toggle-conductor-schedule-phase!
  []
  (swap! *state update-in [:conductor :schedule-phase] #(if (= % "exit") "enter" "exit"))
  nil)

(defn set-conductor-schedule-action-id!
  [s]
  (swap! *state assoc-in [:conductor :schedule-action-id] s)
  nil)

(defn conductor-schedule!
  "One-shot: fire the typed action-id the next time the typed section
   id crosses the toggled phase (:enter/:exit) -- musics.conductor/
   schedule!. Consumed the moment it fires, same as the REPL fn."
  []
  (let [{:keys [schedule-id schedule-phase schedule-action-id]} (:conductor @*state)
        id-text (str/trim (or schedule-id ""))
        action-text (str/trim (or schedule-action-id ""))]
    (cond
      (empty? id-text)
      (swap! *state assoc-in [:conductor :message] "Type a section id first.")

      (empty? action-text)
      (swap! *state assoc-in [:conductor :message] "Type an action id first.")

      :else
      (let [id (keyword id-text)
            phase (keyword (or schedule-phase "enter"))
            action-id (keyword action-text)]
        (conductor/schedule! id phase action-id)
        (swap! *state assoc-in [:conductor :message]
               (str "Scheduled " id " " (name phase) " -> " action-id ".")))))
  nil)

(defn conductor-unschedule!
  "Cancel a pending one-shot schedule! entry -- musics.conductor/
   unschedule!."
  []
  (let [{:keys [schedule-id schedule-phase]} (:conductor @*state)
        id-text (str/trim (or schedule-id ""))]
    (if (empty? id-text)
      (swap! *state assoc-in [:conductor :message] "Type a section id first.")
      (let [id (keyword id-text)
            phase (keyword (or schedule-phase "enter"))]
        (conductor/unschedule! id phase)
        (swap! *state assoc-in [:conductor :message]
               (str "Unscheduled " id " " (name phase) ".")))))
  nil)

(defn set-conductor-tx-id!
  [s]
  (swap! *state assoc-in [:conductor :tx-id] s)
  nil)

(defn toggle-conductor-tx-phase!
  []
  (swap! *state update-in [:conductor :tx-phase] #(if (= % "exit") "enter" "exit"))
  nil)

(defn conductor-schedule-tx!
  "Arm a live-playback cutover: the next time the typed section id
   crosses the toggled phase, EVERY voice there redirects to whatever's
   currently committed, resolved at fire time, not now -- musics.engine/
   schedule-tx!. Stays armed until explicitly unscheduled (see
   conductor-unschedule-repeating!) -- unlike conductor-schedule!'s own
   one-shot table, this one repeats."
  []
  (let [{:keys [tx-id tx-phase]} (:conductor @*state)
        id-text (str/trim (or tx-id ""))]
    (if (empty? id-text)
      (swap! *state assoc-in [:conductor :message] "Type a section id first.")
      (let [id (keyword id-text)
            phase (keyword (or tx-phase "enter"))]
        (engine/schedule-tx! id phase)
        (swap! *state assoc-in [:conductor :message]
               (str "Armed " id " " (name phase) " -> whatever's currently committed.")))))
  nil)

(defn conductor-unschedule-repeating!
  "Cancel an armed schedule-tx! cutover -- musics.conductor/
   unschedule-repeating!."
  []
  (let [{:keys [tx-id tx-phase]} (:conductor @*state)
        id-text (str/trim (or tx-id ""))]
    (if (empty? id-text)
      (swap! *state assoc-in [:conductor :message] "Type a section id first.")
      (let [id (keyword id-text)
            phase (keyword (or tx-phase "enter"))]
        (conductor/unschedule-repeating! id phase)
        (swap! *state assoc-in [:conductor :message]
               (str "Unscheduled repeating " id " " (name phase) ".")))))
  nil)

;; ============================================================
;; Assist popup -- musics.assist/explain prints, so its text is captured
;; with capture-out, as the Editor panel does for parse errors.
;; ============================================================

(defn close-assist! [] (swap! *state assoc :assist-open? false) nil)

(defn assist!
  "Open (or refresh) the Assist popup with musics.assist/explain's text."
  []
  (let [[_ printed] (capture-out #(assist/explain))]
    (swap! *state (fn [s] (-> s
                              (assoc :assist-open? true)
                              (assoc-in [:assist :text] (str/trim printed))))))
  nil)

;; ============================================================
;; Persistence popup -- musics.persist's write/load (plain repo material)
;; and persist-session/restore-session (also mu's words and bindings,
;; not the stack, nothing of what plays), previously REPL-only.
;; ============================================================

(defn open-persistence! [] (swap! *state assoc :persistence-open? true) nil)
(defn close-persistence! [] (swap! *state assoc :persistence-open? false) nil)

(defn set-persistence-write-path!
  [s]
  (swap! *state assoc-in [:persistence :write-path] s)
  nil)

(defn set-persistence-load-path!
  [s]
  (swap! *state assoc-in [:persistence :load-path] s)
  nil)

(defn- run-persistence-op!
  "Shared plumbing: run f (a zero-arg thunk performing the actual
   write/load/persist-session/restore-session call) in a background
   future -- each can involve a non-trivial whole-repo walk (see the
   'Background work off the FX thread' architecture note this whole
   GUI already follows for MIDI/record-midi) -- setting :busy? true
   meanwhile and reporting success/failure via :message when done.
   Exceptions inside a future are otherwise silently swallowed (never
   surfaced unless the future itself is deref'd), so this explicitly
   catches and reports one instead of letting a bad path or malformed
   file vanish with no feedback."
  [success-msg f]
  (swap! *state assoc-in [:persistence :busy?] true)
  (future
    (let [result (try (f) {:ok true} (catch Exception e {:error (ex-message e)}))]
      (swap! *state (fn [s]
                       (-> s
                           (assoc-in [:persistence :busy?] false)
                           (assoc-in [:persistence :message]
                                     (if (:error result)
                                       (str "Failed: " (:error result))
                                       success-msg)))))))
  nil)

(defn persistence-write!
  "Write whatever's currently committed plus auto-ids to :write-path
   as EDN -- musics.persist/write. Plain material only, no live algo
   assignments -- see persistence-persist-session! for that."
  []
  (let [path (str/trim (:write-path (:persistence @*state) ""))]
    (if (empty? path)
      (swap! *state assoc-in [:persistence :message] "Type a path first.")
      (run-persistence-op! (str "Wrote " path ".") #(persist/write path))))
  nil)

(defn persistence-load!
  "Load a session from :load-path, REPLACING all committed history
   wholesale (a fresh baseline commit) -- musics.persist/load. Points
   playback at the loaded material; does NOT restore any live algo
   assignments -- see persistence-restore-session! for that."
  []
  (let [path (str/trim (:load-path (:persistence @*state) ""))]
    (if (empty? path)
      (swap! *state assoc-in [:persistence :message] "Type a path first.")
      (run-persistence-op!
        (str "Loaded " path " (replaced all committed history).")
        #(persist/load path))))
  nil)

(defn persistence-persist-session!
  "Like persistence-write!, but also mu's words and bindings --
   musics.persist/persist-session."
  []
  (let [path (str/trim (:write-path (:persistence @*state) ""))]
    (if (empty? path)
      (swap! *state assoc-in [:persistence :message] "Type a path first.")
      (run-persistence-op! (str "Persisted session to " path ".") #(persist/persist-session path))))
  nil)

(defn persistence-restore-session!
  "Like persistence-load!, but also replaces mu's words and bindings
   with the file's -- musics.persist/restore-session."
  []
  (let [path (str/trim (:load-path (:persistence @*state) ""))]
    (if (empty? path)
      (swap! *state assoc-in [:persistence :message] "Type a path first.")
      (run-persistence-op!
        (str "Restored session from " path " (replaced all committed history).")
        #(persist/restore-session path))))
  nil)

;; ============================================================
;; Transform workbench -- generative transforms (times/
;; transpose/invert/scale/reverse/shuffle/tonal-transpose/tonal-invert/
;; snap-to-scale/tonal-harmonize), previously REPL-only. One uniform
;; calling convention across a family of otherwise differently-shaped
;; fns -- a typed transform NAME plus a params EDN map, extracting
;; whichever keys that transform actually expects. repeat is deliberately NOT included: it
;; operates on an id+count+type directly, wrapping it in a lazy
;; Iterator, not on already-materialized sq seq data the way every
;; other transform here does -- it doesn't fit this panel's own
;; preview-then-commit shape, and belongs with the Play Builder's own
;; (repeat ...) grammar-level construct instead.
;; ============================================================

(def transform-names
  ["times" "transpose" "invert" "stretch" "reverse" "shuffle"
   "tonal-transpose" "tonal-invert" "snap-to-scale" "tonal-harmonize"])

(defn open-transform! [] (swap! *state assoc :transform-open? true) nil)
(defn close-transform! [] (swap! *state assoc :transform-open? false) nil)

(defn set-transform-source-id!
  [s]
  (swap! *state assoc-in [:transform :source-id] s)
  nil)

(defn set-transform-name!
  [s]
  (swap! *state assoc-in [:transform :transform-name] s)
  nil)

(defn set-transform-params!
  [s]
  (swap! *state assoc-in [:transform :params] s)
  nil)

(defn set-transform-new-id!
  [s]
  (swap! *state assoc-in [:transform :new-id] s)
  nil)

(defn- apply-transform
  "name a string (one of transform-names), params an already-parsed EDN
   map, material an already-sq'd seq. :ks (tonal-* transforms only) is
   a plain key-spec string, e.g. \"D.major\" -- exactly !key:'s own
   surface syntax -- parsed here via musics.common.music-elements/parse-key
   rather than asking a GUI user to somehow construct a real Key
   record by hand."
  [name params material]
  (case name
    "times"           (take (* (get params :n 2) (count material)) (cycle material))
    "transpose"       (map (d/transpose (get params :semitones 0)) material)
    "invert"          (if (contains? params :axis)
                         (map (d/invert (get params :axis)) material)
                         (map (d/invert) material))
    "stretch"         (let [f (get params :factor 1)]
                        (map #(if (:duration %) (update % :duration (fn [x] (* f x))) %) material))
    "reverse"         (clojure.core/reverse material)
    "shuffle"         (seq (rnd/shuffle material))
    "tonal-transpose" (map (d/tonal-transpose (el/parse-key (get params :ks)) (get params :steps 1)) material)
    "tonal-invert"    (map (d/tonal-invert (el/parse-key (get params :ks)) (get params :axis 0)) material)
    "snap-to-scale"   (map (d/snap-to-scale (el/parse-key (get params :ks))) material)
    "tonal-harmonize" (map (d/tonal-harmonize (el/parse-key (get params :ks)) (get params :steps 1)) material)
    (throw (ex-info (str "Unknown transform: " (pr-str name) ". Try one of " transform-names) {}))))

(defn transform-preview!
  "Look up :source-id, apply the typed transform, and preview the
   result via musics.compose/display (synchronous, no MIDI -- exactly
   what it's for). Stashes the actual computed material in
   :last-result for transform-commit! to reuse without recomputing."
  []
  (let [{:keys [source-id transform-name params]} (:transform @*state)
        id-text (str/trim (or source-id ""))
        name (str/trim (or transform-name ""))
        material (when (seq id-text) (compose/sq (keyword id-text)))
        params-text (str/trim (or params ""))
        parsed (when (seq params-text)
                 (try (edn/read-string params-text) (catch Exception _ ::bad-edn)))
        params-map (if (nil? parsed) {} parsed)]
    (cond
      (empty? id-text)
      (swap! *state assoc-in [:transform :message] "Type a source id first.")

      (empty? name)
      (swap! *state assoc-in [:transform :message]
             (str "Type a transform name, one of: " (str/join ", " transform-names)))

      (nil? material)
      (swap! *state assoc-in [:transform :message] (str "Not found: " id-text))

      (or (= params-map ::bad-edn) (not (map? params-map)))
      (swap! *state assoc-in [:transform :message] "Params must be a valid EDN map, e.g. {:n 2}")

      :else
      (let [result (try {:ok (apply-transform name params-map material)}
                         (catch Exception e {:error (ex-message e)}))]
        (if (:error result)
          (swap! *state assoc-in [:transform :message] (str "Failed: " (:error result)))
          (let [transformed (:ok result)
                [_ printed] (capture-out #(println (compose/display (repo/registry) transformed)))]
            (swap! *state
                   (fn [s]
                     (-> s
                         (assoc-in [:transform :preview-text] (str/trim printed))
                         (assoc-in [:transform :last-result] transformed)
                         (assoc-in [:transform :message]
                                   (str (count transformed) " item(s) -- ready to commit."))))))))))
  nil)

(defn transform-commit!
  "Commit :last-result (Preview's own stashed material -- see its own
   docstring on why this isn't recomputed) as a brand new :SEQ
   container under :new-id -- same {:type :SEQ ...} shape a parsed seq has."
  []
  (let [{:keys [new-id last-result]} (:transform @*state)
        id-text (str/trim (or new-id ""))]
    (cond
      (nil? last-result)
      (swap! *state assoc-in [:transform :message] "Click Preview first.")

      (empty? id-text)
      (swap! *state assoc-in [:transform :message] "Type a new id first.")

      :else
      (let [id (keyword id-text)
            ctx (c/context)]
        (repo/commit-node! id {:type :SEQ :id id :context ctx :children (vec last-result)})
        (swap! *state assoc-in [:transform :message] (str "Committed " id ".")))))
  nil)
