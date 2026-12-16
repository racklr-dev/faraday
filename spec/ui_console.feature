@ui
Feature: Console web app, real browser
  The console dashboard is driven through jolt-ui-test's Playwright BUI
  adapter: the page is loaded in a real Chromium, asserted by visible text,
  and pixel-matched against a golden screenshot. This is the pixel-perfect
  tier for the web app.

  Scenario: The dashboard loads and shows its brand
    Given the console web app is serving
    When I open the console page
    Then the page shows "faraday console"

  Scenario: The dashboard pixel-matches its golden
    Given the console web app is serving
    When I open the console page
    Then the page pixel-matches golden "console_home.png"

  Scenario: The browser is torn down
    Given the console web app is serving
    Then the console web app is torn down
