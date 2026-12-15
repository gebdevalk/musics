(ns ^:repl musics.microtone-test
  "Pitches between the keys: c%25 (a percent of a semitone), a fractional MIDI number as a note
   (60.25/4), how they print and read back, and how they sound: a pitch bend on a channel of its
   own for each distinct bend, the range set first (musics.midi.channels/micro-groups)."
  (:require [clojure.string :as str]
            [musics.common.music-elements :as el]
            [musics.common.tuning :as tn]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [musics.midi.channels :as ch]
            [musics.midi.file :as midi-file]
            [musics.mu.eval :as e]
            [musics.mu.library]
            [musics.mu.material :as mt]
            [musics.mu.print :as p]
            [musics.test-support :refer [with-fresh-session]])
  (:import (javax.sound.midi ShortMessage)))

(use-fixtures :each (fn [t] (with-fresh-session (t))))

(defn- mu [text] (peek (e/run-text [] text)))
(defn- run [text] (p/show (mu text)))

(deftest a-percent-of-a-semitone-after-a-note
  (is (= "[C4/4 C4%25 D4%-14 E4%50/8]" (run "[c4 c%25 d%-14 e%50/8]")))
  (is (= "[C4%25/4 D4 E4]" (run "[c%25 d e]")) "the cents are its note's alone: d follows c, not c%25")
  (is (= "[C4%25/4 D4%10]" (run "[C4%25/4 D4%10]")) "an absolute pitch too, a duration after the slash")
  (is (= "[C4%25/4 <C4%25 E4 G4>]" (run "[C4%25/4 <c%25 e g>4]")) "in a chord")
  (is (= "[D#4%-46/4 D4]" (run "[c%254 d]")) "up to three digits: 254 percent")
  (is (= "[C4%25/4~ C4%25]" (run "[c%25~ c%25]")) "ties keep"))

(deftest a-pitch-between-the-keys-is-a-ratio-of-semitones
  (is (= [241/4 3093/50] (vec (mu "[c%25 d%-14] pitches"))) "exact: 60.25 and 61.86")
  (is (re-find #"D&4%25/4 E&4%-14\]$" (run "[c%25 d%-14] 1 +")) "transposing adds a semitone and keeps the cents")
  (is (= "[E4%-25/4 D4%25 C4%25]" (run "[c%25 d%25 e%-25] [R]")))
  (is (= "[C4%25/4 G#3%50]" (run "[c%25 e] [I]")) "inversion mirrors about the pitch, halfway rounding down")
  (is (= 3/4 (mu "[c%25 d e] duration"))))

(deftest a-fractional-midi-number-is-a-note
  (is (= "[C4%25/4 E4%50/8 D4]" (run "[60.25/4 64.5/8 d]")) "with a decimal point, in a seq")
  (is (= "[C4%25/4]" (run "[60.25/4]")))
  (is (thrown-with-msg? Exception #"127" (e/run-text [] "[130.5/4 c]")) "above the top key")
  (testing "whole numbers stay data written without its quote"
    (is (thrown-with-msg? Exception #"numbers in a list are data" (e/run-text [] "[1 2 3]")))))

(deftest whole-and-fractional-numbers-mix-in-data
  (is (= "'[60.25 62]" (run "'[60.25 62]")))
  (is (= [1/4 1/8] (mapv #(rationalize %) (mu "'[0.25 0.125]"))))
  (is (= "[C4%25/4 D4/8]" (run "'[1/4 1/8] '[60.25 62] zip")) "zip takes it as pitches")
  (is (thrown-with-msg? Exception #"mixes" (e/run-text [] "'[1/4 0.5]")) "a ratio and a float are still two kinds"))

(deftest notes-between-the-keys-are-grouped-by-their-bend
  (is (= [[nil [60 62]]] (ch/micro-groups [60 62])) "whole keys: one group, no bend")
  (is (= [[9216 [60]]] (ch/micro-groups [241/4])) "a quarter of a semitone is a quarter of 4096 above the centre")
  (is (= [[9216 [60 64]] [nil [67]] [7168 [62]]]
         (ch/micro-groups [241/4 257/4 67 (- 62 1/4)]))
      "notes of one bend sound together, in order of first appearance")
  (is (= [[nil [60]]] (ch/micro-groups [60.0])) "a whole float is a whole key")
  (is (= [[10240 [60]]] (ch/micro-groups [121/2])) "halfway goes to the key below, bent up"))

(deftest a-bent-channel-goes-back-to-the-centre
  (let [pool (-> ch/empty-pool (ch/take-channel [:TA 0] [0 {10 64 :bend 9216}]) first)
        [_ c sends] (ch/take-channel pool [:TA 0] [0 {10 64}])]
    (is (= 1 c) "alone, it stays on its channel")
    (is (= {:cc {:bend 8192}} sends) "and is bent back, nothing else sent")))

(defn- messages
  "[tick command channel d1 d2] of the ShortMessages render writes for x (mu text)."
  [x]
  (let [s (midi-file/events->sequence (mt/events (peek (e/run-text [] x))))]
    (sort-by first
             (for [tr (.getTracks s) i (range (.size tr))
                   :let [ev (.get tr i) m (.getMessage ev)] :when (instance? ShortMessage m)]
               [(.getTick ev) (.getCommand ^ShortMessage m) (.getChannel ^ShortMessage m)
                (.getData1 ^ShortMessage m) (.getData2 ^ShortMessage m)]))))

(deftest render-bends-each-microtone-on-a-channel-of-its-own
  (let [msgs   (messages "[<A3%25 C4%-14 E4>1]")
        bends  (for [[_ c ch d1 d2] msgs :when (= c ShortMessage/PITCH_BEND)] [ch (+ d1 (* 128 d2))])
        ons    (for [[_ c ch d1] msgs :when (= c ShortMessage/NOTE_ON)] [ch d1])
        range! (for [[_ c ch d1 d2] msgs :when (and (= c ShortMessage/CONTROL_CHANGE) (= d1 6))] [ch d2])]
    (is (= 3 (count (distinct (map first ons)))) "three bends (up 25, down 14, none): three channels")
    (is (= #{9216 7619} (set (map second bends))) "9216 is 8192 + a quarter of 4096; 7619, 14 cents below")
    (is (= (set (map first bends)) (set (map first range!))) "each bent channel was told the range first")
    (is (every? #(= ch/bend-range (second %)) range!))
    (is (= #{57 60 64} (set (map second ons))) "the keys themselves: A3, C4, E4")))

(deftest render-leaves-whole-notes-alone
  (is (empty? (for [[_ c] (messages "[c d e f g]") :when (= c ShortMessage/PITCH_BEND)] c)) "no bend, no range")
  (testing "a note on a key after a bent one is bent back"
    (let [bends (for [[_ c _ d1 d2] (messages "[A3%25/4 A3]") :when (= c ShortMessage/PITCH_BEND)] (+ d1 (* 128 d2)))]
      (is (= [9216 8192] bends) "the voice, alone on its channel, is bent back before the next note"))))

(defn- sounded
  "The pitches of the notes x (mu text) plays."
  [x]
  (mapv :pitches (filter #(= :note (:kind %)) (mt/events (mu x)))))

(deftest a-degree-is-a-step-of-the-keys-scale
  (is (= [[60] [64] [67]] (sounded "S[1 3 5]")) "C major without a key; 1 is the tonic in middle C's octave")
  (is (= [[62] [66] [69]] (sounded "S[!K:D.major 1 3 5]")) "D F# A")
  (is (= [[69] [72] [76] [81]] (sounded "S[!K:A.minor 1 3 5 8]")) "8 is the tonic an octave up")
  (is (= [[60] [59] [57]] (sounded "S[1 0 -1]")) "0 and below go under the tonic")
  (is (= [[62 66 69]] (sounded "S[!K:D.major <1 3 5>]")) "a chord")
  (is (= [[125/2]] (sounded "S[!K:D.major 1%50]")) "cents on top of the degree"))

(deftest degrees-print-as-degrees
  (is (= "S[1/4 3 5]" (run "S[1 3 5]")))
  (is (= "S[1/4 0 -1 8 <1 3 5>2 r 3%-14]" (run "S[1 0 -1 8 <1 3 5>2 r 3%-14]")))
  (is (= "S[1/4 S[5 3] 2]" (run "S[1 S[5 3] 2]")) "nested in degrees")
  (is (= "{S[1/4 2] S[5 6]}" (run "{S[1 2] S[5 6]}")) "parts")
  (is (= "S[5/4 3 1]" (run "S[1 3 5] [R]")) "a word that only moves notes keeps them degrees")
  (is (re-find #"D4/4 F#4\]$" (run "S[1 3] 2 +")) "one that changes their pitch leaves notes")
  (is (= [60 64] (vec (mu "S[1 3] pitches"))) "words see the pitches of the key they were written in"))

(deftest a-degree-seq-that-is-not-one
  (is (thrown-with-msg? Exception #"can't read" (e/run-text [] "S{1 2}")))
  (is (thrown-with-msg? Exception #"can't read" (e/run-text [] "[$1]")))
  (is (thrown-with-msg? Exception #"note names or degrees, not both" (e/run-text [] "[c d S[5 3]]"))))

(deftest degree-seqs-can-be-gathered-and-wrapped
  (is (= "S[!mf 1/4 2 3]" (run "S[1 2 3] !mf with")))
  (is (= "S[!tuning:just 1/4 2 3]" (run "S[1 2 3] ^{ !tuning:just } with")))
  ;; stored by an input of its own: an input's literals are read before it runs
  (mu "S[1 2 3] :tune R!")
  (mu "[c d e] :n R!")
  (is (= [60 62 64 60 62 64] (vec (mu "[:tune :tune] ^{ !tuning:just } with pitches")))
      "stored parts too, each time they come")
  (is (= [60 62 64 60 62 64] (vec (mu "[:n :n] !mf with pitches"))) "of notes as well")
  (is (= "[!mf :n :n]" (run "[:n :n] !mf with")) "stored parts stay references")
  (is (= "[[a: C4/4 D4] :a]" (run "[[a: c d] :a]")) "one written out here is named the second time")
  (is (= 6 (count (sounded "S[1 2 3] 2 times"))))
  (is (= [[62] [64]] (sounded "[!K:D.major S[1 2]]")) "a [ ] of degree seqs, no notes of its own")
  (is (thrown-with-msg? Exception #"degree 200 .* off the MIDI keys" (doall (sounded "S[200]")))))

(defn- heard-throw [x] (mt/events (mu x)) (doall (sounded x)))

(defn- heard
  "The pitches x plays, to two decimals."
  [x]
  (mapv (fn [ps] (mapv #(/ (Math/round (* 100.0 %)) 100.0) ps)) (sounded x)))

(deftest a-tuning-retunes-the-keys-as-they-play
  (is (= [[60.0] [63.86] [67.02]] (heard "[!tuning:just c e g]")) "pure third and fifth on C")
  (is (= [[62.0] [64.04] [65.86]] (heard "[!K:D.major !tuning:just d e f]")) "the table starts on the tonic")
  (is (= [[61.12] [63.86] [65.9]] (heard "[!K:D.major !tuning:just.C d& e f]")) "or where it is told")
  (is (= [[63.86]] (heard "[!tuning:just e]")))
  (is (= [[64.0]] (heard "[!tuning:just !tuning:12edo e]")))
  (is (= [[64.08]] (heard "[!tuning:pythagorean e]")))
  (is (= [[60.0 63.86 66.97]] (heard "[!tuning:meantone <c e g>]")))
  (is (= [[64.11]] (heard "[!tuning:just e%25]")) "cents on top of the tuned key")
  (is (= [[61.86]] (heard "[!tuning:just d%-18]")) "from the nearer key's place")
  (is (= [[63.86]] (heard "[!tuning:just 64.0]")) "numbers too")
  (is (= [[60.0] [63.86] [67.02]] (heard "S[!tuning:just 1 3 5]")) "and degrees")
  (is (= [[60.0] [63.86]] (heard "[c e] ^{ !tuning:just } with")) "a context around")
  (is (= [[76.0]] (heard "[!tuning:12edo e']"))))

(deftest a-tuning-of-one-fifth-follows-the-spelling
  (is (= [[61.14]] (heard "[!tuning:pythagorean c#]")) "seven pure fifths up, not the D& below")
  (is (= [[61.14] [60.9]] (heard "[!tuning:pythagorean c# d&]")) "C# above D&")
  (is (= [[60.76] [61.17]] (heard "[!tuning:meantone c# d&]")) "and below it in meantone")
  (is (= [[56.14]] (heard "[!tuning:meantone a&]")) "an A& written is an A&")
  (is (= [[55.73]] (heard "[!tuning:meantone g#]")) "a G# written is a G#")
  (is (= [[60.0 63.79 66.95]] (heard "[!tuning:19edo <c e g>]")))
  (is (= [[60.0 63.87 66.97]] (heard "[!tuning:31edo <c e g>]")))
  (is (= [[62.0] [65.86] [68.97]] (heard "[!K:D.major !tuning:meantone d f a]")) "F# by the key, from D")
  (is (= [[62.0] [65.86]] (heard "[!t:2 !tuning:meantone c e]")) "a transpose keeps the intervals")
  (is (= [[61.17] [63.86]] (heard "[!tuning:meantone.C d& 64.0]")) "a number takes the key's spelling")
  (is (= [[60.76 61.17]] (heard "[!tuning:meantone <c# d&>]")) "both at once")
  (is (= (sounded "[c e g]") (sounded "[!tuning:12edo c e g]")))
  (is (= "[!tuning:19edo C4/4]" (run "[!tuning:19edo c]")))
  (is (thrown-with-msg? Exception #"8edo has no fifth" (e/run-text [] "[!tuning:8edo c]"))))

(deftest steps-of-a-division-are-written-with-a-caret-and-an-underscore
  (is (= [[60.0] [60.5] [61.0] [61.5] [62.0]] (heard "[!tuning:24edo c c^ c^^ c^^^ d]")) "a quarter tone a step")
  (is (= [[61.0] [61.0]] (heard "[!tuning:24edo c^^ d__]")) "c^^ and d__ are one pitch")
  (is (= [[60.0] [60.0] [62.0]] (heard "[!tuning:12edo c d__ c^^]")) "a step is a semitone in 12edo")
  (is (= [[60.0] [60.63] [61.26] [61.89]] (heard "[!tuning:19edo c c^ d_ d]")) "19edo: a tone is three steps")
  (is (= [[60.0] [60.39] [61.16] [61.94]] (heard "[!tuning:31edo c c^ d__ d]")) "31edo: five to a tone, d at its fifths")
  (is (= [[61.5] [62.0]] (heard "[!K:D.major !tuning:24edo c^ d]")) "the key's C# and a step")
  (is (= [[60.5] [60.6] [72.5]] (heard "[!tuning:24edo C^4/ c^%10 c^']")) "with an octave and with cents")
  (is (= [[60.5 63.0]] (heard "[!tuning:24edo <c^ e__>]")) "in a chord")
  (is (= "[!tuning:24edo C^4/4 D__4 C^^4 <C^3 E_3>]" (run "[!tuning:24edo c^ d__ c^^4 <C^3 E_3>]")) "written back as written")
  (is (thrown-with-msg? Exception #"meantone has none" (heard-throw "[!tuning:meantone c^]")))
  (is (thrown-with-msg? Exception #"just has none" (heard-throw "[!tuning:just c^]")))
  (is (thrown-with-msg? Exception #"can't read" (e/run-text [] "[!tuning:24edo c#^]")) "a step mark and an accidental do not meet"))

(deftest a-scala-file-is-a-scale-of-a-key
  (is (= [[62.0] [64.4] [66.8] [74.0]] (heard "S[!K:D.slendro 1 2 3 6]")) "five steps of 240 cents from D, 6 an octave up")
  (is (= [[60.0] [61.33] [62.67]] (heard "S[!K:C.pelog 1 2 3]")))
  (is (= [[60.0] [60.22] [60.53] [71.78] [72.0]] (heard "S[!K:C.partch 1 2 3 43 44]")) "any number of pitches, 43 here")
  (is (= "D.slendro" (run "D.slendro")) "a key prints by name")
  (is (= "[D4/4 E4%40 G4%-20 A4%20 C5%-40]" (run "D.slendro scale")) "its scale, the cents on the notes")
  (is (= "[D4/4 G4%-20 C5%-40]" (run "'[0 2 4] D.slendro degrees")) "degrees of it")
  (is (= (sounded "[c d e]") (sounded "[!K:D.slendro c d e]")) "letters have no accidental to imply")
  (is (thrown-with-msg? Exception #"1 to 12" (e/run-text [] "[!tuning:partch c]")) "a tuning has twelve keys at most")
  (is (nil? (el/parse-key "D.nope"))))

(deftest more-meantones-are-fifths
  (is (= [[60.0] [63.79] [66.95]] (heard "[!tuning:salinas c e g]")) "third-comma: pure minor thirds")
  (is (= [[60.0] [63.83] [66.96]] (heard "[!tuning:zarlino c e g]")))
  (is (= [[60.0] [63.93] [66.98]] (heard "[!tuning:silbermann c e g]"))))

(deftest the-table-follows-a-transpose
  (is (= [[62.0] [65.86]] (heard "[!t:2 !tuning:just c e]")) "C's third, a tone up, is as pure"))

(deftest drums-are-left-alone
  (is (= (sounded "[x4\\kick x]") (sounded "[!tuning:just x4\\kick x]"))))

(deftest a-tuning-is-written-back
  (is (= "[!tuning:just.D C4/4]" (run "[!tuning:just.D c]")))
  (is (= "just.D" (run "[!tuning:just.D c] :tuning setting")) "a setting prints by name")
  (is (= "^{ !tuning:just !tuning:meantone@1 }" (run "| :duration '[1/1 1/1] :tuning '[\"just\" \"meantone\"] >ctx")))
  (is (thrown-with-msg? Exception #"no tuning nope: 12edo, just" (e/run-text [] "[!tuning:nope c]"))))

(deftest a-scala-file-of-twelve-pitches-is-a-tuning
  (let [scl   (str "! a comment\ntwelve\n 12\n!\n"
                   (str/join "\n" (concat ["100.0" "9/8 a ratio" "300." "400.0" "500.0" "600.0" "700.0"
                                           "800.0" "900.0" "1000.0" "1100.0"]
                                          ["2/1"]))
                   "\n")
        cents (tn/parse-scl scl)]
    (is (= 12 (count cents)))
    (is (= 0.0 (first cents)))
    (is (< 203.9 (nth cents 2) 203.92))
    (is (thrown-with-msg? Exception #"1 to 12 pitches an octave, this scale has 19" (tn/parse-scl "n\n19\n2/1\n")))
    (is (thrown-with-msg? Exception #"the last the octave" (tn/parse-scl "five\n5\n100.\n200.\n2/1\n")))
    (let [f (java.io.File. "tunings/mu-test.scl")
          made (not (.isDirectory (.getParentFile f)))]
      (.mkdirs (.getParentFile f))
      (try (spit f scl)
           (is (= [[62.04]] (heard "[!tuning:mu-test d]")))
           (finally (.delete f) (when made (.delete (.getParentFile f))))))))

(deftest the-tunings-that-come-with-mu-read
  (let [names (for [f (.listFiles (java.io.File. "resources/musics/tunings")) :when (str/ends-with? (.getName f) ".scl")]
                (str/replace (.getName f) ".scl" ""))]
    (is (= ["divine9" "harmonics" "kirnberger" "partch" "pelog" "rast" "septimal" "slendro" "vallotti" "werckmeister" "young"]
           (sort names)))
    (is (= 43 (count (tn/scale-steps "partch"))) "partch is a scale of 43, not a tuning of twelve keys")
    (doseq [n (remove #{"partch"} names)
            :let [cents (:cents (tn/tuning n))]]
      (is (and (= 12 (count cents)) (apply <= cents) (< (- (last cents) (first cents)) 1200)) n))))

(deftest divine-9-sounds-its-own-frequencies
  (let [hz (fn [note] (* 440.0 (Math/pow 2.0 (/ (- (ffirst (sounded (str "[!tuning:divine9 " note "]"))) 69) 12.0))))]
    (is (< (abs (- (hz "60.0") 253.125)) 0.001))
    (is (< (abs (- (hz "69.0") 427.1484375)) 0.001))
    (is (< (abs (- (hz "64.0") 321.865081787)) 0.001))))

(defn- with-files
  "Run f with the files of m (name -> text) in tunings/, removed after."
  [m f]
  (let [dir   (java.io.File. "tunings")
        made  (.mkdirs dir)
        files (vec (for [[n text] m] (let [file (java.io.File. dir ^String n)] (spit file text) file)))]
    (try (f)
         (finally (run! #(.delete ^java.io.File %) files)
                  (when made (.delete dir))))))

(deftest a-file-of-your-own-comes-first
  (with-files {"slendro.scl" "mine\n1\n2/1\n"}
    (fn [] (is (= [[60.0] [60.0]] (heard "[!tuning:slendro c d]")) "one pitch an octave: all C")))
  (is (= [[60.0] [62.4]] (heard "[!tuning:slendro c d]")) "the one that comes with mu"))

(deftest fewer-than-twelve-steps-are-laid-on-the-keys
  (is (= [[60.0] [62.4] [64.8] [67.2] [69.6] [72.0]]
         (heard "S[!K:C.pentatonic-major !tuning:slendro 1 2 3 4 5 6]")) "five steps on C D E G A")
  (is (= [[62.4] [62.4] [64.8]] (heard "[!tuning:slendro d e& e]")) "a key left out plays the one below")
  (is (= [[62.0] [64.4]] (heard "[!K:D.pentatonic-major !tuning:slendro d e]")) "from the tonic")
  (is (= [[60.0] [61.33] [62.67] [65.33] [66.67]] (heard "[!tuning:pelog c d e f g]")) "seven on the white keys"))

(defn- kbm
  "A .kbm of twelve keys: middle C, the reference key and its frequency, the octave's degree."
  [note frequency octave degrees]
  (str/join "\n" (concat ["! a mapping" "12" "0" "127" "60" (str note) (str frequency) (str octave)] degrees)))

(deftest a-kbm-says-which-key-plays-which-step
  (let [scl "two\n2\n600.\n2/1\n"]
    (with-files {"mu-map.scl" scl
                 "mu-map.kbm" (kbm 60 261.6255653 2 ["0" "x" "x" "x" "x" "1"])}
      (fn []
        (is (= [[60.0] [60.0] [66.0] [66.0] [72.0]] (heard "[!tuning:mu-map c e f b c]")))
        (is (= [[60.0] [66.0]] (heard "[!K:D.major !tuning:mu-map c f]")) "its start, not the tonic")
        (is (= "[!tuning:mu-map C4/4]" (run "[!tuning:mu-map c]")))))
    (with-files {"mu-ref.scl" scl "mu-ref.kbm" (kbm 69 415.3047 2 (map str (concat [0] (repeat 8 0) [1 1 1])))}
      (fn [] (is (= [[68.0]] (heard "[!tuning:mu-ref 69.0]")) "the reference key at its frequency")))
    (with-files {"mu-bad.scl" scl "mu-bad.kbm" "5\n0\n127\n60\n60\n440.0\n2\n"}
      (fn [] (is (thrown-with-msg? Exception #"mu-bad.kbm: a mapping of 12 keys" (tn/tuning "mu-bad")))))))

(deftest the-frequency-of-a
  (let [hz (fn [text] (* 440.0 (Math/pow 2.0 (/ (- (ffirst (sounded text)) 69) 12.0))))
        near (fn [a b] (< (abs (- a b)) 0.001))]
    (is (near (hz "[69.0]") 440.0))
    (is (near (hz "[!a4:432 69.0]") 432.0))
    (is (near (hz "[!a4:432 57.0]") 216.0) "every note with it")
    (is (near (hz "[!a4:432 !tuning:just 60.0]") (* 432 (Math/pow 2.0 (/ -9 12.0)))) "the grid a tuning stands on")
    (is (near (hz "[!tuning:divine9 69.0]") 427.1484375) "a tuning's own frequency")
    (is (near (hz "[!tuning:divine9 !a4:432 69.0]") 432.0) "written here, it wins")
    (is (near (hz "[!tuning:divine9 !a4:432 60.0]") (/ 432.0 (/ 27 16))) "the tuning's intervals kept")
    (is (= (sounded "[x4\\kick x]") (sounded "[!a4:432 x4\\kick x]")) "drums are not pitched")
    (is (= "[!a4:432 C4/4]" (run "[!a4:432 c]")))
    (is (thrown-with-msg? Exception #"a4 is 300..600" (e/run-text [] "[!a4:43 c]")))))

(deftest a-channel-taken-again-goes-back-to-the-defaults
  (let [[p c _] (ch/take-channel (assoc ch/empty-pool :free [1]) [:a 0] [0 {10 64 :bend 9000 91 127}])
        p (ch/release-voice p :a)
        [p2 c2 sends] (ch/take-channel p [:b 0] [0 {10 64}])]
    (is (= c c2))
    (is (= {:program 0 :cc {10 64 :bend 8192 91 40}} sends) "the synth kept both")
    (is (= {:program 0 :cc {10 64}} (last (ch/take-channel (ch/release-voice p2 :b) [:c 0] [0 {10 64}])))
        "once is enough")))

(deftest a-borrowed-channel-is-one-at-the-same-pitch
  (let [tune (assoc (vec (repeat 12 0.0)) 4 -14.0)
        pool (assoc ch/empty-pool :free [1 2 3])
        [pool] (ch/take-channel pool [:a 0] [40 {10 64}])
        [pool] (ch/take-channel pool [:b 0] [40 {10 64 :tune tune}])
        [pool] (ch/take-channel pool [:c 0] [40 {10 64 :bend 9216}])
        borrowed (fn [cc] (second (ch/take-channel pool [:d 0] [40 cc])))]
    (is (= 1 (borrowed {10 0})))
    (is (= 2 (borrowed {10 0 :tune tune})))
    (is (= 3 (borrowed {10 0 :bend 9216})))
    (is (= 1 (borrowed {10 0 :tune (vec (repeat 12 0.0))})) "equal temperament, said or not")))

(defn- controls
  "The values controller n is set to in the file x renders to, per channel, in order."
  [text n]
  (for [track (.getTracks (midi-file/events->sequence (mt/events (mu text)) 0))
        i (range (.size track))
        :let [m (.getMessage (.get track i))]
        :when (and (instance? ShortMessage m) (= ShortMessage/CONTROL_CHANGE (.getCommand m)) (= n (.getData1 m)))]
    [(.getChannel m) (.getData2 m)]))

(deftest reverb-is-controller-91
  (is (empty? (controls "[c d]" 91)) "unsaid, the synth keeps its own")
  (is (= [[1 114]] (controls "[!Reverb:0.9 c d]" 91)) "sent once")
  (is (= [[1 0] [1 64] [1 127]] (controls "[!reverb:0 c !R:0.5 d !Reverb:1 e]" 91)))
  (is (= [[1 127] [1 40]] (controls "[[!Reverb:1 c] c]" 91)) "one part after another, on one channel")
  (is (= [[9 127]] (controls "[!Reverb:1 x4\\kick x]" 91)) "drums too")
  (is (thrown-with-msg? Exception #"Reverb is" (e/run-text [] "[!Reverb:2 c]"))))

(defn- sent
  "[kind channel value] for the note-ons, bends and tunings of the file x renders to, in order:
   a tuning's value is the cents of the keys it moves, by key of the octave."
  [text]
  (let [sq (midi-file/events->sequence (mt/events (mu text)) 0)]
    (vec (for [track (.getTracks sq)
               i (range (.size track))
               :let [m (.getMessage (.get track i))]
               r (cond
                   (instance? javax.sound.midi.SysexMessage m)
                   (let [b     (vec (map #(bit-and % 0xFF) (.getMessage ^javax.sound.midi.SysexMessage m)))
                         mask  (+ (bit-shift-left (nth b 5) 14) (bit-shift-left (nth b 6) 7) (nth b 7))
                         cents (map (fn [[h l]] (Math/round (/ (- (+ (* 128 h) l) 8192) 81.92))) (partition 2 (subvec b 8 32)))]
                     [[:tune (Integer/numberOfTrailingZeros mask)
                       (into {} (for [[k c] (map-indexed vector cents) :when (not (zero? c))] [k c]))]])
                   (and (instance? ShortMessage m) (= ShortMessage/NOTE_ON (.getCommand m)) (pos? (.getData2 m)))
                   [[:on (.getChannel m) (.getData1 m)]]
                   (and (instance? ShortMessage m) (= ShortMessage/PITCH_BEND (.getCommand m)))
                   [[:bend (.getChannel m) (+ (.getData1 m) (* 128 (.getData2 m)))]]
                   :else [])]
           r))))

(deftest chorus-is-controller-93
  (is (= [] (controls "[c d]" 93)) "nothing unless asked")
  (is (= [[1 64]] (controls "[!Chorus:0.5 c d]" 93)) "sent once")
  (is (= [[1 127] [1 0]] (controls "[[!chorus:1 c] c]" 93)) "back to none")
  (is (= [[9 127]] (controls "[!Chorus:1 x4\\kick x]" 93)) "drums too")
  (is (thrown-with-msg? Exception #"Chorus is" (e/run-text [] "[!Chorus:2 c]"))))

(deftest vibrato-is-the-modulation-wheel
  (is (= [] (controls "[c d]" 1)) "nothing unless asked")
  (is (= [[1 64]] (controls "[!Vibrato:0.5 c d]" 1)) "sent once")
  (is (= [[1 127] [1 0]] (controls "[[!vibrato:1 c] c]" 1)) "back to none")
  (is (= [] (controls "[!Vibrato:1 x4\\kick x]" 1)) "not the drums"))

(deftest a-tuning-retunes-its-channel-instead-of-bending
  (let [just {1 12, 2 4, 3 16, 4 -14, 5 -2, 6 -10, 7 2, 8 14, 9 -16, 10 18, 11 -12}]
    (is (= [[:tune 1 just] [:on 1 60] [:on 1 64] [:on 1 67]] (sent "[!tuning:just c e g]"))
        "one message, whole keys, no bend")
    (is (= [[:tune 1 just] [:on 1 60] [:on 1 64] [:on 1 67]] (sent "[!tuning:just <c e g>]"))
        "a chord on one channel")
    (is (= [[:tune 1 just] [:on 1 64]] (filterv (comp #{:tune :on} first) (sent "[!tuning:just e%25]")))
        "cents still bend, on top")
    (is (= [[:bend 1 (+ 8192 1024)]] (filterv (comp #{:bend} first) (sent "[!tuning:just e%25]"))))
    (is (empty? (filter (comp #{:tune} first) (sent "[c%25 e]"))) "no tuning, no message")
    (is (= [[:tune 1 (zipmap (range 12) (repeat -32))] [:on 1 60]] (sent "[!a4:432 c]")) "the A too")
    (is (= [[:tune 1 just] [:on 1 64] [:tune 1 {}] [:on 1 64]] (sent "[[!tuning:just e] e]"))
        "set back when the channel goes on without")))

(deftest a-tuning-beyond-the-message-still-bends
  (is (empty? (filter (comp #{:tune} first) (sent "[!tuning:slendro f]"))) "a key 120 cents away")
  (is (seq (filter (comp #{:bend} first) (sent "[!tuning:slendro f]"))))
  (is (empty? (filter (comp #{:tune} first) (sent "[!a4:415 c]"))) "-101 cents"))

(deftest instruments-in-one-tuning-keep-their-channels
  (let [text (str "{" (str/join " " (for [i [0 40 73 56 68]] (str "[!i:" i " !tuning:just <c e g b>]"))) "}")
        notes (filter (comp #{:on} first) (sent text))]
    (is (= 20 (count notes)) "none left out")
    (is (= 5 (count (distinct (map second notes)))))))

(deftest expression-is-followed-while-a-note-sounds
  (let [cc (fn [text] (mapv second (controls text 11)))]
    (is (= [] (cc "[c d]")) "nothing unless asked")
    (is (= [64] (cc "[!Expression:0.5 c d]")) "a level: once, with the note")
    (testing "a ramp moves through the note"
      (let [vs (cc "[!Expression:0.2<1:1 c1]")]
        (is (< 30 (count vs)))
        (is (= vs (sort vs)))
        (is (= 25 (first vs)))
        (is (< 110 (last vs)))))
    (testing "\\swell rises from half and falls back"
      (let [vs (cc "[c1\\swell]")]
        (is (= [64 127] [(first vs) (apply max vs)]))
        (is (< (last vs) 70))))
    (testing "the next note starts from full again"
      (is (= 127 (last (cc "[c4\\swell c4]")))))
    (testing "one swell over tied notes, wherever it is marked"
      (doseq [text ["[c2\\swell~ c2]" "[c2~ c2\\swell]" "[c4\\swell~ c4~ c2]" "[c2\\swell~ | !mf c2]"]]
        (let [vs (cc text)
              [up down] (split-at (inc (.indexOf ^java.util.List vs (apply max vs))) vs)]
          (is (= [64 127] [(first vs) (apply max vs)]) text)
          (is (and (apply <= up) (apply >= (last up) down)) (str "up once, down once: " text))
          (is (< (last vs) 70) text))))
    (testing "the tie ends it"
      (is (= 127 (last (cc "[c4\\swell~ c4 c4]")))))
    (is (thrown-with-msg? Exception #"Expression is" (e/run-text [] "[!Expression:2 c]")))))

(deftest a-swell-mark-reads-back
  (with-fresh-session
    (doseq [text ["[c4\\swell]" "[<c e>2\\swell~ <c e>2]"]]
      (let [shown (p/show (peek (e/run-text [] text)))]
        (is (str/includes? shown "\\swell") shown)
        (is (= shown (p/show (peek (e/run-text [] shown)))))))))
