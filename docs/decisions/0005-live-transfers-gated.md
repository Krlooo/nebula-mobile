# 0005 Live transfers are gated

**Context.** The provider behaviour in [providers.md](../providers.md) has not been verified against live services.

**Decision.** `LIVE_TRANSFERS_ENABLED` is `false` in every build type and no build property can change it.
With live providers, the engine refuses to start before any network call.

The gate covers transfers only. Listing a library with a real key contacts the live provider in every build.

**Consequences.** Sending a file can be tried only in the debug test mode.
Opening the gate needs a reviewed code change after the unverified points are checked.
