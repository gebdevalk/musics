(ns ^:engine musics.lilypond-test
  (:require [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [musics.events :as ev]
            [musics.input.lilypond-import :as ly-import]
            [musics.lilypond :as ly]
            [musics.mu.eval :as e]
            [musics.mu.library]
            [musics.mu.material :as mat]
            [musics.mu.value :as v]))

(defn- written [mus]
  (let [{:keys [tree root-id]} (v/read-domain mus)]
    (ly/->ly (ev/events tree root-id :written? true))))

(defn- body
  "The music of each staff, in score order, as one line each."
  [mus]
  (->> (re-seq #"(?s)\\clef \S+\n(.*?)\s*\\bar" (:text (written mus)))
       (mapv (fn [[_ music]] (str/join " " (map str/trim (str/split-lines music)))))))

(def ^:private head "\\time 4/4 \\key c \\major \\tempo 4 = 100 ")

(deftest notes-are-written-as-they-were
  (is (= [(str head "c'4 cis'8. des'16 b4 c''2 r4 <c' e' g'>2.")]
         (body "[C4/4 C#4/8. D&4/16 B3/4 C5/2 r4 <C4 E4 G4>2.]")))
  (testing "a length of more than one note value is tied"
    (is (= [(str head "c'2~ c'8")] (body "[C4/2~ C4/8]"))))
  (testing "the key spells and is written"
    (is (= ["\\time 4/4 \\key d \\minor \\tempo 4 = 100 bes4 cis'4"]
           (body "[!key:D.minor B&3/4 C#4/4]")))))

(deftest marks-stay-marks
  (is (= [(str head "c'4\\trill d'4-. e'2\\fermata r4\\fermata f'4")]
         (body "[C4/4\\trill D4/4-. E4/2\\fermata r4\\fermata F4/4]"))))

(deftest a-tuplet-is-grouped
  (is (= [(str head "\\tuplet 3/2 { c'8 d'8 e'8 } f'4")]
         (body "[3:2[C4/8 D4/8 E4/8] F4/4]"))))

(deftest a-tie-goes-on-as-the-sound-does
  (is (= [(str head "c'4~ c'4 d'4")] (body "[C4/4~ D4/4 D4/4]")) "the note after a tie holds its pitch")
  (is (= [(str head "c'4~ c'4")] (body "[C4/4~ r4]")) "a rest after a tie too")
  (testing "nothing to go on to: no tie"
    (is (= [(str head "r4 d'4") "\\time 4/4 \\key c \\major c'4 r4"]
           (body "[[C4/4~] {[D4/4]}]")))))

(deftest each-voice-has-a-staff-the-highest-first
  (let [[top low :as all] (body "{[C3/1] [C5/2 D5/2]}")]
    (is (= 2 (count all)))
    (is (str/ends-with? top "c''2 d''2"))
    (is (str/ends-with? low "c1")))
  (testing "a shorter voice is filled with rests"
    (is (str/ends-with? (second (body "{[C5/1 D5/1] [C3/1]}")) "c1 r1"))))

(deftest a-fermata-does-not-push-the-notes-after-it
  (is (= ["c''1\\fermata d''4" "c1\\fermata d4"]
         (mapv #(str/replace % #".*= 100 |.*major " "")
               (body "{[C5/1\\fermata D5/4] [C3/1\\fermata D3/4]}")))))

(deftest a-voice-that-waits-pauses-with-the-others
  (testing "a late voice's rests carry the fermatas of those playing"
    (let [late (first (filter #(str/includes? % "r1\\fermata")
                              (body "[{[C5/1\\fermata] [C4/1\\fermata]} {[D5/1] [D4/1] [D3/1]}]")))]
      (is (some-> late (str/ends-with? "r1\\fermata d''1"))))))

(deftest a-meter-after-a-fermata-stays-where-it-was-written
  (testing "the time a fermata adds does not move the marks written after it"
    (is (= ["\\key c \\major \\tempo 4 = 100 c'2\\fermata c'2 c'2 e'2 \\time 3/1 e'2\\fermata a1"]
           (mapv #(str/replace % #"\\time 2/1 " "")
                 (body "[!Meter:2/1 C4/2\\fermata C4/2 C4/2 E4/2 !Meter:3/1 E4/2\\fermata A3/1]"))))))

(deftest the-file-goes-round-as-the-same-file
  (testing "ly -> mu -> ly: what mu writes from a file it read is the file"
    (let [text (fn [mus] (:text (written mus)))
          ly1  (text "{[!Meter:2/1 C5/2\\fermata C5/2 D5/2 E5/2 !Meter:3/1 E5/2\\fermata A4/1 B4/1] [!Meter:2/1 C3/2\\fermata C3/2 D3/2 E3/2~ !Meter:3/1 E3/2\\fermata A2/1 B2/1]}")
          ly2  (do (swap! e/state assoc :stack [])
                   (let [{:keys [ok error]} (e/eval-input (ly-import/ly-text->mus-text ly1))]
                     (is (nil? error) (str error))
                     (:text (ly/->ly (mat/events (first ok) :written? true)))))
          bare (fn [t] (str/replace t #"(?m)^% .*\n" ""))]
      (is (= (bare ly1) (bare ly2))))))

(deftest a-repeat-is-written-out
  (is (= [(str head "c'4 d'4 c'4 d'4")] (body "[repeat 2 [C4/4 D4/4]]"))))

(deftest drums-are-left-out-with-a-word
  (is (= ["drums are left out"] (:warnings (written "{[C4/4] [x4\\36]}")))))

(defn- sounded
  "[onset pitches length] of every note mus plays."
  [mus]
  (let [{:keys [tree root-id]} (v/read-domain mus)]
    (set (for [ev (ev/events tree root-id) :when (= :note (:kind ev))]
           [(:onset ev) (:pitches ev)]))))

(defn- sounded-by-mu
  "sounded, for text that is mu input (a converted file's variables are `:=`
   bindings, which only mu runs)."
  [text]
  (swap! e/state assoc :stack [])
  (let [{:keys [ok error]} (e/eval-input text)]
    (is (nil? error) (str error))
    (set (for [ev (mat/events (first ok)) :when (= :note (:kind ev))]
           [(:onset ev) (:pitches ev)]))))

(deftest the-file-reads-back-as-the-same-music
  (let [mus  "{[!key:D.major C#5/4 D5/8 E5/8 3:2[F#5/8 G5 A5] B5/1\\fermata] [D3/2 A2/2 D3/1\\fermata]}"
        back (ly-import/ly-text->mus-text (:text (written mus)))]
    (is (= (sounded mus) (sounded-by-mu back)) back)))

(deftest each-voice-is-a-variable-of-its-own
  (let [text (:text (written "{[C5/1] [C4/1] [C3/1]}"))]
    (is (= ["voiceA" "voiceB" "voiceC"] (map second (re-seq #"(?m)^(voice[A-Z]+) = \{" text)))
        "defined before the score, in score order")
    (is (= ["voiceA" "voiceB" "voiceC"] (map second (re-seq #"\\new Staff \\(voice[A-Z]+)" text)))
        "and the staves use them")
    (is (< (.indexOf ^String text "voiceC = {") (.indexOf ^String text "\\score")))))

(deftest lilypond-takes-it
  (when (.canExecute (io/file "/usr/bin/lilypond"))
    (let [dir  (.toFile (java.nio.file.Files/createTempDirectory "ly" (make-array java.nio.file.attribute.FileAttribute 0)))
          file (io/file dir "t.ly")]
      (spit file (:text (written "{[!key:E&.minor !i:oboe C4/4\\trill:16 3:2[D4/8 E4 F4] G4/2~ G4/8 r8\\fermata] [C3/1 C3/1]}")))
      (let [{:keys [exit err]} (shell/sh "/usr/bin/lilypond" "--loglevel=WARNING" "-o" (str dir "/t") (str file))]
        (is (zero? exit) err)
        (is (str/blank? err) err))
      (run! io/delete-file (reverse (file-seq dir))))))

(deftest a-piece-longer-than-an-hour-is-written-whole
  (let [file (java.io.File/createTempFile "mus" ".ly")]
    (is (:ok (e/eval-input (str "[!tempo:30 repeat 500 [C4/1] D4/4] \"" file "\" tolilypond"))))
    (is (str/includes? (slurp file) "d'4"))
    (.delete file)))

(deftest the-word-writes-a-file
  (let [file (java.io.File/createTempFile "mus" ".ly")]
    (is (:ok (e/eval-input (str "[C4/4 D4/4] \"" file "\" tolilypond"))))
    (is (str/includes? (slurp file) "c'4 d'4"))
    (is (:error (e/eval-input (str "[C4/4] [~] \"" file "\" tolilypond"))))
    (.delete file)))
