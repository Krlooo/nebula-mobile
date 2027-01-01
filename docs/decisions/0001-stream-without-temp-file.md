# 0001 Stream through the phone with no temporary file

**Context.** Files can be larger than the free space on a phone.

**Decision.** The download feeds the upload directly through one 64 KiB buffer.
The signed source link stays on the phone and is not given to any third party.

**Consequences.** No storage is needed. The traffic is twice the file size.
The upload needs the exact size in advance, so files of unknown size cannot be sent.
An interrupted transfer starts again from byte 0.
