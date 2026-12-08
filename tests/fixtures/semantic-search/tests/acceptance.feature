Feature: Inventory reconciliation
  @smoke
  Scenario: Quartzfication workflow
    Given an inventory
    When quartzfication runs
    Then inventory is reconciled
