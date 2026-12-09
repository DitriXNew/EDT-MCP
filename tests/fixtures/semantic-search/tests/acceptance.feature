Feature: Inventory reconciliation
  Matches stock counts against the ledger.

  @smoke
  Scenario: Quartzfication workflow
    # quartzfication checks every warehouse
    Given an inventory
    When the reconciliation runs
    Then inventory is reconciled
