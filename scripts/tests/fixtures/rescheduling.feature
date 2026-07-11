Feature: Rescheduling and cancellation
  # Legacy suite: predates the reschedule decision table.

  @preserve-original
  Rule: A failed reschedule preserves the original reservation

    Background:
      Given an existing CONFIRMED reservation at the 10:00 DELIVERY slot

    @reschedule
    Scenario: Reschedule to a full flash slot keeps the original
      When they reschedule to the full 08:00 flash slot
      Then the API answers 409 "SLOT_FULL"
      But the original reservation is still CONFIRMED
      And capacity is held:
        | slot  | reserved |
        | 10:00 | 1        |

  Rule: Cancellation is idempotent

    Scenario: Double cancel frees capacity exactly once
      Given a cancelled reservation
      When they cancel it again
      Then the API answers 204
      * the slot capacity is unchanged
