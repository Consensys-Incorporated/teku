# Heze Consolidation Cleanup Hook

Approved in chat: replace the shared Electra mutator extraction with a
post-success processor hook.

- Restore BeaconStateMutatorsElectra exactly to the merged base b30528000a:
  no new consolidation method, logger, or imports.
- Keep Electra's existing consolidation validation, mutation, and debug logs in
  ExecutionRequestsProcessorElectra. Invoke a protected no-op
  onValidatorConsolidationInitiated(state, sourceIndex) after successful mutation.
- Override that hook in ExecutionRequestsProcessorHeze to remove the source's
  PQ registration through BeaconStateMutatorsHeze. Keep the typed Heze mutator
  dependency explicit in its constructor and SpecLogicHeze factory.
- Remove the obsolete consolidation override and helper-level test from the Heze
  mutator. Test actual consolidation requests, including rejected/self requests,
  target preservation, and same-payload key reuse. Check earlier forks too.
- Preserve the remaining registration implementation, fork naming, and excluded
  reference/specref work. No commits or pushes; stage the final change.

This deliberately replaces the source-identical consolidation refactor from the
original extraction. Registration semantics and older-fork logging stay intact.
