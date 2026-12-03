(ns musics.gui.patterns-test
  "The pattern window as data (no display): editing commits to the repo, the playhead, the description."
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [musics.domain :as d]
            [musics.events :as ev]
            [musics.gui.patterns :as g]
            [musics.gui.state :as state]
            [musics.pattern :as p]
            [musics.repo :as repo]))

(use-fixtures :each
  (fn [t]
    (let [before (:pattern-win @state/*state)]
      (try (t) (finally (swap! state/*state assoc :pattern-win before))))))

(defn- values [id] (:values (first (:children (repo/current id)))))

(deftest a-click-goes-to-the-next-cell-and-is-stored
  (repo/commit-node! :gui-p (d/pattern-node :gui-p nil (p/add-track (p/pattern "4/4") :kick)))
  (g/select! "gui-p")
  (g/cycle-cell! 36 0)
  (g/cycle-cell! 36 0)
  (is (= \> (first (values :gui-p))) "off, hit, accent")
  (is (= \> (p/pattern-cell (:node (g/win)) 36 0)) "the window shows what is stored")
  (testing "rows are added and taken away"
    (g/set-field! :drum "snare") (g/add-track!)
    (is (= 2 (count (:children (repo/current :gui-p)))))
    (g/remove-track! 36)
    (is (= [38] (map :program (:children (repo/current :gui-p)))))))

(deftest a-new-pattern-is-stored-or-refused-in-the-window
  (g/set-field! :new-id "guinew") (g/set-field! :new-meter "3/4") (g/set-field! :new-measures "2")
  (g/new!)
  (is (= 24 (:length (repo/current :guinew))))
  (is (= :guinew (:id (g/win))))
  (g/set-field! :new-id "guinew") (g/new!)
  (is (re-find #"stored already" (:message (g/win))))
  (g/set-field! :new-id "gui_bad") (g/set-field! :new-meter "zz") (g/new!)
  (is (nil? (repo/current :gui_bad)))
  (g/set-field! :new-id "gui-bad") (g/set-field! :new-meter "4/4") (g/new!)
  (is (nil? (repo/current :gui-bad)) "a name that could not be read back")
  (is (re-find #"letters, digits" (:message (g/win))))
  (is (seq (:message (g/win)))))

(deftest the-playhead-runs-round-when-looping
  (is (= 0 (g/playhead-index 0.0 2.0 16 true)))
  (is (= 4 (g/playhead-index 0.5 2.0 16 true)))
  (is (= 4 (g/playhead-index 2.5 2.0 16 true)) "round again")
  (is (nil? (g/playhead-index 3.0 2.0 16 false)) "a pass that is not looped is over")
  (is (= 15 (g/playhead-index 1.99 2.0 16 false))))

(deftest the-window-is-a-description
  (g/select! "gui-p")
  (let [s (assoc @state/*state :pattern-win (assoc (g/win) :open? true))
        st (g/stage s)]
    (is (true? (:showing st)))
    (is (= "Musics — Pattern gui-p" (:title st)))))

(deftest a-pattern-is-saved-as-text-that-loads-back
  (repo/commit-node! :guis (d/pattern-node :guis nil (-> (p/pattern "4/4") (p/set-pattern-cell :kick 0 \x) (p/set-pattern-cell :snare 4 \>))))
  (g/select! "guis")
  (let [f (java.io.File/createTempFile "pat" ".mus")]
    (try
      (g/save-to! (.getPath f))
      (is (= "X{ guis: 4/4 db1 x............... sna ....>........... }\n" (slurp f)))
      (let [before (repo/current :guis)]
        (repo/forget! :guis)
        ((requiring-resolve 'musics.kernel/load!) (.getPath f))
        (is (= (:children before) (:children (repo/current :guis)))))
      (finally (.delete f)))))

(deftest the-playhead-waits-for-the-audio-output
  (is (= 0.15 (g/latency-secs {:latency "150"})))
  (is (= 0.0 (g/latency-secs {:latency "x"})) "not a number: none")
  (is (= 0.0 (g/latency-secs {:latency "-5"})))
  (is (nil? (g/playhead-index -0.05 2.0 16 true)) "the sound has not reached the ear yet: no cell lit")
  (is (= 0 (g/playhead-index 0.0 2.0 16 true))))

(deftest the-window-names-the-drums-in-full
  (is (= 47 (count (g/drum-names))))
  (is (every? #(= % (p/drum-name (p/drum-key %))) (g/drum-names)) "each name adds its own drum")
  (is (= ["Acoustic Bass Drum" "Bass Drum 1" "Side Stick"] (take 3 (g/drum-names))) "in the order of the MIDI keys"))

(deftest the-tempo-is-the-windows-and-no-part-of-the-pattern
  (repo/commit-node! :guit (d/pattern-node :guit nil (p/set-pattern-cell (p/pattern "4/4") :kick 4 \x)))
  (g/select! "guit")
  (g/set-tempo! 200.2)
  (is (= 200 (:tempo (g/win))))
  (is (= 1.2 (g/pass-seconds (repo/current :guit) 200)))
  (let [at (fn [repo form] (->> (ev/events repo form) (filter #(= :drum (:kind %))) first :t))]
    (is (= 0.6 (at (repo/registry) :guit)) "the pattern itself is as it was")
    (let [m (g/tempo-material 200)
          snap (atom (merge (into {} @(repo/registry)) (:repo m)))]
      (is (= 0.3 (at snap [(:id m) :guit])) "played under the window's tempo")
      (g/set-tempo! 100)
      (is (= 0.6 (at snap [(:id m) :guit])) "a voice already playing hears the change"))))
