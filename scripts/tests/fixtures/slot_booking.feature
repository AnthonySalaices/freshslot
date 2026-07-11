@booking
Feature: Slot booking
  As a FreshSlot customer
  I want to reserve delivery and pickup windows
  So that my groceries arrive when I am home

  Background:
    Given the store catalog for ZIP "60601" is loaded
    And the clock is pinned to "2026-03-02T15:00:00Z"

  @smoke @cutoff
  Scenario: Booking before the delivery cutoff succeeds
    Given a STANDARD customer
    When they reserve the 14:00 DELIVERY slot for tomorrow
    Then the reservation is CONFIRMED
    And the slot capacity decreases by 1

  @cutoff @boundary
  Scenario Outline: Cutoff boundary per service type
    Given a STANDARD customer
    When they reserve the <hour> <serviceType> slot <minutes> minutes before start
    Then the API answers <status>

    Examples: accepted at the boundary
      | hour  | serviceType | minutes | status |
      | 11:00 | DELIVERY    | 120     | 201    |
      | 10:00 | PICKUP      | 60      | 201    |

    @negative
    Examples: rejected inside the window
      | hour  | serviceType | minutes | status |
      | 11:00 | DELIVERY    | 119     | 422    |

  Scenario: Reservation payload matches the contract
    Given a PREMIUM customer books any slot
    Then the response body is:
      """
      {
        "reservationId": "res-...",
        "status": "CONFIRMED"
      }
      """
