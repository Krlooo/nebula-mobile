# 0005 Live transfers are gated

**Context.** The provider behaviour in [providers.md](../providers.md) has not been verified against live services.

**Decision.** `LIVE_TRANSFERS_ENABLED` is `false` in every build type and no build property can change it.
With live providers, the engine refuses to start before any network call.

**Consequences.** The app can be tried only in the debug test mode.
Opening the gate needs a reviewed code change after the unverified points are checked.
