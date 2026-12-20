# 0001. Keep payment and journal writes in one transaction

Status: accepted for Phase 1

## Context

A successful capture changes a payment's state and creates a merchant liability. If separate services commit those effects independently, a lost response or partial failure can leave inconsistent records. Provider requests also cannot participate in the local database transaction.

## Decision

Financial-core owns payment state, command identity, journal entries and financial event records in PostgreSQL. It commits the command before calling the provider and commits the payment update, balanced postings, command result and outbox event together after obtaining the provider outcome. The provider gateway deduplicates requests by command identifier and persists results before returning.

Pending commands remain eligible for recovery. A callback and a synchronous response share the same completion path, which serializes on the payment row and returns the stored command result after completion.

## Consequences

The first release has a larger Java transaction boundary and relies on a stable provider command identifier. Future service extraction must retain the atomic accounting guarantee or introduce a verified protocol that preserves financial consistency across databases.
