# 0002 No blind retry, and receipt states

**Context.** When a connection fails near the end of an upload, the destination may already have the whole file.
A retry would spend the traffic again and could create a duplicate.

**Decision.** Before the last chunk is sent, the job becomes `AWAITING_RECEIPT`.
From then on, without a valid receipt it becomes `UNCERTAIN` and never goes back to transferring by itself.
You can check the receipt again, or state that the file is not on 1fichier, which queues it for a new review.
No failure is retried automatically.

**Consequences.** Some finished uploads show as uncertain. After 1fichier deletes the upload status,
only you can check the account.
