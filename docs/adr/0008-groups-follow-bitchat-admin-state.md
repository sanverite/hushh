---
status: accepted
date: 2026-12-05
---

# Groups follow bitchat's admin-signed state, keep only the current epoch key, and ask before joining

Neel's product rule is that only the creator changes a Group (FR-14), and Neel only ever creates such Groups. For Groups made in bitchat, Neel stores the admin list and accepts state updates signed by any listed admin, because bitchat has added co-admins and a Neel member would otherwise silently lose the key after a co-admin's first change. Only the current epoch key is kept, as bitchat does. Unlike bitchat, an invite needs the invitee's consent before the Group shows.

**Requirements**: FR-14 (Groups), NFR-4 (bitchat interop), NFR-1 (privacy and security), FR-8 (Block) (see [architecture.md](../architecture.md#requirements))

## Considered Options

- **Accept any listed admin's signature; current key only; consent on invite**: Groups made in either app keep working (NFR-4). A removed member cannot read anything after the rotation, and a seized phone opens no older epochs (NFR-1). Strangers cannot push a Group onto a phone (FR-8, NFR-1). Declining sends nothing, so nothing new is needed on the wire.
- **Creator-signed states only**: rejected; breaks bitchat Groups with co-admins for Neel members (NFR-4).
- **Keep old epoch keys**: rejected; lets late catch-up decrypt, but widens what a seized phone opens, and FR-14 already accepts that members away longer than 6 h miss messages.
- **Join automatically, as bitchat**: rejected; anyone in a crowd could add a phone to a Group and push its name and messages onto the screen.
