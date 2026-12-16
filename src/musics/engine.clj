(ns musics.engine
  "Live playback. Every top-level voice is a musics.events stream; one
   sender thread per engine reads each stream a lookahead (default
   100 ms) ahead of the clock, turns what it reads into timed actions --
   note-on, note-off, a conductor signal, a voice starting or ending --
   and performs each at its moment. Nothing waits inside a voice: the
   whole performance is one time-ordered queue.

     play / play-add / play-change   start voices (see play)
     stop! / pause! / resume!        transport
     connect! / soundfont! / receiver  the MIDI output *engine* plays through
     schedule-tx!                    cut voices over at a boundary
     voice-at / playing-ids / live-algos / assign-algo!

   A voice's material, algorithm and position live in its stream, so a
   change is heard once the sender reads that far: a live voice's
   new inputs, or a schedule-tx! cutover (decided as the
   boundary is computed, a lookahead before it sounds -- one armed
   later than that catches the voice's next crossing). A note's :timing
   may move it early, by at most the lookahead.

   The sender holds :lock while it reads streams and performs actions;
   every public fn here takes the same lock, so the REPL and the sender
   never see each other half-way. An action (a conductor action, a wall
   fn) runs on the sender thread; one that throws is reported and, for a
   stream, ends that voice -- it never stops the others."
  (:require [musics.repo :as core-repo]
            [musics.conductor :as conductor]
            [musics.wall :as wall]
            [musics.compose :as compose]
            [musics.events :as ev]
            [musics.domain :as d]
            [musics.domain.context :as c]
            [musics.domain.resolve :as resolve]
            [musics.common.music-data :as data]
            [musics.midi.channels :as channels]
            [musics.midi.gervill :as gervill]
            [musics.midi.live :as live]
            [musics.registries :as reg])
  (:import [java.util PriorityQueue Comparator]
           [java.util.concurrent.locks LockSupport]))

(def ^:dynamic *engine* nil)

(def ^:private action-order
  "By time; at the same moment a note-off first (a repeated pitch is
   released before it sounds again), then signals, then note-ons; then
   in the order scheduled."
  (reify Comparator
    (compare [_ a b]
      (let [c (Long/compare (:at a) (:at b))]
        (if-not (zero? c)
          c
          (let [c (Long/compare (:prio a) (:prio b))]
            (if-not (zero? c) c (Long/compare (:n a) (:n b)))))))))

(defn engine
  "An engine playing from repo (normally (musics.repo/registry)) through fs,
   a MIDI Receiver (musics.midi.live/open-receiver) -- nil plays
   silently, for tests. lookahead-ms: how far ahead the sender reads."
  ([fs repo root-id] (engine fs repo root-id 100))
  ([fs repo root-id lookahead-ms]
   {:fs fs :repo repo :root-id root-id
    :lookahead-ns   (long (* lookahead-ms 1e6))
    :lock           (Object.)
    :state          (atom :stopped)     ; :playing :paused :stopped
    :running?       (atom false)        ; a sender thread is looping
    :paused-at      (atom nil)
    :streams        (atom {})           ; top path -> {:events :origin}
    :queue          (PriorityQueue. 64 ^Comparator action-order)
    :n              (atom 0)
    :sounding       (atom {})           ; top path -> {[channel pitch] count}, see release-pitches!
    :open           (atom {})           ; voice path -> box of the note a tie holds open
    :voices         (atom {})           ; path -> {:path :root-path :algo :t :onset}
    :active-voices  (atom {})           ; top path -> {id count}
    :algo-prepared  (atom {})           ; path -> name, read when a voice starts
    :channels       (atom channels/empty-pool) ; musics.midi.channels: who holds which channel
    :drum-kit       (atom nil)          ; the kit last sent on the drum channel
    :drum-effects   (atom channels/effect-defaults) ; and its reverb and chorus sends
    :hushed         (atom #{})          ; top paths sounding nothing, keeping their place
    :solo           (atom nil)}))       ; nil, or the one top path that sounds

(defn set-engine!
  "Set the global engine instance -- (set-engine! (engine rcv (musics.repo/registry) :ROOT))."
  [eng]
  (alter-var-root #'*engine* (constantly eng)))

(defn- secs->ns [s] (long (* (double s) 1e9)))

(defn- ->path
  "A path vector, or a bare keyword as a one-segment path."
  [path-or-id]
  (if (vector? path-or-id) path-or-id [path-or-id]))

;; ============================================================
;; MIDI and the channel pool (musics.midi.channels) -- a channel carries
;; one [program cc] at a time, shared by every voice playing exactly
;; that; 9 is percussion.
;; ============================================================

(defn- send-midi-on!
  "What the channel still needs (sends: {:program :cc}), then the note."
  [fs {:keys [channel pitches velocity]} sends]
  (when (and fs channel)
    (when-let [p (:program sends)] (live/program-change fs channel p))
    (doseq [[n v] (:cc sends)]
      (case n
        :bend (live/bend-to fs channel v channels/bend-range)
        :tune (live/retune fs channel v)
        (live/control-change fs channel n v)))
    (doseq [p pitches] (live/note-on fs channel p velocity))))

(defn- send-midi-cc! [fs channel n v]
  (when fs
    (if (= n :bend)
      (live/bend-to fs channel v channels/bend-range)
      (live/control-change fs channel n v))))

(defn- send-midi-off! [fs {:keys [channel pitches]}]
  (when (and fs channel)
    (doseq [p pitches] (live/note-off fs channel p))))

(defn- channel-for!
  "[channel sends] for the voice layer at path ([voice-path layer]: each
   instrument of a !i: list has a channel of its own) playing [program
   cc] (musics.midi.channels/take-channel). With no channel free and none
   of its instrument the note is dropped (channel nil)."
  [eng path program cc]
  (let [r (volatile! nil)]
    (swap! (:channels eng) (fn [pool] (let [[pool ch sends lent] (channels/take-channel pool path [program cc])]
                                        (vreset! r [ch sends lent]) pool)))
    (when (nth @r 2)
      (println "musics.engine: no channel free -- a part plays with the settings of another of its instrument"))
    (when-not (first @r)
      (println "musics.engine: no channel free, none with this instrument -- dropping a note"))
    @r))

(defn- lift-pedals!
  "Lift the pedals among controls where the voice at path holds them down."
  [eng path controls]
  (let [r (volatile! nil)]
    (swap! (:channels eng) (fn [pool] (let [[pool lifted] (channels/lift-pedals pool path controls)] (vreset! r lifted) pool)))
    (doseq [[ch n] @r] (send-midi-cc! (:fs eng) ch n 0))))

(defn- release-voice-channel!
  "Release every channel (one per layer) the voice at path holds, its pedals lifted."
  [eng path]
  (lift-pedals! eng path channels/holding-ccs)
  (swap! (:channels eng) channels/release-voice path))

;; ============================================================
;; Actions -- what the sender does, and when
;; ============================================================

(defn- add! [eng action]
  (.add ^PriorityQueue (:queue eng) (assoc action :n (swap! (:n eng) inc))))

(defn- moves!
  "Queue what moves while e sounds (:moving, {controller [[seconds value] ...]}) on box's
   channels, on being when e starts. With carried?, e goes on from a tie, and its first value,
   otherwise set with the note itself, is sent too."
  [eng top on box {:keys [moving dur-played dur-secs tied]} carried?]
  (doseq [[n ramp] moving
          [secs v] (if carried? ramp (rest ramp))
          :when (< secs (max (if tied dur-secs dur-played) 1e-9))]
    (add! eng {:at (+ on (secs->ns secs)) :prio 1 :top top :type :control :box box :cc n :value v})))

(defn- echo!
  "Queue the repeats !Echo: makes of e, a note or drum struck at on: each sounds again what the
   note's box holds, softer, on the channels it took."
  [eng top on box e]
  (doseq [[secs velocity] (resolve/echoes e)
          :let [at (+ on (secs->ns secs))
                again (volatile! nil)]]
    (add! eng {:at at :prio 2 :top top :type :echo :box box :again again :velocity velocity})
    (add! eng {:at (+ at (secs->ns (:dur-played e))) :prio 0 :top top :type :off :box again})))

(defn- schedule!
  "Queue e, an event of top's stream (origin: when its :t 0 is). A tie holds a
   note open per voice path: the note after a tied one (a note, or a rest the
   pulse grid gives) is a continuation -- no note-on, its pitch not used -- and
   the one that is not tied ends it, the note-off carrying the box of the note
   that was struck, so the pitches released are the remembered ones."
  [eng top origin e]
  (let [at   (+ origin (secs->ns (:t e)))
        open (:open eng)
        held (get @open (:path e))
        off! (fn [when-ns box] (add! eng {:at when-ns :prio 0 :top top :type :off :box box}))
        end  (+ at (secs->ns (or (:dur-played e) 0)))]
    (case (:kind e)
      (:note :rest)
      (cond
        held (do (moves! eng top at held e true)
                 (when-not (:tied e)
                   (off! end held)
                   (swap! open dissoc (:path e))))
        (= :rest (:kind e)) (when (seq (:lift e))
                              (add! eng {:at at :prio 1 :top top :type :lift :e e}))
        :else (let [[offset vel] (resolve/humanize e rand)
                    e   (assoc e :velocity vel)
                    on  (+ at (secs->ns offset))
                    box (volatile! nil)]
                (add! eng {:at on :prio 2 :top top :type :on :e e :box box})
                (moves! eng top on box e false)
                (if (:tied e)
                  (swap! open assoc (:path e) box)
                  (do (off! (+ on (secs->ns (:dur-played e))) box)
                      (echo! eng top on box e)))))
      :drum
      (let [[offset vel] (resolve/humanize e rand)
            e   (assoc e :velocity vel)
            on  (+ at (secs->ns offset))
            box (volatile! nil)]
        (add! eng {:at on :prio 2 :top top :type :on :e e :box box})
        (off! (+ on (secs->ns (:dur-played e))) box)
        (echo! eng top on box e))
      (:section :bar :mark :voice :cell)
      (do (when (and held (= :voice (:kind e)) (= :end (:phase e)))
            (off! at held)
            (swap! open dissoc (:path e)))
          (add! eng {:at at :prio 1 :top top :type (:kind e) :e e}))
      nil)))

(defn- signal!
  "musics.conductor/signal!, an action that throws reported, not raised."
  [event]
  (try (conductor/signal! event)
       (catch Throwable t
         (println "musics.engine: a conductor action failed --" (.getMessage t)))))

(defonce ^{:doc "nil, or (fn [midi-event]) called as each note or drum sounds, on
   the sender thread -- it must hand work off rather than do it (mu's
   echo sends to an agent)."}
  echo (atom nil))

(defonce ^{:doc "nil, or (fn [top]) called when a top-level voice ends, on the
   sender thread -- it must hand work off, as echo's fn does (mu's ask)."}
  finished (atom nil))

(defonce ^{:doc "nil, or (fn [{:keys [id cell at]}]) called as a drum pattern reaches a cell, at the
   moment it sounds (at: System/nanoTime), on the sender thread -- it must hand work off."}
  on-cell (atom nil))

(declare sound!)

(defn- note-on!
  "Sound e: a drum on its channel, a note on its program's channel --
   once per program when :program is a vector (!i:40,73), each a layer
   with its own channel. box keeps what sounded, for the note-off."
  [eng top {:keys [e box] :as action}]
  (if (or (contains? @(:hushed eng) top) (some-> @(:solo eng) (not= top)))
    (do (vreset! box [])
        (when (contains? @(:voices eng) (:path e))
          (swap! (:voices eng) update (:path e) assoc :t (:t e) :onset (:onset e))))
    (sound! eng top action)))

(defn- sound!
  "note-on! for a voice that isn't hushed or soloed away."
  [eng top {:keys [e box]}]
  (let [progs (:program e)
        ;; notes between the keys sound on a channel of their own per bend (channels/micro-groups)
        groups (when (not= :drum (:kind e)) (channels/micro-groups (:pitches e) (:tune (:cc e))))
        layer  (fn [i p] (map-indexed (fn [j [bend ks]]
                                        (let [e' (assoc e :program p :pitches ks :micro-bend bend)]
                                          [e' (channel-for! eng [(:path e) (if (zero? j) i [i j])] p
                                                            (channels/bent (:cc e) bend))
                                           [(:path e) (if (zero? j) i [i j])]]))
                                      groups))
        layers (if (= :drum (:kind e))
                 (let [kit (:program e)
                       effects (merge channels/effect-defaults (select-keys (:cc e) (keys channels/effect-defaults)))
                       changed (into {} (remove (fn [[n v]] (= v (get @(:drum-effects eng) n)))) effects)
                       sends (cond-> {}
                               (not= kit @(:drum-kit eng)) (assoc :program kit)
                               (seq changed) (assoc :cc changed))]
                   (reset! (:drum-kit eng) kit)
                   (reset! (:drum-effects eng) effects)
                   [[e [(:channel e) (not-empty sends)]]])
                 (if (vector? progs)
                   (mapcat (fn [i p] (layer i p)) (range) progs)
                   (layer 0 progs)))
        midis (vec (for [[m [ch sends] layer] layers]
                     (let [midi (assoc m :channel ch :layer layer)]
                       (when ch
                         (send-midi-on! (:fs eng) midi sends)
                         (when-let [f @echo] (f midi))
                         (doseq [p (:pitches m)]
                           (swap! (:sounding eng) update-in [top [ch p]] (fnil inc 0))))
                       midi)))]
    (vreset! box midis)
    (when (contains? @(:voices eng) (:path e))
      (swap! (:voices eng) update (:path e) assoc :t (:t e) :onset (:onset e)))))

(defn- release-pitches!
  "top lets go of pitches on channel, once for each time they are listed. A note-off releases
   every note of a key on its channel, so it is sent only for a pitch nothing holds any more,
   neither top nor a voice sharing the channel."
  [eng top channel pitches]
  (let [left (swap! (:sounding eng)
                    (fn [s]
                      (reduce (fn [s p]
                                (let [n (dec (get-in s [top [channel p]] 0))]
                                  (if (pos? n) (assoc-in s [top [channel p]] n) (update s top dissoc [channel p]))))
                              s pitches)))
        free (into [] (comp (distinct) (remove (fn [p] (some #(% [channel p]) (vals left))))) pitches)]
    (when (seq free)
      (send-midi-off! (:fs eng) {:channel channel :pitches free}))))

(defn- note-off! [eng top {:keys [box]}]
  (doseq [{:keys [channel pitches]} @box
          :when channel]
    (release-pitches! eng top channel pitches)))

(defn- move!
  "Send controller n's value to the channels of box's notes, where each part is alone."
  [eng {:keys [box cc value]}]
  (doseq [{:keys [channel layer micro-bend]} @box
          :when channel
          :let [value (if (= cc :bend) (channels/bend-with value micro-bend) value)]]
    (let [r (volatile! false)]
      (swap! (:channels eng) (fn [pool] (let [[pool send?] (channels/move-control pool layer channel cc value)]
                                          (vreset! r send?) pool)))
      (when @r (send-midi-cc! (:fs eng) channel cc value)))))

(defn- repeat!
  "Sound again, at velocity, what box holds, into again for its note-off."
  [eng top {:keys [box again velocity]}]
  (let [midis (vec (filter :channel @box))]
    (doseq [{:keys [channel pitches] :as midi} midis]
      (send-midi-on! (:fs eng) (assoc midi :velocity velocity) nil)
      (doseq [p pitches]
        (swap! (:sounding eng) update-in [top [channel p]] (fnil inc 0))))
    (vreset! again midis)))

(defn- fire!
  "Perform one due action. A signal carries :at, the moment it is due
   (System/nanoTime), so an action can start a voice exactly there."
  [eng {:keys [type top e at] :as action}]
  (let [voice #(get @(:voices eng) (:path e) {:path (:path e) :root-path top})]
    (case type
      :on  (note-on! eng top action)
      :off (note-off! eng top action)
      :control (move! eng action)
      :echo (repeat! eng top action)
      :lift (lift-pedals! eng (:path e) (:lift e))
      :voice
      (if (= :start (:phase e))
        (swap! (:voices eng) update (:path e) merge
               {:path (:path e) :root-path top :algo (:algo e) :t (:t e) :onset (:onset e)})
        (do (release-voice-channel! eng (:path e))
            (swap! (:voices eng) dissoc (:path e))
            (when (= (:path e) top)
              (when-let [f @finished] (f top)))))
      :section
      (let [{:keys [id phase]} e]
        (swap! (:active-voices eng) update-in [top id] (fnil (if (= phase :enter) inc dec) 0))
        (signal! {:kind :section :id id :type (:type e) :phase phase :voice (voice) :at at}))
      :cell (when-let [f @on-cell] (f {:id (:id e) :cell (:cell e) :at at}))
      :bar  (signal! {:kind :bar :id (:n e) :phase :enter :voice (voice) :at at})
      :mark (signal! {:kind :mark :id [:mark (:count e) (:n e)] :phase :enter
                      :count (:count e) :voice (voice) :at at}))))

;; ============================================================
;; Streams
;; ============================================================

(defn- drop-voice!
  "Silence and forget top and everything it forked: its stream, its
   queued actions, its sounding notes (note-off now), its channels, and
   an :exit for every section it is still inside."
  [eng top]
  (swap! (:streams eng) dissoc top)
  (let [^PriorityQueue q (:queue eng)
        keep (remove #(= top (:top %)) (vec q))]
    (.clear q)
    (.addAll q keep))
  (doseq [[[ch p] n] (get @(:sounding eng) top)]
    (release-pitches! eng top ch (repeat n p)))
  (swap! (:sounding eng) dissoc top)
  (swap! (:open eng) (fn [m] (into {} (remove (fn [[path _]] (= top (vec (take (count top) path)))) m))))
  (doseq [[path v] @(:voices eng) :when (= top (:root-path v))]
    (release-voice-channel! eng path)
    (swap! (:voices eng) dissoc path))
  (let [open (get @(:active-voices eng) top)]
    (swap! (:active-voices eng) dissoc top)
    (doseq [[id n] open, _ (range n)]
      (signal! {:kind :section :id id :phase :exit :voice {:path top :root-path top}}))))

(defn- drop-all! [eng]
  (doseq [top (distinct (concat (keys @(:streams eng)) (keys @(:sounding eng))
                                (map :root-path (vals @(:voices eng)))))]
    (drop-voice! eng top))
  (.clear ^PriorityQueue (:queue eng)))

(defn- pull!
  "Queue every stream's events that fall within the lookahead of now."
  [eng now]
  (let [horizon (+ now (:lookahead-ns eng))]
    (doseq [top (keys @(:streams eng))]
      (loop []
        (when-let [{:keys [events origin]} (get @(:streams eng) top)]
          (let [s (try (seq events)
                       (catch Throwable t
                         (println "musics.engine: voice" top "stopped --" (.getMessage t))
                         ::failed))]
            (cond
              (= ::failed s) (drop-voice! eng top)
              (nil? s)       (swap! (:streams eng) dissoc top)
              (<= (+ origin (secs->ns (:t (first s)))) horizon)
              (do (schedule! eng top origin (first s))
                  (swap! (:streams eng) assoc-in [top :events] (rest s))
                  (recur)))))))))

(defn- fire-due! [eng now]
  (let [^PriorityQueue q (:queue eng)]
    (loop []
      (when-let [a (.peek q)]
        (when (<= (:at a) now)
          (.poll q)
          (try (fire! eng a)
               (catch Throwable t (println "musics.engine:" (.getMessage t))))
          (recur))))))

(def ^:private max-park-ns 5000000)

(defn- sender-loop [eng]
  (loop []
    (let [park (locking (:lock eng)
                 (let [^PriorityQueue q (:queue eng)
                       idle #(do (reset! (:running? eng) false) nil)]
                   (case @(:state eng)
                     :playing (let [now (System/nanoTime)]
                                (pull! eng now)
                                (fire-due! eng now)
                                (if (and (empty? @(:streams eng)) (.isEmpty q))
                                  (idle)
                                  (let [nxt (some-> (.peek q) :at (- (System/nanoTime)))]
                                    (max 0 (min (or nxt max-park-ns) max-park-ns)))))
                     :paused  max-park-ns
                     (idle))))]
      (when park
        (LockSupport/parkNanos (long park))
        (recur)))))

(defn- ensure-running!
  "Start the sender thread unless one is looping. Call holding :lock."
  [eng]
  (when (compare-and-set! (:running? eng) false true)
    (doto (Thread. ^Runnable (bound-fn [] (sender-loop eng)) "musics-sender")
      (.setDaemon true)
      (.start))))

;; ============================================================
;; Cut-over -- a voice onto what is committed now, at a boundary
;; ============================================================

(def ^:private cutovers
  "schedule-tx! action-id -> atom of the voice paths already cut over."
  (atom {}))

(defn- cutover
  "musics.events' :cutover hook: at a boundary armed by schedule-tx!, the
   voice continues with what is committed now -- once per voice."
  [st id phase]
  (if-let [done (some->> (conductor/scheduled-repeating id phase) (get @cutovers))]
    (if (contains? @done (:path st))
      st
      (do (swap! done conj (:path st))
          (assoc st :repo @(core-repo/registry))))
    st))

(defn schedule-tx!
  "Cut every voice over to what is committed now, each at its own next
   crossing of [id phase] -- (schedule-tx! :verse :exit): each voice
   leaving :verse continues with the latest commit. Decided as the
   boundary is computed (a lookahead before it sounds); each voice is
   cut over once. Stays armed until (musics.conductor/unschedule-repeating!
   id phase). Returns the action-id."
  [id phase]
  (let [action-id (gensym "cut-over")]
    (swap! cutovers assoc action-id (atom #{}))
    (conductor/register-action! action-id (fn [_] nil))
    (conductor/schedule-repeating! id phase action-id)
    action-id))

;; ============================================================
;; Voices -- queries and algorithm assignment
;; ============================================================

(defn playing-ids
  "The ids some voice is inside right now; #{} before any engine."
  ([] (playing-ids *engine*))
  ([eng] (if eng
           (into #{} (for [[_ ids] @(:active-voices eng) [id n] ids :when (pos? n)] id))
           #{})))

(defn voice-at
  "{:path :root-path :algo :t :onset} of the voice at path (a vector, or
   a keyword for a top-level one) -- as of its latest note -- or nil."
  ([path] (voice-at *engine* path))
  ([eng path] (when eng (get @(:voices eng) (->path path)))))

(defn assign-algo!
  "The algorithm the NEXT voice started at path gets when its play call
   names none -- never a voice already playing (whose :algo is fixed).
   Used to prepare a track (the GUI's Wall window)."
  ([path name] (assign-algo! *engine* path name))
  ([eng path name]
   (when eng (swap! (:algo-prepared eng) assoc (->path path) name))))

(defn algo-assignments
  "path -> name, as prepared by assign-algo!."
  ([] (algo-assignments *engine*))
  ([eng] (if eng (into {} @(:algo-prepared eng)) {})))

(defn live-algos
  "path -> name for every voice playing now."
  ([] (live-algos *engine*))
  ([eng] (if eng (into {} (map (fn [[p v]] [p (:algo v)])) @(:voices eng)) {})))

;; ============================================================
;; Transport
;; ============================================================

(defn stop!
  "Stop everything: sounding notes get their note-off now."
  ([] (reg/log! :stop!) (stop! *engine*))
  ([eng]
   (locking (:lock eng)
     (drop-all! eng)
     (reset! (:drum-kit eng) nil)       ; sent again on the next drum
     (reset! (:hushed eng) #{})
     (reset! (:solo eng) nil)
     (reset! (:state eng) :stopped))
   nil))

(defn pause!
  "Hold everything where it is; sounding notes keep sounding."
  ([] (reg/log! :pause!) (pause! *engine*))
  ([eng]
   (locking (:lock eng)
     (when (= :playing @(:state eng))
       (reset! (:paused-at eng) (System/nanoTime))
       (reset! (:state eng) :paused)))
   nil))

(defn resume!
  "Continue from where pause! held everything."
  ([] (reg/log! :resume!) (resume! *engine*))
  ([eng]
   (locking (:lock eng)
     (when (= :paused @(:state eng))
       (let [delta (- (System/nanoTime) @(:paused-at eng))
             ^PriorityQueue q (:queue eng)
             shifted (mapv #(update % :at + delta) q)]
         (swap! (:streams eng) update-vals #(update % :origin + delta))
         (.clear q)
         (.addAll q shifted)
         (reset! (:state eng) :playing)
         (ensure-running! eng))))
   nil))

(defn playing? ([] (playing? *engine*)) ([eng] (= :playing @(:state eng))))
(defn paused?  ([] (paused?  *engine*)) ([eng] (= :paused  @(:state eng))))
(defn stopped? ([] (stopped? *engine*)) ([eng] (= :stopped @(:state eng))))

;; ============================================================
;; Play
;; ============================================================

(defn- validate-algo-name! [name]
  (when (and name (not (wall/algo name)))
    (throw (ex-info (str "play: :algo tag references unregistered name " name
                         " -- check (algos), or start a live voice by that name first")
                    {:algo name}))))

(def ^:private validate-prefix 1000)

(defn- validate-ids!
  "Throw on what play can't play: an id that isn't there, an
   unregistered :algo, nil, a bare fn. Anything else it doesn't know
   (an inline :assignment node in sq'd material) plays as nothing.
   An uncounted seq may be endless ((cycle (sq :verse))), so only its
   first validate-prefix items are checked; a bad one later on ends
   that voice when the stream reaches it."
  [repo-now form]
  (cond
    (keyword? form)
    (when (nil? (get repo-now form))
      (throw (ex-info (str "No part found for id " form " -- check (ids); this id likely doesn't exist (a typo?).")
                      {:id form})))

    (compose/source-form? form) nil

    (compose/tagged-form? form)
    (let [[inner name] (compose/split-tag form)]
      (validate-algo-name! name)
      (validate-ids! repo-now inner))

    (or (set? form) (sequential? form))
    (doseq [item (cond->> (second (compose/form-tag+items form))
                   (not (counted? form)) (take validate-prefix))]
      (validate-ids! repo-now item))

    (nil? form)
    (throw (ex-info "play: don't know how to play nil -- expected a part id, a group vector, or material from sq"
                    {:form form}))

    (fn? form)
    (throw (ex-info (str "play: don't know how to play a bare function -- did you mean play-xf?"
                         " (play-xf f & args) applies f to each keyword id's own (sq id) before"
                         " playing, e.g. (play-xf #(times 5 (shuffle %)) :verse)")
                    {:form form}))))

(defn- validate-args! [eng args]
  (let [repo-now (compose/live-repo (:repo eng))]
    (doseq [a args] (validate-ids! repo-now a))))

(defn- split-call-args
  "[form algo] from (play Form) or (play Form :algo Name)."
  [args]
  (let [n (count args)]
    (cond
      (= n 1) [(first args) nil]
      (and (= n 3) (= :algo (second args))) [(first args) (nth args 2)]
      :else (throw (ex-info (str "play: expected (play Form) or (play Form :algo Name) -- got " n " args")
                            {:args (vec args)})))))

(defn- split-change-args
  "[args algo] -- a trailing :algo Name taken off play-change's args."
  [args]
  (let [n (count args)]
    (if (and (>= n 2) (= :algo (nth args (- n 2))))
      [(vec (take (- n 2) args)) (nth args (dec n))]
      [(vec args) nil])))

(defn- origin-now
  "Where a new voice's :t 0 is: now -- or, while paused, the moment the
   pause began, so resume! moves it on by exactly the pause."
  [eng]
  (if (= :paused @(:state eng)) @(:paused-at eng) (System/nanoTime)))

(defn- start-voice!
  "Start the top-level voice at path -- registered at once, so voice-at
   finds it as soon as play returns."
  [eng path form algo origin]
  (let [algo (or algo (get @(:algo-prepared eng) path))]
    (swap! (:voices eng) assoc path {:path path :root-path path :algo algo :t 0.0 :onset 0})
    (swap! (:streams eng) assoc path
           {:origin origin
            :events (ev/voice-events (:repo eng) form :path path :algo algo :cutover cutover)})))

(defn- occupied? [eng id]
  (or (contains? @(:streams eng) [id])
      (some #(= [id] (:root-path %)) (vals @(:voices eng)))))

(defn- next-track-id [eng]
  (or (some #(when-not (occupied? eng %) %) (compose/track-ids))
      (throw (ex-info "play: no free track id left (all :TA..:TZ and :TAA..:TZZ in use)" {}))))

(defn- mint!
  "Start form's top-level voices; its id, or for a #{}/(par ...) a set
   of (recursively) the same, lowest mean pitch first."
  [eng form algo origin]
  (if (compose/par-form? form)
    (let [repo (compose/live-repo (:repo eng))]
      (->> (seq form)
           (map #(compose/resolve-form-tag % algo))
           (map-indexed (fn [i [f a]] [i f a]))
           (sort-by (fn [[i f _]] [(compose/mean-pitch-rank (compose/form-pitch-source repo f)) i]))
           (map (fn [[_ f a]] (mint! eng f a origin)))
           (into #{})))
    (let [id (next-track-id eng)]
      (start-voice! eng [id] form algo origin)
      id)))

(defn- play-top-level! [eng form algo flush? & [origin]]
  (validate-args! eng [form])
  (validate-algo-name! algo)
  (locking (:lock eng)
    (when flush? (drop-all! eng))
    (let [origin (or origin (origin-now eng))
          ids    (mint! eng form algo origin)]
      (when-not (= :paused @(:state eng)) (reset! (:state eng) :playing))
      (ensure-running! eng)
      ids)))

(defn play
  "Play one Form, replacing whatever is playing -- (play Form) or
   (play Form :algo Name). Returns the voice's id (:TA), or for a #{} /
   (par ...) at the top a set of ids, nested as written.

     keyword           a committed part: :verse
     [Form+]           one after another
     #{Form+}          at once, each branch its own voice
     (par Form+)       the same, also for the same Form twice
     [Form :algo Name] Form through a registered algorithm (musics.wall)
     a :CONTEXT id     as an item of a group: its settings apply to the
                       group ([]: leading ones only)

     (play :verse)
     (play [:verse :chorus])
     (play #{:melody [:bass :algo :walk]})"
  [& args]
  (let [[form algo] (split-call-args args)]
    (play-top-level! *engine* form algo true)))

(defn play-add
  "Like play, but joins what is already playing."
  [& args]
  (let [[form algo] (split-call-args args)]
    (play-top-level! *engine* form algo false)))

(defn play-from!
  "Like play, on eng, but form's :t 0 is origin (System/nanoTime) -- for
   a conductor action replacing what plays at a boundary, origin the
   signal's :at, so the new voice starts exactly there. With join? true,
   like play-add: what plays goes on."
  [eng origin form & [join? algo]]
  (play-top-level! eng form algo (not join?) origin))

(defn busy?
  "Has eng a voice still going (playing or paused)?"
  ([] (busy? *engine*))
  ([eng] (boolean (and eng (or (seq @(:streams eng)) (seq @(:voices eng)))))))

(defn- replace-voice!
  "Replace the voice at path on eng with form (none: just stop it), its
   :t 0 at origin."
  [eng path form algo origin]
  (locking (:lock eng)
    (drop-voice! eng path)
    (if form
      (do (start-voice! eng path form algo (or origin (origin-now eng)))
          (when-not (= :paused @(:state eng)) (reset! (:state eng) :playing))
          (ensure-running! eng))
      (swap! (:hushed eng) disj path)))
  path)

(defn play-change
  "Replace only the voice at path with args (played one after another),
   optionally ending in :algo Name; no args just stops that voice.
     (play-change :TB :chorus)
     (play-change :myTrack :verse :algo :bright)"
  [path & args]
  (let [eng        *engine*
        [args algo] (split-change-args args)]
    (validate-args! eng args)
    (validate-algo-name! algo)
    (replace-voice! eng (->path path) (when (seq args) (vec args)) algo nil)
    nil))

(defn play-at!
  "Play form as the voice at path on eng, replacing only that voice (or
   adding it), its :t 0 at origin (System/nanoTime; now when nil),
   through the algo named algo if given."
  ([eng path form] (play-at! eng path form nil))
  ([eng path form origin] (play-at! eng path form origin nil))
  ([eng path form origin algo]
   (validate-args! eng [form])
   (validate-algo-name! algo)
   (replace-voice! eng (->path path) form algo origin)))

(defn stop-voice!
  "Stop only the voice at path on eng; the others go on."
  ([path] (stop-voice! *engine* path))
  ([eng path] (when eng (replace-voice! eng (->path path) nil nil nil))))

(defn hush!
  "Silence the voice at path, or let it sound again: it keeps its place."
  ([path] (hush! *engine* path))
  ([eng path]
   (when eng
     (let [path (->path path)]
       (swap! (:hushed eng) #(if (contains? % path) (disj % path) (conj % path)))
       (contains? @(:hushed eng) path)))))

(defn solo!
  "Let only the voice at path sound, the others keeping their place; again
   (or nil) and every voice sounds."
  ([path] (solo! *engine* path))
  ([eng path]
   (when eng
     (let [path (some-> path ->path)]
       (swap! (:solo eng) #(when (and path (not= % path)) path))
       @(:solo eng)))))

(defn hushed
  "{:hushed #{paths} :solo path-or-nil}."
  ([] (hushed *engine*))
  ([eng] (if eng {:hushed @(:hushed eng) :solo @(:solo eng)} {:hushed #{} :solo nil})))

(defn warm-up!
  "Play n near-silent notes (MIDI velocity 1, pitch 1) of note-ms each
   through eng, blocking until done -- run once after connecting so the
   first real notes don't pay for the JVM warming up."
  ([eng] (warm-up! eng 16 20))
  ([eng n note-ms]
   (let [ctx   (c/context)
         tempo (:default (data/quantity :tempo))
         dur   (/ (* (/ note-ms 1000.0) tempo) 240)
         dyn   (- 1 (:default (data/quantity :volume)))
         part  {:type :SEQ :id ::warmup :context ctx
                :children (vec (repeatedly n #(d/pitched ::warmup ctx dur [1] nil dyn nil false)))}
         path  [::warmup]]
     (locking (:lock eng)
       (swap! (:streams eng) assoc path
              {:origin (System/nanoTime) :events (ev/voice-events {} part :path path)})
       (reset! (:state eng) :playing)
       (ensure-running! eng))
     (loop [waited 0]
       (when (and (< waited 5000)
                  (locking (:lock eng)
                    (or (contains? @(:streams eng) path) (contains? @(:voices eng) path))))
         (Thread/sleep 5)
         (recur (+ waited 5))))
     (locking (:lock eng)
       (drop-voice! eng path)
       (when (empty? @(:streams eng)) (reset! (:state eng) :stopped)))
     nil)))

;; ============================================================
;; The output: what *engine* plays through
;; ============================================================

(defonce ^{:doc "The MIDI Receiver *engine* plays through, nil before connect!."}
  receiver (atom nil))
(defonce ^{:doc "Gervill's Synthesizer, when playing through it."}
  synth (atom nil))

(defn connect!
  "Open a MIDI output and make *engine* an engine playing the repo
   through it; again, it stops what plays and opens the output anew.
   (connect!)                    Gervill, Java's own synthesizer, with
                                 FluidR3_GM (musics.midi.gervill/default-soundfonts)
   (connect! :gervill)           the same
   (connect! :fluidsynth)        Fluidsynth, through VirMIDI (doc/md/setup.md)
   (connect! :gervill \"x.sf2\")  with that soundfont; :latency-ms n after
                                 it sets Gervill's buffer (default 30)
   Plays a near-silent warm-up burst first (warm-up!, ~1/3 s)."
  ([] (connect! :gervill))
  ([output & [soundfont & {:keys [latency-ms] :or {latency-ms 30}}]]
   (when-not (#{:fluidsynth :gervill} output)
     (throw (ex-info (str "connect: " (pr-str output) " -- :fluidsynth or :gervill") {:output output})))
   (when @receiver (stop!))
   (gervill/close @synth)
   (reset! synth nil)
   (if (= output :gervill)
     (let [s (gervill/open :soundfont soundfont :latency-ms latency-ms)]
       (when-let [m (gervill/no-soundfont-message soundfont)] (println "[musics]" m))
       (reset! synth s)
       (reset! receiver (.getReceiver ^javax.sound.midi.Synthesizer s)))
     (reset! receiver (live/open-receiver)))
   ;; a synth mu did not just open may still hold the tunings of last time
   (dotimes [ch 16]
     (live/retune @receiver ch (:tune channels/control-defaults)))
   (let [eng (engine @receiver (core-repo/registry) :ROOT)]
     (set-engine! eng)
     (warm-up! eng))
   (reg/log! :connect)
   (println "[musics] Connected:" (if (= output :gervill) "Gervill" "Fluidsynth"))))

(defn ensure-connected!
  "connect! unless connected already."
  []
  (when (nil? @receiver) (connect!)))

(defn disconnect!
  "Forget the MIDI output; what plays isn't stopped (stop! first)."
  []
  (reset! receiver nil)
  (gervill/close @synth)
  (reset! synth nil))

(defn soundfonts
  "The .sf2 files soundfont! loads by number, numbered from 0
   (musics.midi.gervill/soundfont-dirs)."
  []
  (vec (gervill/soundfonts)))

(defn soundfont!
  "Play through Gervill with the soundfont at path (~ for home), or the
   n-th of (soundfonts), connecting to Gervill first if playing through
   anything else; what plays goes on, in the new sounds. Returns the
   soundbank's name."
  [path-or-n]
  (let [path (if (integer? path-or-n)
               (or (get (soundfonts) path-or-n)
                   (throw (ex-info (str "soundfont: no number " path-or-n " -- soundfonts has "
                                        (count (soundfonts)))
                                   {:n path-or-n})))
               path-or-n)]
    (if @synth
      (gervill/load-soundfont! @synth path)
      (do (connect! :gervill path)
          (gervill/soundbank-name @synth)))))

(defn all-notes-off!
  "Silence every MIDI channel of the output."
  []
  (when-let [rcv @receiver]
    (doseq [ch (range 16)]
      (live/all-notes-off rcv ch))))

(defn play-connected
  "play, connecting first if nothing is connected."
  [& args]
  (ensure-connected!)
  (let [result (apply play args)]
    (reg/log! :play)
    result))

(defn play-add-connected
  "play-add, connecting first if nothing is connected."
  [& args]
  (ensure-connected!)
  (let [result (apply play-add args)]
    (reg/log! :play-add)
    result))
