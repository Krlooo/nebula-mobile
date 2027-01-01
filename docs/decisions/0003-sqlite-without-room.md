# 0003 SQLite without Room

**Context.** The app stores one small table of jobs. Room needs KSP, which has no release for the Kotlin version in use.

**Decision.** Use `SQLiteOpenHelper` from the platform. State changes are compare-and-set inside one transaction.

**Consequences.** No code generator or extra dependency. SQL and migrations are written by hand.
