;; faraday.bus — the one event seam workflows, cells, and fasl/jimg images ride.
;;
;; The marketplace/organism goal needs every world to speak one language: an
;; event is a map {:topic kw :payload map :ts ms :id n}. Workflows emit
;; :workflow/run-started, :workflow/run-finished, :workflow/paused; cells emit
;; :cell/invoked, :cell/finished; images emit :image/snapshot, :image/restore.
;; The bus is a durable ring buffer plus subscriptions, so a run is queueable,
;; pausable, restreamable, and replayable — the pavlov-style behavioral loop is
;; just a subscriber that reacts to topics.
(ns faraday.bus
  (:import [java.util.concurrent.atomic AtomicLong]))

(def ^:private seq-id (AtomicLong. 0))
(def ^:private max-events 500)

(defonce bus
  {:events (atom [])          ; ring buffer, newest last
   :subs   (atom {})          ; sub-id -> {:topic kw|:all :fn fn}
   :paused? (atom false)})

(defn publish!
  "Append one event to the bus and fan it to subscribers. Returns the event."
  ([topic payload] (publish! topic payload nil))
  ([topic payload meta]
   (let [ev {:id (.incrementAndGet seq-id)
             :topic topic
             :payload payload
             :meta meta
             :ts (System/currentTimeMillis)}]
     (swap! (:events bus) (fn [es] (let [n (conj es ev)]
                                     (if (> (count n) max-events)
                                       (subvec n (- (count n) max-events))
                                       n))))
     (when-not @(:paused? bus)
       (doseq [s (vals @(:subs bus))]
         (when (or (= :all (:topic s)) (= (:topic s) topic))
           (try ((:fn s) ev) (catch Throwable _ nil)))))
     ev)))

(defn subscribe!
  "Register a subscriber. topic is a keyword or :all. Returns the sub-id."
  ([topic fn] (subscribe! topic fn (random-uuid)))
  ([topic fn id]
   (swap! (:subs bus) assoc id {:topic topic :fn fn})
   id))

(defn unsubscribe! [id] (swap! (:subs bus) dissoc id) id)

(defn pause! [] (reset! (:paused? bus) true) :paused)
(defn resume! [] (reset! (:paused? bus) false) :resumed)
(defn paused? [] @(:paused? bus))

(defn events
  "The ring buffer, newest last. Optionally filter by topic."
  ([] @(:events bus))
  ([topic] (filter #(= (:topic %) topic) @(:events bus))))

(defn replay!
  "Re-emit every buffered event (or those matching topic) to subscribers,
  ignoring the pause flag — replay is explicit, so a paused bus still replays."
  ([] (replay! :all))
  ([topic]
   (doseq [ev (events topic)]
     (doseq [s (vals @(:subs bus))]
       (when (or (= :all (:topic s)) (= (:topic s) (:topic ev)))
         (try ((:fn s) ev) (catch Throwable _ nil)))))
   :replayed))

(defn restream!
  "Drain the buffer into a subscriber's fn once, then clear it — hand the
  backlog to a new consumer without re-running history."
  [id]
  (let [s (get @(:subs bus) id)]
    (when s
      (doseq [ev @(:events bus)]
        (when (or (= :all (:topic s)) (= (:topic s) (:topic ev)))
          (try ((:fn s) ev) (catch Throwable _ nil))))
      (reset! (:events bus) [])))
  :restreamed)

(defn clear! [] (reset! (:events bus) []) :cleared)