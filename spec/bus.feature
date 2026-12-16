Feature: The event bus is the one seam every world rides
  An event is {:topic :payload :ts :id}; the bus is a durable ring buffer plus
  topic subscriptions, so runs are queueable, pausable, replayable.

    @covered-by faraday.bus/publish!
    @covered-by faraday.bus/subscribe!
  Scenario: a publisher's event reaches a subscriber on its topic
    Given the bus is empty
    When I publish :probe/event on the bus
    Then a subscriber on :probe/event receives it
