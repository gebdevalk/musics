(ns ^:repl musics.mu.live-test
  "A play word given a quotation, or a word with $ inputs, plays live
   (musics.mu.live): on a silent engine, what a voice plays is read as events
   through its live name."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [musics.engine :as engine]
            [musics.events :as ev]
            [musics.mu.eval :as e]
            [musics.mu.inputs :as inputs]
            [musics.mu.live :as live]
            [musics.mu.print :as p]
            [musics.mu.store]
            [musics.mu.value :as v]
            [musics.repo :as repo]
            [musics.wall]
            [musics.test-support :refer [with-fresh-session]]))

(use-fixtures :each
  (fn [t]
    (let [saved @e/state]
      (try
        (with-fresh-session
          (binding [engine/*engine* (engine/engine nil (repo/registry) :ROOT)]
            (with-redefs [engine/receiver (atom :silent)]
              (try (t) (finally (engine/stop!))))))
        (finally (reset! e/state saved))))))

(defn- run [& inputs]
  (swap! e/state assoc :stack [])
  (let [r (last (mapv e/eval-input inputs))]
    (when (:error r) (throw (ex-info (:error r) {})))
    (:ok r)))

(defn- notes
  "The note events music x (mu text) plays through live name nm."
  [x nm]
  (let [m (peek (e/run-text [] x))]
    (filter #(= :note (:kind %))
            (ev/events (merge (into {} @(repo/registry)) (v/own-nodes m)) (:id m) :algo nm))))

(defn- pitches [x nm] (map (comp first :pitches) (notes x nm)))

(deftest a-recipe-from-nothing-plays-what-it-gives
  (run "| '( [c d e] ) :riff ->")
  (is (= :riff (:algo (engine/voice-at :riff))) "the voice plays through its own name")
  (is (= [60 62 64] (pitches "[c d e]" :riff))))

(deftest a-recipe-on-music-changes-it
  (run "[c d e] '( 5 + ) :up ->")
  (is (= :up (:algo (engine/voice-at :up))))
  (is (= [65 67 69] (pitches "[c d e]" :up))))

(deftest a-mark-under-the-recipe-leaves-the-music-below
  (is (= 1 (count (run "[a b] | '( [c] ) :g ->"))) "[a b] stays on the stack")
  (is (= [60] (pitches "[r4]" :g)) "the recipe ran on nothing"))

(deftest retree-keeps-the-name
  (run "| '( [c d e] ) :riff ->")
  (run "'( [f g a] ) :riff retree")
  (is (= [65 67 69] (pitches "[c d e]" :riff))))


(deftest a-voice-that-plays-nothing-live-has-no-inputs
  (run "[c d] :plain ->")
  (is (thrown-with-msg? clojure.lang.ExceptionInfo #"plays nothing live" (run ":plain settings"))))

(deftest a-recipe-that-fails-is-refused-when-played
  (is (thrown-with-msg? clojure.lang.ExceptionInfo #"needs" (run "[c d] [~] '( zip zip ) :bad ->")))
  (is (nil? (engine/voice-at :bad)) "nothing plays"))

(deftest a-recipe-must-leave-music
  (is (thrown-with-msg? clojure.lang.ExceptionInfo #"plays music" (run "| '( 7 ) :n ->"))))

(deftest recipe-values
  (is (live/recipe? (peek (run "'( 5 + )"))))
  (is (not (live/recipe? (peek (run "[c d]"))))))

(deftest a-word-with-dollar-inputs-plays-live
  (run ": pat ( $count -- l ) [c d e f g a b] $count take ;")
  (testing "start it with its inputs under its name: 3 'pat :w ->"
    (run "3 'pat :w ->")
    (is (= [60 62 64 60 62] (take 5 (pitches "[c c c c c c]" :w))) "each note the next of what the word gives, a short seq again")
    (is (= [3] (:stack (do (swap! e/state assoc :stack []) (e/eval-input ":w/count T@") @e/state)))
        "the input is :w/count"))
  (testing "a store is heard: the word runs again with the new value"
    (run "2 :w/count T!")
    (is (= [60 62 60 62] (take 4 (pitches "[c c c c c c]" :w)))))
  (testing "the inputs are named in the order of the stack effect"
    (run ": two ( $a $b -- l ) [c d e f g a b] $a take $b + ;")
    (run "5 2 'two :t ->")
    (is (= [5 2] [(first (:stack (do (swap! e/state assoc :stack []) (e/eval-input ":t/a T@") @e/state)))
                  (first (:stack (do (swap! e/state assoc :stack []) (e/eval-input ":t/b T@") @e/state)))]))
    (is (= [62 64 66 67 69] (take 5 (pitches "[c c c c c c]" :t))))))

(deftest a-live-word-needs-a-voice-name-and-only-dollar-inputs
  (run ": pat ( $count -- l ) [c d e f g a b] $count take ;")
  (is (thrown-with-msg? clojure.lang.ExceptionInfo #"name the voice that plays pat" (run "3 'pat ->")))
  (run ": mixed ( x $k -- l ) x $k take ;")
  (is (thrown-with-msg? clojure.lang.ExceptionInfo #"mixed has inputs without \$" (run "[c d] 1 'mixed :m ->")))
  (is (thrown-with-msg? clojure.lang.ExceptionInfo #"pat takes 1 input under its name" (run "'pat :w ->"))))

(defn- out-of [in]
  (swap! e/state assoc :stack [])
  (let [o (with-out-str (let [r (e/eval-input in)] (when (:error r) (println "ERR:" (:error r)))))]
    (str/trim-newline o)))

(deftest a-word-voice-has-settings-and-a-restart
  (require 'musics.algo.rhythmic.pattern)   ; its parameters are where the ranges come from
  (run ": pat ( $onsets $label -- l ) [c d e f g a b] $onsets take ;")
  (run "3 \"x\" 'pat :w ->")
  (testing "settings lists the inputs; one named like an algo's param has its range"
    (let [o (out-of ":w settings")]
      (is (re-find #":onsets +3 +0\.\.32" o) o)
      (is (re-find #":label +\"x\" +string" o) "an input no algo reads has the type of its value")))
  (testing "set takes a value as before, and a value the spec refuses is an error that changes nothing"
    (run "2 :w/onsets T!")
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"onsets: 99 should be at most 32" (run "99 :w/onsets T!")))
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"onsets: 2.5 should be an integer" (run "2.5 :w/onsets T!")))
    (is (= 2 (inputs/value :w "onsets")) "still 2")
    (is (= 2 (inputs/value :w "onsets"))))
  (testing ":w -> starts it again with the inputs as they are now"
    (run "5 :w/onsets T!")
    (run ":w ->")
    (is (= 5 (peek (run ":w/onsets T@"))))
    (is (= [60 62 64 65 67 60] (take 6 (pitches "[c c c c c c c c]" :w))))))

(deftest the-inputs-of-a-voice-that-is-gone-stay-in-its-scope
  (run ": pat ( $onsets -- l ) [c d e f g a b] $onsets take ;")
  (run "3 'pat :w ->")
  (is (= 3 (peek (run ":w/onsets T@"))))
  (engine/stop!)
  (is (= 3 (peek (run ":w/onsets T@"))) "kept by name, so a voice started again is as it was tuned")
  (run "4 :w/onsets T!")
  (is (= 4 (peek (run ":w/onsets T@"))) "and it can be tuned before it starts"))

(deftest an-input-is-read-as-the-algos-the-word-calls-read-it
  (require 'musics.algo.rhythmic.pattern 'musics.algo.rhythmic.sieve)
  (run "\"rhythmic.pattern\" reqalgo")
  (run ": riff ( $onsets $pulses -- l ) $onsets $pulses pattern/euclid drop [c d e f g a b] 4 take ;")
  (run ": outer ( $onsets $pulses -- l ) $onsets $pulses riff ;")
  (testing "the algos a word calls, through the words it defines"
    (is (= ["euclid"] (map (comp name :name meta) (live/called-algos "riff"))))
    (is (= ["euclid"] (map (comp name :name meta) (live/called-algos "outer"))) "a word that calls a word that calls it")
    (is (= [] (live/called-algos "dup")) "a word of mu's own calls none"))
  (testing "its inputs take the range euclid gives them, not the widest of every algo that reads the name"
    (run "3 8 'riff :w ->")
    (let [specs (inputs/specs :w)]
      (is (= [0 32] ((juxt :min :max) (:onsets specs))) "necklaces says 0..16, euclid 0..32")
      (is (= :euclid (:algo (:onsets specs))) "and the control is under euclid, which alone is read")
      (is (= :pulses (:max-key (:onsets specs))))
      (is (= :onsets (:min-key (:pulses specs))))))
  (inputs/clear! :w)
  (run "3 8 'outer :v ->")
  (is (= :euclid (:algo (:onsets (inputs/specs :v)))) "also through another word")
  (inputs/clear! :v))

(deftest an-input-tied-to-another-is-refused-when-it-would-break-the-tie
  (require 'musics.algo.rhythmic.pattern)
  (run "\"rhythmic.pattern\" reqalgo")
  (run ": riff ( $onsets $pulses -- l ) $onsets $pulses pattern/euclid drop [c d e f g a b] 4 take ;")
  (run "3 8 'riff :w ->")
  (try
    (testing "onsets may not pass pulses, pulses may not fall below onsets"
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"onsets: 9 should be at most pulses \(8\)" (run "9 :w/onsets T!")))
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"pulses: 2 should be at least onsets \(3\)" (run "2 :w/pulses T!")))
      (is (= [3 8] [(inputs/value :w "onsets") (inputs/value :w "pulses")]) "a refused write changes nothing"))
    (testing "within the tie it is stored, and the tie follows the other value"
      (run "8 :w/onsets T!")
      (is (= 8 (inputs/value :w "onsets")))
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"pulses: 7 should be at least onsets \(8\)" (run "7 :w/pulses T!"))))
    (testing "a block that moves both is checked as a whole"
      (run "@{ :onsets 3 :pulses 4 } :w T!")
      (is (= [3 4] [(inputs/value :w "onsets") (inputs/value :w "pulses")]))
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"onsets: 6 should be at most pulses \(5\)" (run "@{ :onsets 6 :pulses 5 } :w T!")))
      (is (= [3 4] [(inputs/value :w "onsets") (inputs/value :w "pulses")]) "none of a refused block is written"))
    (testing "the range the window shows follows the other input"
      (is (= [0 4] ((juxt :min :max) (inputs/effective-spec :w :onsets))) "onsets from 0 to the pulses it has")
      (is (= [3 32] ((juxt :min :max) (inputs/effective-spec :w :pulses))) "pulses from the onsets it has"))
    (finally (inputs/clear! :w))))

(deftest a-word-voice-named-with-dots-reads-its-group-for-an-input-it-has-no-entry-for
  (run ": pat ( $count -- l ) [c d e f g a b] $count take ;")
  (run "3 'pat :drums.kick ->")
  (try
    (is (= 3 (inputs/value :drums.kick "count")) "the entry the start wrote, :drums.kick/count")
    (is (= [60 62 64 60 62] (take 5 (pitches "[c c c c c c]" :drums.kick))))
    (testing "taken out of the voice, the group's entry is read, and heard as a change"
      (run ":drums.kick/count T_")
      (run "2 :drums/count T!")
      (is (= 2 (inputs/value :drums.kick "count")))
      (is (= [60 62 60 62] (take 4 (pitches "[c c c c c c]" :drums.kick)))))
    (testing "and the shared key after the group's"
      (run ":drums/count T_")
      (run "4 :count T!")
      (is (= 4 (inputs/value :drums.kick "count"))))
    (finally (inputs/clear! :drums.kick))))

(deftest a-word-voice-input-belongs-to-the-algo-that-owns-the-param
  (require 'musics.algo.rhythmic.pattern 'musics.algo.rhythmic.feel 'musics.algo.rhythmic.sieve)
  (run ": thin ( $similarity $label -- l ) [c d e f g a b] 4 take ;")
  (run "0.5 \"x\" 'thin :w ->")
  (let [specs (inputs/specs :w)]
    (is (= :emi (:algo (:similarity specs))) "one algo reads similarity: the control is under it")
    (is (= :thin (:algo (:label specs))) "no algo reads label: it is under the word"))
  (run ": two ( $onsets -- l ) [c d e f g a b] 4 take ;")
  (run "3 'two :v ->")
  (is (= :two (:algo (:onsets (inputs/specs :v))))
      "several algos read onsets: it stays under the word, not under a guess"))


(deftest a-curve-is-checked-at-every-time-either-input-has-a-point
  (require 'musics.algo.rhythmic.pattern)
  (run "\"rhythmic.pattern\" reqalgo")
  (run ": riff ( $onsets $pulses -- l ) $onsets $pulses pattern/euclid drop [c d e f g a b] 4 take ;")
  (run "3 8 'riff :w ->")
  (try
    (testing "each point is checked against the range, and against the other input at its time"
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"onsets: 99 should be at most" (run "@{ :onsets 3 99@4 } :w T!")))
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"onsets: 9 should be at most pulses \(8\).*from 4 whole notes on" (run "@{ :onsets 3 9@4 } :w T!")))
      (is (= [3 8] [(inputs/value :w "onsets") (inputs/value :w "pulses")]) "a refused write changes nothing"))
    (testing "a block of two curves is checked as a whole: pulses falls to 4 at 2, onsets rises to 5 at 3"
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"onsets: 5 should be at most pulses \(4\)" (run "@{ :onsets 3 5@3 :pulses 8 4@2 } :w T!")))
      (run "@{ :onsets 3 4@3 :pulses 8 4@2 } :w T!")
      (is (= "3 4@3" (p/show (peek (run ":w/onsets T@")))))
      (is (= "8 4@2" (p/show (peek (run ":w/pulses T@"))))))
    (testing "a plain value is checked against the other's curve at each of its points"
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"onsets: 6 should be at most pulses \(4\)" (run "6 :w/onsets T!")))
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"pulses: 3 should be at least onsets \(4\)" (run "3 :w/pulses T!"))))
    (finally (inputs/clear! :w))))

(deftest a-ramp-is-checked-at-its-points-and-a-whole-number-is-read-rounded
  (require 'musics.algo.rhythmic.pattern)
  (run "\"rhythmic.pattern\" reqalgo")
  (run ": riff ( $onsets $pulses -- l ) $onsets $pulses pattern/euclid drop [c d e f g a b] 4 take ;")
  (run "3 8 'riff :w ->")
  (try
    (testing "a ramp between two curves keeps the tie when it holds at every point of either"
      (run "@{ :onsets 2< 6@4 :pulses 8< 7@4 } :w T!")
      (is (= "2< 6@4" (p/show (peek (run ":w/onsets T@")))))
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"onsets: 8 should be at most pulses \(7\).*from 4 whole notes on"
                            (run "@{ :onsets 2< 8@4 :pulses 8< 7@4 } :w T!"))))
    (testing "each point is in the range, a ramp's end too"
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"onsets: 99 should be at most" (run "@{ :onsets 2< 99@4 } :w T!"))))
    (testing "a whole-number input between two points is rounded when the voice reads it"
      (let [specs (inputs/specs :w)
            g     (fn [on] ((requiring-resolve 'musics.domain.context/getter)
                            (live/tctx-chain :w) on))]
        (is (= 4 ((g 2) :onsets)) "the lookup gives the point between")
        (is (= :int (:type (:onsets specs))))))
    (finally (inputs/clear! :w))))
