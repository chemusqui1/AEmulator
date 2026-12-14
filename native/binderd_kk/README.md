# binderd_kk

This is an open-source replacement for the prebuilt `app/src/main/jniLibs/arm64-v8a/libbinderd_kk.so`. That binary is the user-space binder daemon behind the 32-bit ARM guests.

The patched QEMU translator (`native/qemu_kk_new_aemuplus/src/guest_binder.c`, "the shim") forwards every guest binder ioctl over the "sb" protocol (`binder_proto.h`). It uses one unix stream connection per guest thread, plus one wake ("pump") connection per open of `/dev/binder`.

This daemon keeps the state the kernel driver keeps:

- processes, nodes and references;
- transaction stacks;
- per-node one-way serialization;
- death notifications.

It is a single C file. It runs single-threaded around one poll loop, and its output is non-blocking and buffered.

```
libbinderd_kk.so -s <socket> [-v] [-l <log file>]
```

The app starts it with `-s` only. `-v` adds the verbose log, and `-l` appends stdout and stderr to a file.

## Build

```
sh native/binderd_kk/build.sh [output]     # default native/binderd_kk/out/libbinderd_kk.so
```

This uses the NDK recipe of the other guest daemons: `clang --target=aarch64-linux-android26 -O2 -Wall -fPIE -pie`, then `llvm-strip`.

The NDK is found in this order:

1. `$NDK`;
2. `$ANDROID_NDK_HOME`;
3. the newest NDK under `~/Android/Sdk/ndk`.

To ship the daemon, copy the output over `app/src/main/jniLibs/arm64-v8a/libbinderd_kk.so`. The name must keep "libbinderd".

## Test

```
sh native/binderd_kk/test/run.sh [work dir]
```

The script builds the daemon for the host with ASan and UBSan. It defines `BINDERD_HOST_TEST`, which adds an orderly SIGTERM exit for the leak checker and an invariant self-check after every message.

It then runs `test/harness.c`. The harness acts as several fake guest processes and threads speaking the real wire protocol (one WAIT before each read, as the shim does), and checks the exact message sequences in both reference modes. The `extra` mode replays the cases behind the review fixes on a fresh daemon (about 10 s; it briefly SIGSTOPs the daemon and starts a second one with 24 descriptors). Finally it runs a random-stream fuzzer, 8 seeds per mode, which also sends wrong descriptor counts, descriptors on messages that take none, parcels up to 1 MiB, and keeps one conn that never reads.

## Environment

- `BINDERD_LEGACY_REFS=1` restores the original reference behaviour:
  - a node is announced once (INCREFS+ACQUIRE, for BINDER objects only);
  - BR_RELEASE and BR_DECREFS are never sent;
  - refs to live nodes are never freed, so handle numbers match the original;
  - SB_NODE_FREE is parsed and counted only.

  Use it as the fallback if a guest mishandles releases.
- `BINDERD_ASYNC_OFF=1` turns off per-node one-way serialization, as in the original.

## Differences from the original binary

Things that stay as they were:

- the wire format: the 0x4d39 magic, per-connection sequence numbers in `tid`, and the SB_F_MORE meaning;
- R_ACK comes last after every TRANSACT/REPLY;
- R_REF is sent on the sender's conn before that ACK;
- SB_R_COMPLETE is never sent;
- R_ERROR has no body;
- R_OK answers every HELLO;
- DEAD_REPLY is sent for one-way calls too;
- FD objects carry their index in `handle`;
- the thread preference order, the wake and SPAWN queueing, and the pool_report layout;
- every log phrase of the original, byte-exact. The app's BinderGuard parses the faults line.

New behaviour:

- **SB_NODE_FREE (type 15) is implemented.** An object translated home pins its node until the owner frees that buffer. The per-message "неизвестный тип сообщения 15" spam is gone. Unmatched NODE_FREEs are counted and only the first 20 are logged.
- **Kernel node refcounting** (default mode):
  - BR_RELEASE and BR_DECREFS are sent through deferred node work, evaluated at delivery. The follow-up op goes to the same thread.
  - A REF_DONE gate holds back RELEASE/DECREFS until the matching INCREFS_DONE/ACQUIRE_DONE arrives.
  - Pinned nodes: transaction targets, objects sitting in buffers that were not yet delivered or freed, and home objects.
  - Weak objects get INCREFS.
  - A node is freed after DECREFS, so a reused address is announced afresh.
  - When a holder process dies, its refs are released on the owners.
  - REF op 4/5 only undo buffer pins that the guest actually received. Pins of undelivered buffers are kept apart.
- **Nested calls** follow the kernel's transaction chain. A call goes to the exact thread waiting further up the chain, through a private per-thread queue.
- **WAIT credits.** The shim sends one WAIT before it reads each message, also for messages already in its socket (the R_REF/R_ACK of its own call, a reply that came before the WAIT). Such a message spends that WAIT; only a WAIT with nothing unread marks the thread as looking for work. The original treated every WAIT as "looking for work", so a thread draining its ACK inside a one-way handler could be handed a two-way call (the GT-I9300 finishReceiver deadlock pattern the shim's hold_work works around). The HELLO and SET_CTX_MGR answers, which the shim reads without a WAIT, are not counted.
- **One-way slots.** A thread still holding a one-way gets no second one-way (other work it may take). The 5 s forced unlock marks the slot stale, so a late ASYNC_DONE still releases the right one. Slots expire after 60 s.
- **Per-node one-way queues.** Blocked one-ways wait on their node (the kernel's `async_todo`); one at a time is in the process queue, so delivery never walks over blocked items.
- **Queued-work budget.** Undelivered transactions aimed at one process may hold 4 MiB (2 MiB of one-ways), all queues 256 MiB, and half the daemon's descriptor limit. Over budget the sender gets FAILED_REPLY, as from a full kernel buffer. A message into an empty queue always fits.
- **File descriptors:**
  - bound to their message via `hdr.nfds`;
  - up to 253 per message;
  - closed on every drop path;
  - received with MSG_CMSG_CLOEXEC.
- **Death notifications:**
  - a ref is freed once all its counts are 0, death subscription or not (kernel `binder_delete_ref`); legacy mode keeps the ref to a live node but drops its subscription;
  - CLEAR_DEATH_NOTIFICATION drops that link's DEAD_BINDER if it is still queued (CLEAR_DONE never overtakes it);
  - the answer to a non-looper's own REQUEST (dead node) or CLEAR goes through the process queue to a looper, as in the kernel; a process without loopers still gets it on the thread.
- **Robustness:**
  - messages before HELLO are ignored instead of crashing;
  - a failed send gives the work (or the node op) to another thread instead of losing it;
  - a pump wake is not repeated while the pump has not read the previous one (SIOCOUTQ); work that sat a second is kicked again once a second;
  - out of descriptors, pending connections are accepted and closed through a spare descriptor instead of spinning;
  - watchdogs run once a second; error lines a guest can trigger in bulk are rate-limited (20 per second per kind), and stale-work and hung-txn reports are capped per pass (pool_report for hung txns at most every 30 s);
  - idle receive and send buffers over 64 KiB are freed; stats rows of dead processes are dropped;
  - the crash handler formats without stdio;
  - zombie nodes (address reused with another cookie) still match their old NODE_FREE/REF_DONE;
  - REPLY gets a fit check, and sizes are overflow-safe;
  - `offsets_size % 8` is checked;
  - EINTR/EAGAIN no longer drop a conn;
  - non-blocking output, capped at 64 MiB per conn;
  - messages up to 4 MiB;
  - tables are dynamic, with soft limits used for the log lines;
  - the two-way txn record is allocated before translate;
  - a failing translate rolls back its holds.
- **Accounting:**
  - the looper count drops when a looper conn dies;
  - the wake goes to every pump of the process;
  - an extra report line counts NODE_FREE, unmatched frees, RELEASE, DECREFS and clamped decrements; another one, shown when non-zero, the queued bytes/descriptors and budget refusals.

INCREFS and ACQUIRE are driven by references only. Local pins (txn targets, home objects, the gate) only keep a node from being released. They never cause a fresh ACQUIRE.
