# 0004 Opt-in dataSync foreground service

**Context.** Large transfers take longer than a user keeps an app open.

**Decision.** One background mechanism: a `dataSync` foreground service, off by default,
started only by the user while the app is visible, with a notification and a stop action.
It does not restart itself.

**Consequences.** Android limits this service type to about 6 hours per day.
Without the notification permission, background transfers stay off.
