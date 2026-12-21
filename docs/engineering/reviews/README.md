# Proposed changes for code review

These three simulated pull requests are intentionally unmerged. Each patch applies to the Phase 5 source baseline and has a plausible author request. Review the diff against existing behavior, find the relevant contracts and tests, and give findings with file references and severity. Then run the smallest relevant test and propose a correction.

Use an independent branch or worktree for applying a patch. `make simulation-test` checks applicability against the immutable Phase 5 baseline. For example, from the repository root with a clean worktree at the Phase 6 release:

```sh
git switch -c practice/rev-001
git apply docs/engineering/reviews/REV-001.patch
```

Reviewers can inspect a patch without applying it. Each exercise is independent. You can also inspect actual historical release changes using the commit IDs in the [backlog](../backlog.md).

## REV-001 — Refresh payment information on creation retries

**Author request** A mobile merchant app retries the original create request after a capture. The app wants to see the latest payment status in its response without another round trip. The proposed change reuses the current payment lookup after verifying the request fingerprint.

**Review focus** Payment creation, command identity, response compatibility, and retries after asynchronous state changes. Trace the merchant-facing API, payment service and persistence path. Explain what merchants would observe after a timeout and later payment commands.

## REV-002 — Unify reporting upstream errors

**Author request** The reporting worker returns several core API error shapes. Simplify the client so every rejected upstream request produces the same gateway failure. This should make dashboards and operational alerts easier to maintain.

**Review focus** Go reporting-worker, core statement authorization, gateway error semantics, merchant portal error handling and monitoring. Consider which failures are actionable by the merchant and which should alert platform operators.

## REV-003 — Stabilize webhook signatures across delivery retries

**Author request** The notification worker recomputes the signature on each attempt even though the event identity and payload remain the same. Use the stable event identity in the signature calculation so retries are easier to compare in support logs.

**Review focus** Event contract, notification worker, receiver verification, signed inputs, replay behavior and compatibility with existing subscriptions. Follow both the producer and the simulated receiver.
