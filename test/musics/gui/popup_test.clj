(ns ^:repl musics.gui.popup-test
  "Every row of the root and context windows is read-only; a click on one opens a small window
   that edits it (musics.gui.core's popup-view): the slider, or the dropdowns of the row. The
   state keeps which are open."
  (:require [clojure.test :refer [deftest is testing]]
            [musics.domain.resolve :as resolve]
            [musics.gui.core :as core]
            [musics.gui.state :as gs]
            [musics.mu.store :as store]
            [musics.test-support :refer [with-fresh-session]]))

(defmacro ^:private with-state [& body]
  `(with-fresh-session
     (let [saved# @gs/*state]
       (try ~@body (finally (reset! gs/*state saved#))))))

(defn- rows [id] (#'core/param-rows id (get-in @gs/*state [:watched id])))
(defn- h-boxes [rows] (filter #(= :h-box (:fx/type %)) rows))
(defn- nodes [x] (tree-seq coll? seq x))
(defn- opens [rows k] (first (filter #(= k (get-in % [:on-mouse-clicked :key])) (h-boxes rows))))

(deftest a-click-opens-the-editor-of-a-row-once-and-close-takes-it-away
  (with-state
    (gs/watch! "ROOT")
    (gs/open-popup! :ROOT :Tempo 100 200 [:Tempo])
    (is (= {[:ROOT :Tempo] {:x 100 :y 200 :keys [:Tempo]}} (:popups @gs/*state)))
    (gs/open-popup! :ROOT :Tempo 5 5 [:Tempo])
    (is (= {:x 100 :y 200 :keys [:Tempo]} (get-in @gs/*state [:popups [:ROOT :Tempo]])) "a second click leaves the window where it is")
    (gs/open-popup! :ROOT :key-tonic 1 1 [:key-tonic :key-scale])
    (is (= [:key-tonic :key-scale] (get-in @gs/*state [:popups [:ROOT :key-tonic] :keys])) "a row of two has one window for both")
    (gs/close-popup! :ROOT :Tempo)
    (is (= #{[:ROOT :key-tonic]} (set (keys (:popups @gs/*state)))))))

(deftest the-editors-of-a-window-go-with-it
  (with-state
    (gs/watch! "ROOT")
    (gs/open-popup! :ROOT :Tempo 0 0 [:Tempo])
    (gs/open-popup! :verse :Tempo 0 0 [:Tempo])
    (gs/close-root!)
    (is (= #{[:verse :Tempo]} (set (keys (:popups @gs/*state)))) "closing the root window closes the root's editors")
    (gs/unwatch! :verse)
    (is (empty? (:popups @gs/*state)))))

(deftest every-row-is-read-only-a-slider-as-a-bar-a-dropdown-as-its-name
  (with-state
    (gs/watch! "ROOT")
    (gs/set-param! :ROOT :Tempo 180.0)
    (let [rs (rows :ROOT)]
      (testing "a slider is the label, the value and a bar no mouse can drag"
        (let [tempo (opens rs :Tempo)
              bar   (last (:children tempo))]
          (is (= ["Tempo" "180"] (map :text (butlast (:children tempo)))))
          (is (= :slider (:fx/type bar)))
          (is (true? (:mouse-transparent bar)) "so a click reaches the row")
          (is (false? (:focus-traversable bar)))))
      (testing "a dropdown or a switch is its label and its current name, with no control of its own"
        (let [meter (opens rs :Meter)]
          (is (= 2 (count (:children meter))))
          (is (= "Meter" (:text (first (:children meter)))))
          (is (= {:event/type :open-popup :id :ROOT :key :Meter :keys [:Meter]} (:on-mouse-clicked meter)))))
      (testing "Key is one row for the tonic and the scale, and opens both"
        (let [key-row (opens rs :key-tonic)]
          (is (= "Key" (:text (first (:children key-row)))))
          (is (= [:key-tonic :key-scale] (get-in key-row [:on-mouse-clicked :keys])))))
      (testing "Instrument and Kit are one row"
        (is (= [:instrument :kit] (get-in (opens rs :instrument) [:on-mouse-clicked :keys]))))
      (testing "nothing in the window can be edited in place: no draggable slider, dropdown, toggle or button"
        (is (not-any? #(and (= :slider (:fx/type %)) (not (:mouse-transparent %))) (nodes rs)))
        (is (not-any? #(#{:combo-box :toggle-button :button :text-field} (:fx/type %)) (nodes rs)))))))

(deftest the-editor-window-has-what-the-row-shows
  (with-state
    (gs/watch! "ROOT")
    (let [view (fn [id k ks] ((#'core/popup-view id k ks 10 20) (assoc @gs/*state :popups {[id k] {}})))
          kids (fn [v] (get-in v [:desc :scene :root :children]))]
      (testing "a slider: the slider with z and Z, then HOT, default, Close"
        (let [v (view :ROOT :Tempo [:Tempo])
              [slider-row buttons] (kids v)]
          (is (= [10 20] ((juxt :x :y) (:desc v))))
          (is (= :close-popup (get-in v [:desc :on-close-request :event/type])))
          (is (= 3 (count (:children slider-row))) "the slider, z and Z")
          (is (= ["cold" "default" "Close"] (map :text (:children buttons))))))
      (testing "a dropdown: the dropdown, then HOT and Close, no default"
        (let [v (view :ROOT :Meter [:Meter])
              [combo buttons] (kids v)]
          (is (some #(= :combo-box (:fx/type %)) (nodes combo)))
          (is (= ["cold" "Close"] (map :text (:children buttons))))))
      (testing "Key: both dropdowns of the row in one window"
        (let [v (view :ROOT :key-tonic [:key-tonic :key-scale])]
          (is (= 2 (count (filter #(some (fn [n] (= :combo-box (:fx/type n))) (nodes %)) (butlast (kids v)))))))))))

(deftest the-editor-window-hides-itself-when-it-is-closed
  (with-state
    (gs/watch! "ROOT")
    (let [render (#'core/popup-view :ROOT :Tempo [:Tempo] 10 20)]
      (gs/open-popup! :ROOT :Tempo 10 20 [:Tempo])
      (is (true? (:showing (:desc (render @gs/*state)))))
      (gs/close-popup! :ROOT :Tempo)
      (is (false? (:showing (:desc (render @gs/*state))))
          "rendered once more after it was closed, the window is not showing, whatever the order of the watches"))))

(defn- real [id k] (long (resolve/ctx-value id k 0)))

(deftest the-root-collects-its-changes-until-it-is-armed
  (with-state
    (gs/watch! "ROOT")
    (let [before (real :ROOT :Tempo)]
      (is (not (get-in @gs/*state [:watched :ROOT :hot?])) "cold at first")
      (is (= ["cold" "U"] (map :text (:children (#'core/group-controls :ROOT (get-in @gs/*state [:watched :ROOT]))))))
      (gs/set-param! :ROOT :Tempo 150.0)
      (gs/set-param! :ROOT :volume 70.0)
      (is (= 150.0 (get-in @gs/*state [:watched :ROOT :params :Tempo])) "the preview moves")
      (is (= before (real :ROOT :Tempo)) "the defaults do not")
      (gs/toggle-hot! :ROOT)
      (is (= 150 (real :ROOT :Tempo)) "armed, every change is written in one go")
      (is (= 70 (real :ROOT :volume))))))

(deftest the-editor-windows-hot-overrides-the-windows-for-the-keys-it-edits
  (with-state
    (gs/watch! "ROOT")
    (let [tempo (real :ROOT :Tempo) vol (real :ROOT :volume)]
      (gs/open-popup! :ROOT :volume 0 0 [:volume])
      (testing "the window cold, the editor's HOT pressed: that key is heard at once, the others are not"
        (gs/toggle-popup-hot! :ROOT :volume)
        (gs/set-param! :ROOT :volume 55.0)
        (gs/set-param! :ROOT :Tempo 150.0)
        (is (= 55 (real :ROOT :volume)))
        (is (= tempo (real :ROOT :Tempo)) "the window is still cold for the rest"))
      (testing "its button shows its own state, and the window's before it is pressed"
        (let [btn (fn [] (first (:children (second (get-in ((#'core/popup-view :ROOT :volume [:volume] 0 0) @gs/*state)
                                                           [:desc :scene :root :children])))))]
          (is (= "HOT" (:text (btn))))
          (gs/open-popup! :ROOT :Tempo 0 0 [:Tempo])
          (is (= "cold" (:text (first (:children (second (get-in ((#'core/popup-view :ROOT :Tempo [:Tempo] 0 0) @gs/*state)
                                                                  [:desc :scene :root :children])))))))))
      (testing "pressed again it goes cold: moved, kept as a preview, written when it is armed again"
        (gs/toggle-popup-hot! :ROOT :volume)
        (gs/set-param! :ROOT :volume 65.0)
        (is (= 55 (real :ROOT :volume)))
        (gs/toggle-popup-hot! :ROOT :volume)
        (is (= 65 (real :ROOT :volume)) "arming it writes what was previewed"))
      (testing "an override on a hot window: cold keeps the key back"
        (gs/toggle-hot! :ROOT)
        (is (= 150 (real :ROOT :Tempo)) "the window armed: the rest is written")
        (gs/toggle-popup-hot! :ROOT :volume)
        (gs/toggle-popup-hot! :ROOT :volume)
        (gs/close-popup! :ROOT :volume)
        (gs/set-param! :ROOT :volume 40.0)
        (is (= 40 (real :ROOT :volume)) "closed, the key follows the window again, which is hot"))
      (is (not= vol (real :ROOT :volume))))))

(deftest u-gangs-a-write-onto-the-other-unified-windows
  (with-state
    (store/read! "[verse: c4 d4 e4]")
    (gs/watch! "ROOT")
    (gs/watch! "verse")
    (gs/toggle-hot! :verse)
    (testing "not unified: only the window written"
      (gs/set-param! :ROOT :Tempo 150.0)
      (is (= 150.0 (get-in @gs/*state [:watched :ROOT :params :Tempo])))
      (is (not= 150.0 (get-in @gs/*state [:watched :verse :params :Tempo]))))
    (testing "unified, both: the other window's preview follows, and its part when it is hot"
      (gs/toggle-unified! :ROOT)
      (gs/toggle-unified! :verse)
      (gs/set-param! :ROOT :Tempo 90.0)
      (is (= 90.0 (get-in @gs/*state [:watched :verse :params :Tempo])))
      (is (= 90 (long (resolve/ctx-value :verse :Tempo 0)))))
    (testing "a window that is not unified is left alone"
      (gs/toggle-unified! :verse)
      (gs/set-param! :ROOT :Tempo 70.0)
      (is (= 90.0 (get-in @gs/*state [:watched :verse :params :Tempo]))))))
