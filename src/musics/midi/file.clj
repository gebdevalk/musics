(ns musics.midi.file
  "MIDI file generation and playback via javax.sound.midi + aplaymidi.
   Usage: refer to source comment block at end of file."
  (:require [clojure.java.shell :as shell]
            [clojure.java.io :as io]
            [musics.domain.resolve :as resolve]
            [musics.midi.channels :as channels]
            [musics.events :as ev]
            [musics.registries :as reg]
            [musics.repo :as repo])
  (:import [javax.sound.midi MidiSystem Sequence Track
            ShortMessage SysexMessage MetaMessage MidiEvent]
           [java.io File]))

;; ============================================================
;; MIDI event records
;; ============================================================

(defrecord MidiTEvent [tick channel pitch velocity duration])

(defrecord MidiProgramChange [tick channel program])

(defrecord MidiTempo [tick bpm])

(defrecord MidiTrack [events])

;; ============================================================
;; Convenience constructors
;; ============================================================

(defn note
  ([tick pitch duration] (->MidiTEvent tick 0 pitch 80 duration))
  ([tick channel pitch velocity duration]
   (->MidiTEvent tick channel pitch velocity duration)))

(defn program-change [tick channel program]
  (->MidiProgramChange tick channel program))

(defn tempo [tick bpm]
  (->MidiTempo tick bpm))

(defn track [& events]
  (->MidiTrack (vec (flatten events))))

;; ============================================================
;; Sequence building
;; ============================================================

(def ^:private default-division 480)

(defn- add-note-to-track!
  [^Track jtrack {:keys [tick channel pitch velocity duration]}]
  (let [on-msg  (ShortMessage. ShortMessage/NOTE_ON channel pitch velocity)
        off-msg (ShortMessage. ShortMessage/NOTE_OFF channel pitch 0)]
    (.add jtrack (MidiEvent. on-msg tick))
    (.add jtrack (MidiEvent. off-msg (+ tick duration)))))

(defn- add-program-change-to-track!
  [^Track jtrack {:keys [tick channel program]}]
  (let [msg (ShortMessage. ShortMessage/PROGRAM_CHANGE channel program 0)]
    (.add jtrack (MidiEvent. msg tick))))

(defn- add-tempo-to-track!
  [^Track jtrack {:keys [tick bpm]}]
  (let [mpq  (long (/ 60000000 bpm))
        data (byte-array [(unchecked-byte (bit-shift-right mpq 16))
                          (unchecked-byte (bit-shift-right mpq 8))
                          (unchecked-byte mpq)])
        msg  (MetaMessage.)]
    (.setMessage msg 0x51 data 3)
    (.add jtrack (MidiEvent. msg tick))))

(defn make-sequence
  [tracks & {:keys [division tempo-bpm]
             :or   {division default-division, tempo-bpm 120}}]
  (let [s (Sequence. Sequence/PPQ division)
        jt-tempo (.createTrack s)
        mpq  (long (/ 60000000 tempo-bpm))
        data (byte-array [(unchecked-byte (bit-shift-right mpq 16))
                          (unchecked-byte (bit-shift-right mpq 8))
                          (unchecked-byte mpq)])
        msg  (MetaMessage.)]
    (.setMessage msg 0x51 data 3)
    (.add jt-tempo (MidiEvent. msg 0))
    (doseq [mt tracks
            :let [jt (.createTrack s)]]
      (doseq [event (:events mt)]
        (cond
          (instance? MidiTEvent event)          (add-note-to-track! jt event)
          (instance? MidiProgramChange event) (add-program-change-to-track! jt event)
          (instance? MidiTempo event)         (add-tempo-to-track! jt event))))
    s))

;; ============================================================
;; Rendering a performance -- musics.events/events' output, as a file
;; ============================================================

(def ^:private ticks-per-sec 1000)

(defn- short-msg [cmd channel a b] (ShortMessage. (int cmd) (int channel) (int a) (int b)))

(defn- settle-note-offs!
  "A note-off releases every note of a key on its channel, whichever track it is on, so of the
   notes [on off note-off track] of one [channel pitch] that overlap, only the note-off of the
   one ending last is kept. One falling on the tick the next note starts, on another track, is
   moved a tick earlier: tracks are not ordered among themselves."
  [notes]
  (doseq [of-key (vals notes)]
    (loop [[[_ end ^MidiEvent off ^Track tr :as held] & more] (sort-by first of-key)]
      (when held
        (if-let [[on' end' ^MidiEvent off' ^Track tr'] (first more)]
          (cond
            (< on' end)
            (if (> end' end)
              (do (.remove tr off) (recur more))
              (do (.remove tr' off') (recur (cons held (rest more)))))

            (and (= on' end) (not (identical? tr tr')))
            (do (.setTick off (dec end)) (recur more))

            :else (recur more))
          nil)))))

(defn events->sequence
  "A Sequence from timed events (musics.events/events), one track per
   voice (:path), at 1000 ticks a second. A :note's channel comes from
   musics.midi.channels' pool, as the live engine's does: each part has a
   channel of its own while one is free, its program and CC sent only as
   they change, and gives it back when it ends. A :drum keeps channel 9. A :program
   vector (!i:40,73) plays the note once per program, each on its channel.
   A note starts at :t + :timing -- early is fine here -- moved and its
   velocity varied by :humanize (musics.domain.resolve/humanize,
   seeded by seed), and stops :dur-played later, unless :tied."
  [events & {:keys [seed] :or {seed 0}}]
  (let [s      (Sequence. Sequence/PPQ ticks-per-sec)
        rng    (java.util.Random. seed)
        tempo  (doto (MetaMessage.) (.setMessage 0x51 (byte-array [0x0F 0x42 0x40]) 3)) ; 60 bpm
        tracks (atom {})
        pool   (atom channels/empty-pool)
        dropped (atom 0)
        lent    (atom 0)   ; parts that had to play with another's settings
        kit    (atom nil)
        ;; the drum channel's reverb and chorus sends, as the synth starts
        wet    (atom channels/effect-defaults)
        open   (atom {})   ; voice path -> [[track channel pitch on]] a tie holds open
        held   (atom {})   ; voice path -> [[track channel layer]] of the note a tie holds
        notes  (atom {})   ; [channel pitch] -> [[on off note-off track]], for settle-note-offs!
        tick   #(long (Math/round (* (double %) ticks-per-sec)))
        note-off! (fn [^Track tr ch p on off]
                    (let [ev (MidiEvent. (short-msg ShortMessage/NOTE_OFF ch p 0) off)]
                      (.add tr ev)
                      (swap! notes update [ch p] (fnil conj []) [on off ev tr])))
        bend!    (fn [^Track tr ch v at]
                   (doseq [[c x] [[101 0] [100 0] [6 channels/bend-range] [38 0] [101 127] [100 127]]]
                     (.add tr (MidiEvent. (short-msg ShortMessage/CONTROL_CHANGE ch c x) at)))
                   (.add tr (MidiEvent. (short-msg ShortMessage/PITCH_BEND ch (bit-and v 0x7F) (bit-shift-right v 7)) at)))
        ;; what moves while a note sounds, where the part has the channel to itself
        moves!   (fn [targets start {:keys [moving dur-played dur-secs tied]} carried?]
                   (doseq [[n ramp] moving
                           [secs v] (if carried? ramp (rest ramp))
                           :when (< secs (max (if tied dur-secs dur-played) 1e-9))
                           [^Track tr ch layer micro] targets]
                     (let [v (if (= n :bend) (channels/bend-with v micro) v)
                           [p send?] (channels/move-control @pool layer ch n v)]
                       (when send?
                         (reset! pool p)
                         (if (= n :bend)
                           (bend! tr ch v (tick (+ start secs)))
                           (.add tr (MidiEvent. (short-msg ShortMessage/CONTROL_CHANGE ch n v) (tick (+ start secs)))))))))
        lift!    (fn [path controls at]
                   (let [[p lifted] (channels/lift-pedals @pool path controls)]
                     (reset! pool p)
                     (doseq [[ch n] lifted]
                       (.add ^Track (@tracks path)
                             (MidiEvent. (short-msg ShortMessage/CONTROL_CHANGE ch n 0) at)))))
        release! (fn [path at]
                   (doseq [[tr ch p on] (@open path)]
                     (note-off! tr ch p on at))
                   (swap! open dissoc path))]
    (.add (.createTrack s) (MidiEvent. tempo 0))
    (doseq [{:keys [kind phase path pitches program cc channel t dur-played tied] :as e} events]
      (cond
        (and (= kind :voice) (= phase :end))
        (do (release! path (tick (max 0.0 t)))
            (lift! path channels/holding-ccs (tick (max 0.0 t)))
            (swap! pool channels/release-voice path))

        ;; the note after a tied one goes on (its pitch is not used); the one that is not tied ends it
        (and (#{:note :rest} kind) (@open path))
        (do (moves! (@held path) (max 0.0 t) e true)
            (when-not tied (release! path (tick (max 0.0 (+ t dur-played))))))

        (and (= kind :rest) (seq (:lift e)))
        (lift! path (:lift e) (tick (max 0.0 t)))

        (and (#{:note :drum} kind) (seq pitches))
        (let [^Track tr (or (@tracks path) ((swap! tracks assoc path (.createTrack s)) path))
              [offset velocity] (resolve/humanize e #(.nextDouble rng))
              onset    (max 0.0 (+ t offset))
              on       (tick onset)
              groups   (when (= kind :note) (channels/micro-groups pitches (:tune cc)))
              taken    (volatile! [])
              channel-of (fn [layer program bend]
                           (let [[p ch sends lends] (channels/take-channel @pool [path layer] [program (channels/bent cc bend)])]
                             (reset! pool p)
                             (when lends (swap! lent inc))
                             (when ch (vswap! taken conj [tr ch [path layer] bend]))
                             (if ch
                               (do (when-let [prg (:program sends)]
                                     (.add tr (MidiEvent. (short-msg ShortMessage/PROGRAM_CHANGE ch prg 0) on)))
                                   (doseq [[n v] (:cc sends)]
                                     (case n
                                       :tune (let [b (channels/tuning-message ch v)]
                                               (.add tr (MidiEvent. (SysexMessage. b (alength b)) on)))
                                       :bend (bend! tr ch v on)
                                       (.add tr (MidiEvent. (short-msg ShortMessage/CONTROL_CHANGE ch n v) on)))))
                               (swap! dropped inc))
                             ch))
              played   (cond
                         (= kind :drum)    (for [ch [channel] p pitches] [ch p])
                         :else             (for [[j [bend ks]] (map-indexed vector groups)
                                                 ch (if (vector? program)
                                                      (keep-indexed (fn [i pr] (channel-of (if (zero? j) i [i j]) pr bend)) program)
                                                      (keep identity [(channel-of (if (zero? j) 0 [0 j]) program bend)]))
                                                 p ks]
                                             [ch p]))]
          (when (= kind :drum)
            (let [effects (merge channels/effect-defaults (select-keys cc (keys channels/effect-defaults)))]
              (doseq [[n v] effects :when (not= v (get @wet n))]
                (.add tr (MidiEvent. (short-msg ShortMessage/CONTROL_CHANGE channel n v) on)))
              (reset! wet effects)))
          (when (and (= kind :drum) (not= program @kit))
            (reset! kit program)
            (.add tr (MidiEvent. (short-msg ShortMessage/PROGRAM_CHANGE channel program 0) on)))
          (let [targets (do (dorun played) @taken)]
            (when (and tied (not= kind :drum))
              (swap! held assoc path targets))
            (moves! targets onset e false))
          (doseq [[ch p] played]
            (.add tr (MidiEvent. (short-msg ShortMessage/NOTE_ON ch p velocity) on))
            (if (and tied (not= kind :drum))
              (swap! open update path (fnil conj []) [tr ch p on])
              (note-off! tr ch p on (tick (+ onset dur-played))))
            (when (or (= kind :drum) (not tied))
              (doseq [[secs v] (resolve/echoes (assoc e :velocity velocity))
                      :let [again (tick (+ onset secs))]]
                (.add tr (MidiEvent. (short-msg ShortMessage/NOTE_ON ch p v) again))
                (note-off! tr ch p again (tick (+ onset secs dur-played)))))))))
    (settle-note-offs! @notes)
    (when (pos? @lent)
      (println "musics.midi.file:" @lent "parts play with another's settings -- no channel free"))
    (when (pos? @dropped)
      (println "musics.midi.file:" @dropped "notes left out -- every channel taken, none with their instrument"))
    s))

;; ============================================================
;; File I/O
;; ============================================================

(defn write-midi
  [^Sequence seq ^File file]
  (MidiSystem/write seq (if (> (count (.getTracks seq)) 1) 1 0) file)
  file)

(defn write-events
  "Render timed events (musics.events/events) to a MIDI file; returns the
   File. Options as events->sequence."
  [events file & opts]
  (write-midi (apply events->sequence events opts) (io/file file)))

(defn write-midi-temp
  [^Sequence seq]
  (let [f (File/createTempFile "musics-" ".mid")]
    (write-midi seq f)))

;; ============================================================
;; Playback via aplaymidi -> Fluidsynth
;; ============================================================

(def ^:private default-fluidsynth-port "128:0")

(defn play
  ([^Sequence seq]
   (play seq nil))
  ([^Sequence seq {:keys [port file]}]
   (let [port   (or port default-fluidsynth-port)
         f      (if file (io/file file) (write-midi-temp seq))
         path   (.getAbsolutePath f)
         result (shell/sh "aplaymidi" "-p" port path)]
     (when (nil? file)
       (try (.delete f) (catch Exception _)))
     result)))

;; ============================================================
;; High-level helpers
;; ============================================================

(defn pitches->track
  [pitches & {:keys [channel velocity] :or {channel 0 velocity 80}}]
  (loop [remaining pitches
         tick      0
         events    []]
    (if-let [[pitch dur] (first remaining)]
      (recur (rest remaining)
             (+ tick dur)
             (conj events (->MidiTEvent tick channel pitch velocity dur)))
      (->MidiTrack (vec events)))))

(defn chord->notes
  [tick channel pitches velocity duration]
  (vec (for [p pitches] (->MidiTEvent tick channel p velocity duration))))

;; ============================================================
;; REPL smoke-test
;; ============================================================

(comment
  (let [notes [[60 240] [62 240] [64 240] [65 240]
               [67 240] [69 240] [71 240] [72 240]]
        trk   (pitches->track notes)
        seq   (sequence [trk])]
    (write-midi seq (java.io.File. "/tmp/scale.mid"))
    (play seq))

  (let [arp  (pitches->track [[60 360] [64 360] [67 360] [72 720]])
        seq  (sequence [arp])]
    (play seq))
  )
(defn render
  "Write what (play form) would perform to a MIDI file, no clock
   involved; returns the File. :until (seconds) cuts endless material
   off; :algo as play; :seed for :humanize's jitter.
     (render :verse \"verse.mid\")"
  [form file & {:keys [until algo seed] :or {seed 0}}]
  (reg/log! :render)
  (write-events (cond->> (ev/events (repo/registry) form :algo algo)
                  until (take-while #(< (:t %) until)))
                file :seed seed))
