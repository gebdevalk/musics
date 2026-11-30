(ns ^:repl musics.gui.popup-test
  "The rows of the root and context windows are read-only, a click opens a small editor window
   for the key (musics.gui.core's popup-view); the state keeps which are open."
  (:require [clojure.test :refer [deftest is testing]]
            [musics.gui.core :as core]
            [musics.gui.state :as gs]
            [musics.test-support :refer [with-fresh-session]]))

(defmacro ^:private with-state [& body]
  `(with-fresh-session
     (let [saved# @gs/*state]
       (try ~@body (finally (reset! gs/*state saved#))))))

(deftest a-click-opens-the-editor-of-a-key-once-and-close-takes-it-away
  (with-state
    (gs/watch! "ROOT")
    (gs/open-popup! :ROOT :Tempo 100 200)
    (is (= {[:ROOT :Tempo] {:x 100 :y 200}} (:popups @gs/*state)))
    (gs/open-popup! :ROOT :Tempo 5 5)
    (is (= {:x 100 :y 200} (get-in @gs/*state [:popups [:ROOT :Tempo]])) "a second click leaves the window where it is")
    (gs/open-popup! :ROOT :volume 1 1)
    (is (= 2 (count (:popups @gs/*state))) "one window for each key")
    (gs/close-popup! :ROOT :Tempo)
    (is (= #{[:ROOT :volume]} (set (keys (:popups @gs/*state)))))))

(deftest the-editors-of-a-window-go-with-it
  (with-state
    (gs/watch! "ROOT")
    (gs/open-popup! :ROOT :Tempo 0 0)
    (gs/open-popup! :verse :Tempo 0 0)
    (gs/close-root!)
    (is (= #{[:verse :Tempo]} (set (keys (:popups @gs/*state)))) "closing the root window closes the root's editors")
    (gs/unwatch! :verse)
    (is (empty? (:popups @gs/*state)))))

(deftest a-key-is-a-row-to-read-and-the-popup-edits-it
  (with-state
    (gs/watch! "ROOT")
    (gs/set-param! :ROOT :Tempo 180.0)
    (let [rows   (#'core/param-rows :ROOT (get-in @gs/*state [:watched :ROOT]))
          tempo  (first (filter #(= {:event/type :open-popup :id :ROOT :key :Tempo} (:on-mouse-clicked %)) rows))
          bar    (last (:children tempo))]
      (testing "a row of the label, the value and a bar, no buttons"
        (is (= :h-box (:fx/type tempo)))
        (is (= ["Tempo" "180"] (map :text (butlast (:children tempo)))) (pr-str (map :text (:children tempo))))
        (is (= :slider (:fx/type bar)))
        (is (true? (:mouse-transparent bar)) "the bar takes no mouse, so a click reaches the row")
        (is (false? (:focus-traversable bar)))
        (is (not-any? #(= :button (:fx/type %)) (:children tempo))))
      (testing "no slider of the root window can be dragged"
        (is (not-any? #(and (= :slider (:fx/type %)) (not (:mouse-transparent %)))
                      (mapcat :children (filter #(= :h-box (:fx/type %)) rows))))))
    (testing "the editor window: the slider with its buttons, HOT, default, Close"
      (let [v ((#'core/popup-view :ROOT :Tempo 10 20) @gs/*state)
            [slider-row buttons] (get-in v [:desc :scene :root :children])]
        (is (= [10 20] ((juxt :x :y) (:desc v))))
        (is (= :close-popup (get-in v [:desc :on-close-request :event/type])))
        (is (= 3 (count (:children slider-row))) "the slider, z and Z")
        (is (= ["cold" "default" "Close"] (map :text (:children buttons))))))))

(deftest the-l-control-shows-a-label-and-the-value-only
  (with-state
    (gs/watch! "ROOT")
    (gs/set-param! :ROOT :Tempo 180.0)
    (let [rows-of (fn [] (#'core/param-rows :ROOT (get-in @gs/*state [:watched :ROOT])))
          tempo   (fn [rows] (first (filter #(= {:event/type :open-popup :id :ROOT :key :Tempo} (:on-mouse-clicked %)) rows)))
          sliders (fn [rows] (count (filter #(= :slider (:fx/type %)) (mapcat :children (filter #(= :h-box (:fx/type %)) rows)))))
          combos  (fn [rows] (count (filter #(= :combo-box (:fx/type %)) (tree-seq coll? seq rows))))]
      (testing "by default all of it: label, value, bar; the dropdowns as they are"
        (is (false? (get-in @gs/*state [:watched :ROOT :compact?])))
        (is (= 3 (count (:children (tempo (rows-of))))))
        (is (pos? (sliders (rows-of))))
        (is (pos? (combos (rows-of)))))
      (testing "pressed: the label and the current value, no bar, no dropdown"
        (gs/toggle-compact! :ROOT)
        (is (true? (get-in @gs/*state [:watched :ROOT :compact?])))
        (is (= ["Tempo" "180"] (map :text (:children (tempo (rows-of))))))
        (is (zero? (sliders (rows-of))))
        (is (zero? (combos (rows-of)))))
      (testing "a click on a compact row still opens its editor, the L toggle is the window's own"
        (is (some? (tempo (rows-of)))))
      (testing "pressed again: all of it"
        (gs/toggle-compact! :ROOT)
        (is (= 3 (count (:children (tempo (rows-of))))))))))
