// binderd_kk: the user-space binder daemon behind the 32-bit ARM guests' /dev/binder.
//
//   libbinderd_kk.so -s <socket> [-v] [-l <log file>]
//
// Open-source replacement for the prebuilt app/src/main/jniLibs/arm64-v8a/libbinderd_kk.so. The patched QEMU
// translator (native/qemu_kk_new_aemuplus/src/guest_binder.c, "the shim") turns every guest binder ioctl into
// messages of the "sb" protocol (binder_proto.h) over one unix stream connection per guest thread, plus one
// "wake/pump" connection per open of /dev/binder. This daemon keeps what the kernel driver keeps: processes,
// nodes, references, transaction stacks, per-node one-way serialization and death notifications.
//
// Single-threaded: one poll loop, no locks, non-blocking buffered output.
//
// Environment:
//   BINDERD_ASYNC_OFF=1    do not serialize one-way transactions per node (as the original)
//   BINDERD_LEGACY_REFS=1  reference behaviour of the original binary: nodes announced once, never released,
//                          SB_NODE_FREE only counted
//
// Log lines that the app or people grep (BinderGuard, QemuFallback) are kept byte-exact, in Russian, as the
// original printed them. See README.md for the differences from the original.

#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/resource.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <time.h>
#include <ucontext.h>
#include <unistd.h>
#include <linux/sockios.h>

// ------------------------------------------------------------------------------------------------ protocol

#define SB_F_MAGIC 0x4d390000u
#define SB_F_MORE 1u
#define SB_MAXMSG (4u << 20)
#define SB_MAXFDS 253
#define SB_HDR 16u
#define SB_TXN 0x38u

enum {
    SB_HELLO = 1, SB_SET_CTX_MGR, SB_SET_MAX_THREADS, SB_TRANSACT, SB_REPLY, SB_REF, SB_REF_DONE, SB_LOOPER,
    SB_DEATH, SB_DEAD_DONE, SB_WAIT, SB_UNWAIT, SB_BYE, SB_ASYNC_DONE, SB_NODE_FREE,
    SB_R_OK = 64, SB_R_ERROR, SB_R_TRANSACTION, SB_R_REPLY, SB_R_COMPLETE, SB_R_DEAD_REPLY, SB_R_FAILED_REPLY,
    SB_R_REF, SB_R_SPAWN, SB_R_DEAD_BINDER, SB_R_CLEAR_DEATH_DONE, SB_R_ACK,
};

// Internal work type: a pending BR_INCREFS/ACQUIRE/RELEASE/DECREFS for one node, evaluated at delivery.
#define W_NODE 0x100

#define TF_ONE_WAY 1u

#define T_BINDER 0x73622a85u
#define T_WEAK_BINDER 0x77622a85u
#define T_HANDLE 0x73682a85u
#define T_WEAK_HANDLE 0x77682a85u
#define T_FD 0x66642a85u

// Soft limits: only for the "near limit" / "out of" log lines and to bound memory against a runaway guest.
#define LIM_CONN 4096
#define LIM_PROC 1024
#define LIM_NODE 65536
#define LIM_REF 262144
#define LIM_TXN 16384

#define OUT_MAX ((size_t)64 << 20)
#define RX_STEP 16384u
#define BUF_KEEP ((size_t)64 << 10)   // larger idle rx/out buffers are freed

// Queued-work budget per target process, modelled on the kernel's per-process buffer (1 MB, half of it for
// one-ways) but more lenient, since only undelivered work counts here. A message into an empty queue always
// fits. Over budget the sender gets FAILED_REPLY, as from a full kernel buffer.
#define QB_PROC ((size_t)4 << 20)
#define QB_ASYNC ((size_t)2 << 20)
#define QB_ALL ((size_t)256 << 20)

#define ASYNC_STALL_S 5
#define ASYNC_EXPIRE_S 60
#define WORK_STALE_S 10
#define TXN_HUNG_S 20

typedef struct conn conn_t;
typedef struct proc proc_t;
typedef struct node node_t;
typedef struct ref ref_t;
typedef struct txn txn_t;
typedef struct work work_t;

struct wq { work_t *head, *tail; int n; };

struct sb_hdr_s { uint32_t len; uint16_t type, nfds; uint32_t tid, flags; };

enum { H_REF_S, H_REF_W, H_HOME_S, H_HOME_W };
struct hold { int kind; void *p; };
struct holds { struct hold *v; int n, cap; };

struct ofd { size_t off; int n; int *fds; };

struct conn {
    conn_t *gnext, *gprev;          // all conns, in accept order
    conn_t *pnext, *pprev;          // conns of the proc, in HELLO order
    int fd;
    proc_t *proc;                   // NULL until HELLO
    uint32_t tid, seq;
    bool looper, waiting, is_wake, closing;
    int unread;                     // messages sent ahead of the WAIT the shim sends to read each one
    int outstanding;                // own two-way calls without a reply yet
    node_t *async_node;             // one-way being executed (slot); owns one target hold
    time_t async_since;
    bool async_stale;
    txn_t *stack;                   // two-way txns delivered here and not answered, linked by txn->next
    struct wq todo;                 // private queue: nested calls, follow-up node ops
    uint8_t *rx; size_t rxlen, rxcap;
    int *fifo; int nfifo, capfifo;  // received descriptors not yet bound to a message
    uint8_t *out; size_t outlen, outoff, outcap;
    struct ofd *ofds; int nofds, capofds;
    size_t fd_body_end;             // output offset where the body of the last message with descriptors ends
};

struct proc {
    proc_t *gnext, *gprev;
    uint32_t pid, uid, gid;
    uint32_t next_handle;
    uint32_t max_threads;
    int loopers;
    bool spawn_pending, dying, in_kick, kick_again;
    struct wq todo;
    int async_blocked;              // one-ways parked in node async queues
    size_t q_bytes, q_async;        // queued transaction bytes (all / one-way) aimed at this process
    int q_fds;                      // descriptors held by those
    conn_t *conns, *conns_tail; int nconns;
    ref_t *refs; int nrefs;
    node_t *nodes; int nnodes;
};

struct node {
    node_t *hnext;                  // (owner, ptr) hash
    node_t *pnext, *pprev;          // owner's nodes
    uint64_t id;
    proc_t *owner;
    uint64_t ptr, cookie;
    int internal_strong, nrefs, local_strong, local_weak, txn_hold;
    int home_strong, home_weak;     // own objects delivered home, until NODE_FREE
    int home_q_strong, home_q_weak; // the same, still in undelivered buffers (NODE_FREE cannot touch them)
    bool has_strong, has_weak, pending_strong, pending_weak, work_queued, is_ctx_mgr, dead, hashed;
    bool legacy_announced;
    work_t *work_item;
    conn_t *async_holder; time_t async_since;
    work_t *async_pending;          // the one one-way of this node in the process queue
    struct wq async_todo;           // further one-ways, waiting for the node (kernel node->async_todo)
    ref_t *refs;                    // refs pointing here, linked by ref->nnext
};

struct ref {
    ref_t *hh_next, *hn_next;       // (proc, handle) and (proc, node) hashes
    ref_t *pnext, *pprev;           // proc's refs
    ref_t *nnext, *nprev;           // node's refs
    proc_t *proc;
    uint32_t handle;
    node_t *node;                   // NULL: node is dead
    bool hn_hashed;
    int u_strong, u_weak;           // the client's BC_ACQUIRE/INCREFS minus RELEASE/DECREFS
    int b_strong, b_weak;           // pinned by delivered buffers, until REF op 4/5
    int q_strong, q_weak;           // pinned by buffers not delivered yet (op 4/5 cannot touch them)
    bool death;
    uint64_t death_cookie;
    work_t *death_work;             // a queued DEAD_BINDER for this ref, not delivered yet
};

struct txn {                        // two-way transactions only
    txn_t *gnext, *gprev;
    time_t created;
    bool hung_reported;
    conn_t *from;                   // NULL when the caller is gone
    txn_t *from_parent;             // what the caller was serving when it called (kernel transaction chain)
    int nchildren;                  // txns whose from_parent is this one
    proc_t *to_proc;
    node_t *to_node;                // owns one target hold while set
    uint32_t code, flags;
    txn_t *next;                    // in the serving conn's stack
};

struct work {
    work_t *next, *prev;
    struct wq *q;
    uint16_t type;
    txn_t *txn;                     // two-way transaction
    bool is_txn, oneway, tgt_hold, private_routed;
    uint32_t code;
    node_t *node;                   // target node (one-way key) or the node of a W_NODE item
    int *fds; int nfds;
    uint8_t *body; uint32_t len;
    struct holds holds;             // what this buffer pins until the guest frees it
    time_t queued;
    bool stale_reported;
    ref_t *death_ref;               // DEAD_BINDER item: the ref it was queued for
    proc_t *acct;                   // queued-work budget this item is charged to
    uint32_t acct_bytes; int acct_fds;
};

// ------------------------------------------------------------------------------------------------ globals

static bool g_verbose, g_async_off, g_legacy;
static volatile sig_atomic_t g_want_report, g_want_exit;
static unsigned long g_load_base;
static bool g_reported_full;
static node_t *g_ctx_mgr;
static uint64_t g_next_node_id = 1;

static unsigned st_requeue, st_deadtgt, st_badoff, st_nohandle, st_reentrant, st_bareobj, st_stall;
static unsigned st_nf_ok, st_nf_unmatched, st_release_sent, st_decrefs_sent, st_ref_underflow;
static unsigned st_refdone_unmatched, st_unknown;
static unsigned st_qfull;
static int said_ptr, said_bare;
static bool g_nocredit;             // the message being sent is read by the shim without a WAIT
static size_t g_q_bytes;
static int g_q_fds, g_fd_budget = 512;

static conn_t *g_conns, *g_conns_tail; static int g_nconns;
static proc_t *g_procs; static int g_nprocs;
static txn_t *g_txns; static int g_ntxns;
static int g_nnodes, g_nrefs_total;

#define HBITS 14
#define HSIZE (1u << HBITS)
static node_t *g_node_ht[HSIZE];
static ref_t *g_ref_hh[HSIZE];
static ref_t *g_ref_hn[HSIZE];

struct stat_e { uint32_t pid, code, accepted, delivered, oneway; };
static struct stat_e g_stats[4096];
static unsigned g_stats_full;

// ------------------------------------------------------------------------------------------------ logging

__attribute__((format(printf, 1, 2))) static void err(const char *fmt, ...)
{
    va_list ap;
    fputs("binderd: ", stderr);
    va_start(ap, fmt);
    vfprintf(stderr, fmt, ap);
    va_end(ap);
    fputc('\n', stderr);
    fflush(stderr);
}

__attribute__((format(printf, 1, 2))) static void lg(const char *fmt, ...)
{
    if (!g_verbose) return;
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    fprintf(stderr, "[%3ld.%03ld] ", (long)(ts.tv_sec % 1000), (long)(ts.tv_nsec / 1000000));
    va_list ap;
    va_start(ap, fmt);
    vfprintf(stderr, fmt, ap);
    va_end(ap);
    fputc('\n', stderr);
    fflush(stderr);
}

// Error lines a guest can trigger in bulk go through a rate limit: the app reads our stderr line by line through
// a blocking pipe, so a flood stalls the whole (single-threaded) daemon. At most RL_LINES per second per kind;
// the number dropped is logged with the next line of that kind in a later second.
#define RL_LINES 20
struct rl { time_t sec; unsigned n, dropped; const char *what; };

static bool rl_ok(struct rl *r)
{
    time_t now = time(NULL);
    if (now != r->sec) {
        if (r->dropped) err("  … ещё %u строк «%s» пропущено", r->dropped, r->what);
        r->sec = now;
        r->n = 0;
        r->dropped = 0;
    }
    if (r->n < RL_LINES) { r->n++; return true; }
    r->dropped++;
    return false;
}

#define ERR_RL(kind, ...) do { static struct rl rl_ = { 0, 0, 0, kind }; if (rl_ok(&rl_)) err(__VA_ARGS__); } while (0)

// ------------------------------------------------------------------------------------------------ helpers

static uint32_t rd32(const uint8_t *p) { uint32_t v; memcpy(&v, p, 4); return v; }
static uint64_t rd64(const uint8_t *p) { uint64_t v; memcpy(&v, p, 8); return v; }
static void wr32(uint8_t *p, uint32_t v) { memcpy(p, &v, 4); }
static void wr64(uint8_t *p, uint64_t v) { memcpy(p, &v, 8); }

static void *xcalloc(size_t n, size_t s)
{
    void *p = calloc(n ? n : 1, s ? s : 1);
    if (!p) { err("нет памяти под работу"); abort(); }
    return p;
}

static void *xrealloc(void *p, size_t s)
{
    void *q = realloc(p, s ? s : 1);
    if (!q) { err("нет памяти под работу"); abort(); }
    return q;
}

static unsigned hmix(uint64_t a, uint64_t b)
{
    uint64_t x = a * 0x9E3779B97F4A7C15ull ^ (b + 0x632BE59BD9B4E019ull + (a << 6) + (a >> 2));
    x ^= x >> 29; x *= 0xBF58476D1CE4E5B9ull; x ^= x >> 32;
    return (unsigned)(x & (HSIZE - 1));
}

static bool live(const conn_t *c) { return c && !c->closing; }

static void close_fds(int *fds, int n)
{
    for (int i = 0; i < n; i++) if (fds[i] >= 0) close(fds[i]);
}

static bool env_flag(const char *name)
{
    const char *s = getenv(name);
    return s && s[0] && s[0] != '0';
}

static void report_full(const char *what);
static void kick(proc_t *p);
static void node_changed(node_t *n);
static void node_maybe_free(node_t *n);

// ------------------------------------------------------------------------------------------------ queues

static void wq_push_tail(struct wq *q, work_t *w)
{
    w->q = q; w->next = NULL; w->prev = q->tail;
    if (q->tail) q->tail->next = w; else q->head = w;
    q->tail = w; q->n++;
}

static void wq_push_head(struct wq *q, work_t *w)
{
    w->q = q; w->prev = NULL; w->next = q->head;
    if (q->head) q->head->prev = w; else q->tail = w;
    q->head = w; q->n++;
}

static void wq_remove(work_t *w)
{
    struct wq *q = w->q;
    if (!q) return;
    if (w->prev) w->prev->next = w->next; else q->head = w->next;
    if (w->next) w->next->prev = w->prev; else q->tail = w->prev;
    q->n--; w->q = NULL; w->next = w->prev = NULL;
}

static work_t *work_new(uint16_t type)
{
    work_t *w = xcalloc(1, sizeof *w);
    w->type = type;
    w->queued = time(NULL);
    return w;
}

// Frees the item. Its descriptors are closed; its holds must have been undone or handed over already.
static void work_free(work_t *w)
{
    if (w->acct) {
        proc_t *p = w->acct;
        p->q_bytes -= w->acct_bytes;
        if (w->oneway) p->q_async -= w->acct_bytes;
        p->q_fds -= w->acct_fds;
        g_q_bytes -= w->acct_bytes;
        g_q_fds -= w->acct_fds;
    }
    if (w->death_ref) w->death_ref->death_work = NULL;
    close_fds(w->fds, w->nfds);
    free(w->fds);
    free(w->body);
    free(w->holds.v);
    free(w);
}

// ------------------------------------------------------------------------------------------------ stats

static struct stat_e *stat_get(uint32_t pid, uint32_t code)
{
    for (unsigned i = 0; i < 24; i++) {
        struct stat_e *s = &g_stats[(pid * 131u + code + i) & 0xfff];
        if (s->accepted == 0 && s->delivered == 0) { s->pid = pid; s->code = code; return s; }
        if (s->pid == pid && s->code == code) return s;
    }
    g_stats_full++;
    return NULL;
}

// Drops the rows of a process that is gone, then re-inserts the rest (probing chains stay intact).
static void stats_forget(uint32_t pid)
{
    static struct stat_e keep[4096];
    int n = 0;
    bool any = false;
    for (int i = 0; i < 4096; i++) {
        struct stat_e *s = &g_stats[i];
        if (!s->accepted && !s->delivered) continue;
        if (s->pid == pid) any = true;
        else keep[n++] = *s;
    }
    if (!any) return;
    memset(g_stats, 0, sizeof g_stats);
    for (int i = 0; i < n; i++) {
        struct stat_e *s = stat_get(keep[i].pid, keep[i].code);
        if (s) *s = keep[i];
    }
}

// ------------------------------------------------------------------------------------------------ output

static void conn_mark_closing(conn_t *c) { c->closing = true; c->waiting = false; }

// Writes as much buffered output as the socket takes. A message with descriptors is sent as the 16 header bytes
// plus SCM_RIGHTS in one sendmsg, never coalesced with earlier bytes: the shim reads the header with recvmsg and
// the body with read(), so descriptors riding on body bytes would be lost.
static void conn_flush(conn_t *c)
{
    if (c->fd < 0) return;
    while (c->outoff < c->outlen) {
        ssize_t k;
        if (c->nofds && c->ofds[0].off == c->outoff) {
            struct ofd *o = &c->ofds[0];
            union { char b[CMSG_SPACE(SB_MAXFDS * sizeof(int))]; struct cmsghdr a; } cb;
            memset(&cb, 0, sizeof cb);
            struct iovec iov = { c->out + c->outoff, SB_HDR };
            struct msghdr mh = { 0 };
            mh.msg_iov = &iov; mh.msg_iovlen = 1;
            mh.msg_control = cb.b; mh.msg_controllen = CMSG_SPACE(o->n * sizeof(int));
            struct cmsghdr *cm = CMSG_FIRSTHDR(&mh);
            cm->cmsg_level = SOL_SOCKET; cm->cmsg_type = SCM_RIGHTS; cm->cmsg_len = CMSG_LEN(o->n * sizeof(int));
            memcpy(CMSG_DATA(cm), o->fds, o->n * sizeof(int));
            k = sendmsg(c->fd, &mh, MSG_NOSIGNAL | MSG_DONTWAIT);
            if (k < 0) {
                if (errno == EINTR) continue;
                if (errno == EAGAIN || errno == EWOULDBLOCK) return;
                err("sendmsg (описатели) tid=%u: %zd из %zu: %s", c->tid, k, (size_t)SB_HDR, strerror(errno));
                conn_mark_closing(c);
                return;
            }
            if (k != (ssize_t)SB_HDR) lg("  ⚠ частичная запись: %zd из %zu — досылаю", k, (size_t)SB_HDR);
            c->fd_body_end = c->outoff + rd32(c->out + c->outoff);
            close_fds(o->fds, o->n);
            free(o->fds);
            memmove(c->ofds, c->ofds + 1, (size_t)(c->nofds - 1) * sizeof *c->ofds);
            c->nofds--;
            c->outoff += (size_t)k;
            continue;
        }
        size_t lim = c->nofds ? c->ofds[0].off : c->outlen;
        k = send(c->fd, c->out + c->outoff, lim - c->outoff, MSG_NOSIGNAL | MSG_DONTWAIT);
        if (k < 0) {
            if (errno == EINTR) continue;
            if (errno == EAGAIN || errno == EWOULDBLOCK) return;
            if (c->outoff < c->fd_body_end) err("write тела tid=%u: %s", c->tid, strerror(errno));
            else err("write tid=%u: %s", c->tid, strerror(errno));
            conn_mark_closing(c);
            return;
        }
        if (k == 0) { errno = EPIPE; err("write tid=%u: %s", c->tid, strerror(errno)); conn_mark_closing(c); return; }
        if ((size_t)k < lim - c->outoff) lg("  ⚠ частичная запись: %zd из %zu — досылаю", k, lim - c->outoff);
        c->outoff += (size_t)k;
    }
    // Everything written: rewind, and give back a buffer that one burst made large.
    c->outoff = c->outlen = c->fd_body_end = 0;
    if (c->outcap > BUF_KEEP) {
        free(c->out);
        c->out = NULL;
        c->outcap = 0;
    }
}

static void out_compact(conn_t *c)
{
    if (c->outoff == 0) return;
    memmove(c->out, c->out + c->outoff, c->outlen - c->outoff);
    for (int i = 0; i < c->nofds; i++) c->ofds[i].off -= c->outoff;
    c->fd_body_end = c->fd_body_end > c->outoff ? c->fd_body_end - c->outoff : 0;
    c->outlen -= c->outoff;
    c->outoff = 0;
}

// Appends one message to the conn's output. Returns 0 once buffered, -1 if the conn is dead. On success the
// descriptors belong to the output path (closed after they were sent); on failure they stay with the caller.
//
// WAIT credits: the shim sends one WAIT before it reads each message (the HELLO and SET_CTX_MGR answers
// excepted), also for messages that are already in its socket, such as the R_REF/R_ACK after a TRANSACT. A
// message answers the WAIT that is pending, or else counts as unread and the next WAIT is spent on it. Only
// a WAIT with nothing unread means "this thread looks for work" (GB:2912-2921, 3020-3047).
static int send_msg(conn_t *c, uint16_t type, const void *body, uint32_t len, const int *fds, int nfds)
{
    c->seq++;
    if (!live(c) || c->fd < 0) return -1;
    if (c->is_wake) c->waiting = false;
    else if (!g_nocredit) {
        if (c->waiting) c->waiting = false;
        else c->unread++;
    }
    uint32_t flags = SB_F_MAGIC | ((c->proc && (c->proc->todo.head || c->proc->async_blocked)) ? SB_F_MORE : 0);
    uint8_t h[SB_HDR];
    wr32(h, SB_HDR + len);
    uint16_t t16 = type, n16 = (uint16_t)nfds;
    memcpy(h + 4, &t16, 2);
    memcpy(h + 6, &n16, 2);
    wr32(h + 8, c->seq);
    wr32(h + 12, flags);
    size_t need = c->outlen + SB_HDR + len;
    if (need - c->outoff > OUT_MAX) {
        err("★ гость не забирает %zu байт — рвём связь", need - c->outoff);
        conn_mark_closing(c);
        return -1;
    }
    if (c->outoff && need > c->outcap) out_compact(c), need = c->outlen + SB_HDR + len;
    if (need > c->outcap) {
        size_t cap = c->outcap ? c->outcap : 4096;
        while (cap < need) cap *= 2;
        c->out = xrealloc(c->out, cap);
        c->outcap = cap;
    }
    if (nfds > 0) {
        if (c->nofds == c->capofds) {
            c->capofds = c->capofds ? c->capofds * 2 : 4;
            c->ofds = xrealloc(c->ofds, (size_t)c->capofds * sizeof *c->ofds);
        }
        struct ofd *o = &c->ofds[c->nofds++];
        o->off = c->outlen;
        o->n = nfds;
        o->fds = xcalloc((size_t)nfds, sizeof(int));
        memcpy(o->fds, fds, (size_t)nfds * sizeof(int));
    }
    size_t at = c->outlen;
    memcpy(c->out + c->outlen, h, SB_HDR);
    if (len) memcpy(c->out + c->outlen + SB_HDR, body, len);
    c->outlen += SB_HDR + len;
    conn_flush(c);
    if (c->closing) {
        // The write failed (the guest end is gone): report the message as not sent, so the caller can give the
        // work to another thread. Its descriptors go back to the caller unless they already went out with the
        // header (then they are closed, and the message counts as sent).
        if (nfds == 0) return -1;
        if (c->nofds > 0 && c->ofds[c->nofds - 1].off == at) {
            free(c->ofds[c->nofds - 1].fds);
            c->nofds--;
            return -1;
        }
    }
    return 0;
}

static void send_empty(conn_t *c, uint16_t type) { send_msg(c, type, NULL, 0, NULL, 0); }

// An answer the shim reads without sending a WAIT first (HELLO, SET_CTX_MGR).
static void send_direct(conn_t *c, uint16_t type)
{
    g_nocredit = true;
    send_empty(c, type);
    g_nocredit = false;
}

static void send_cookie(conn_t *c, uint16_t type, uint64_t cookie)
{
    uint8_t b[8];
    wr64(b, cookie);
    send_msg(c, type, b, 8, NULL, 0);
}

static int send_ref(conn_t *c, uint32_t op, node_t *n)
{
    uint8_t b[24] = { 0 };
    wr32(b, op);
    wr64(b + 8, n->ptr);
    wr64(b + 16, n->cookie);
    return send_msg(c, SB_R_REF, b, 24, NULL, 0);
}

// ------------------------------------------------------------------------------------------------ nodes

static node_t *node_find(proc_t *p, uint64_t ptr)
{
    for (node_t *n = g_node_ht[hmix((uintptr_t)p, ptr)]; n; n = n->hnext)
        if (n->owner == p && n->ptr == ptr) return n;
    return NULL;
}

static void node_unhash(node_t *n)
{
    if (!n->hashed) return;
    node_t **pp = &g_node_ht[hmix((uintptr_t)n->owner, n->ptr)];
    while (*pp && *pp != n) pp = &(*pp)->hnext;
    if (*pp) *pp = n->hnext;
    n->hashed = false;
}

static void node_free(node_t *n)
{
    node_unhash(n);
    proc_t *p = n->owner;
    if (p) {
        if (n->pprev) n->pprev->pnext = n->pnext; else p->nodes = n->pnext;
        if (n->pnext) n->pnext->pprev = n->pprev;
        p->nnodes--;
    }
    if (g_ctx_mgr == n) g_ctx_mgr = NULL;
    g_nnodes--;
    free(n);
}

static void node_retire(node_t *n);

static node_t *node_get(proc_t *p, uint64_t ptr, uint64_t cookie)
{
    node_t *n = node_find(p, ptr);
    if (n && n->cookie == cookie) return n;
    if (n) {
        lg("★ адрес узла переиспользован: pid=%u ptr=0x%llx cookie 0x%llx -> 0x%llx; узел %llu снят", p->pid,
           (unsigned long long)ptr, (unsigned long long)n->cookie, (unsigned long long)cookie,
           (unsigned long long)n->id);
        node_retire(n);
    }
    if (g_nnodes >= LIM_NODE) {
        ERR_RL("кончились", "кончились %s", "узлы");
        report_full("узлы");
        return NULL;
    }
    n = xcalloc(1, sizeof *n);
    n->id = g_next_node_id++;
    n->owner = p;
    n->ptr = ptr;
    n->cookie = cookie;
    unsigned h = hmix((uintptr_t)p, ptr);
    n->hnext = g_node_ht[h];
    g_node_ht[h] = n;
    n->hashed = true;
    n->pnext = p->nodes;
    if (p->nodes) p->nodes->pprev = n;
    p->nodes = n;
    p->nnodes++;
    g_nnodes++;
    lg("узел %llu создан: pid=%u ptr=0x%llx", (unsigned long long)n->id, p->pid, (unsigned long long)ptr);
    return n;
}

// Next BR_* op the owner must see for this node, or -1 (kernel binder_dec_node / BINDER_WORK_NODE). INCREFS and
// ACQUIRE are driven by references only; local pins (txn targets, home buffers, the REF_DONE gate) only keep a
// node from being released.
static int node_eval(const node_t *n)
{
    if (g_legacy || n->dead || !n->owner || n->is_ctx_mgr) return -1;
    bool ref_strong = n->internal_strong > 0;
    bool ref_weak = n->nrefs > 0 || ref_strong;
    bool keep_strong = ref_strong || n->local_strong > 0;
    bool keep_weak = ref_weak || n->local_weak > 0 || keep_strong;
    if (ref_weak && !n->has_weak) return 0;
    if (ref_strong && !n->has_strong) return 1;
    if (!keep_strong && n->has_strong && !n->pending_strong) return 2;
    if (!keep_weak && n->has_weak && !n->pending_weak && !n->has_strong) return 3;
    return -1;
}

static void node_apply(node_t *n, int op)
{
    switch (op) {
    case 0: n->has_weak = true; n->pending_weak = true; n->local_weak++; break;
    case 1: n->has_strong = true; n->pending_strong = true; n->local_strong++; break;
    case 2: n->has_strong = false; st_release_sent++; break;
    case 3: n->has_weak = false; st_decrefs_sent++; break;
    }
}

static bool node_freeable(const node_t *n)
{
    if (n->local_strong > 0 || n->local_weak > 0 || n->work_queued || n->async_holder) return false;
    if (n->owner && n->owner->dying) return false;   // proc_gone frees them all
    if (n->dead) return true;
    if (n->is_ctx_mgr || g_legacy) return false;
    return !n->has_strong && !n->has_weak && n->nrefs == 0 && n->internal_strong == 0;
}

static void node_maybe_free(node_t *n)
{
    if (node_freeable(n)) {
        lg("узел %llu освобождён: pid=%u ptr=0x%llx", (unsigned long long)n->id, n->owner ? n->owner->pid : 0,
           (unsigned long long)n->ptr);
        node_free(n);
    }
}

static void proc_enqueue(proc_t *p, work_t *w);

// Re-evaluates a node after any count change: queues one NODE work item on the owner if an op is due.
// The node may be freed by this call: the caller must not touch it afterwards.
static void node_changed(node_t *n)
{
    if (!g_legacy && !n->dead && n->owner && !n->owner->dying && !n->work_queued && node_eval(n) >= 0) {
        work_t *w = work_new(W_NODE);
        w->node = n;
        n->work_queued = true;
        n->work_item = w;
        proc_t *p = n->owner;
        proc_enqueue(p, w);
        kick(p);
        return;
    }
    node_maybe_free(n);
}

static void node_tgt_hold(node_t *n) { n->txn_hold++; n->local_strong++; }

static void node_tgt_release(node_t *n)
{
    if (n->txn_hold > 0) {
        n->txn_hold--;
        if (n->local_strong > 0) n->local_strong--;
    } else {
        st_ref_underflow++;
    }
    node_changed(n);
}

// ------------------------------------------------------------------------------------------------ refs

static ref_t *ref_find(proc_t *p, uint32_t handle)
{
    ref_t *found = NULL;
    for (ref_t *r = g_ref_hh[hmix((uintptr_t)p, handle)]; r; r = r->hh_next)
        if (r->proc == p && r->handle == handle) {
            if (r->node) return r;
            if (!found) found = r;
        }
    return found;
}

static ref_t *ref_find_node(proc_t *p, node_t *n)
{
    for (ref_t *r = g_ref_hn[hmix((uintptr_t)p, (uintptr_t)n)]; r; r = r->hn_next)
        if (r->proc == p && r->node == n) return r;
    return NULL;
}

static void ref_hn_unhash(ref_t *r)
{
    if (!r->hn_hashed) return;
    ref_t **pp = &g_ref_hn[hmix((uintptr_t)r->proc, (uintptr_t)r->node)];
    while (*pp && *pp != r) pp = &(*pp)->hn_next;
    if (*pp) *pp = r->hn_next;
    r->hn_hashed = false;
}

static ref_t *ref_get(proc_t *p, node_t *n)
{
    ref_t *r = ref_find_node(p, n);
    if (r) return r;
    if (g_nrefs_total >= LIM_REF) {
        ERR_RL("кончились", "кончились %s", "ссылки");
        report_full("ссылки");
        return NULL;
    }
    r = xcalloc(1, sizeof *r);
    r->proc = p;
    r->node = n;
    if (n == g_ctx_mgr) {
        r->handle = 0;
    } else {
        uint32_t h = p->next_handle ? p->next_handle : 1;
        p->next_handle = h + 1;
        r->handle = h;
    }
    unsigned hh = hmix((uintptr_t)p, r->handle);
    r->hh_next = g_ref_hh[hh];
    g_ref_hh[hh] = r;
    unsigned hn = hmix((uintptr_t)p, (uintptr_t)n);
    r->hn_next = g_ref_hn[hn];
    g_ref_hn[hn] = r;
    r->hn_hashed = true;
    r->pnext = p->refs;
    if (p->refs) p->refs->pprev = r;
    p->refs = r;
    p->nrefs++;
    r->nnext = n->refs;
    if (n->refs) n->refs->nprev = r;
    n->refs = r;
    n->nrefs++;
    g_nrefs_total++;
    lg("ссылка: pid=%u handle=%u -> узел %llu", p->pid, r->handle, (unsigned long long)n->id);
    return r;
}

// Lookup with the handle-0 rule: (proc, 0) always resolves to the current context manager when there is one.
static ref_t *ref_lookup(proc_t *p, uint32_t handle)
{
    if (handle == 0 && g_ctx_mgr) return ref_get(p, g_ctx_mgr);
    return ref_find(p, handle);
}

static int ref_strong(const ref_t *r) { return r->u_strong + r->b_strong + r->q_strong; }

// No count left. A death subscription does not keep a ref: the kernel deletes the ref (and its death record,
// with any DEAD_BINDER still queued) once strong and weak are 0 (binder_dec_ref -> binder_delete_ref). The C
// servicemanager releases a handle without clearing its death link; keeping the subscription would later
// deliver a DEAD_BINDER whose cookie by then names a newer registration.
static bool ref_idle(const ref_t *r)
{
    return !r->u_strong && !r->u_weak && !r->b_strong && !r->b_weak && !r->q_strong && !r->q_weak;
}

// Drops the ref's queued, undelivered DEAD_BINDER (kernel binder_delete_ref / DEAD_BINDER_AND_CLEAR).
static void ref_drop_death_work(ref_t *r)
{
    work_t *w = r->death_work;
    if (!w) return;
    r->death_work = NULL;
    w->death_ref = NULL;
    wq_remove(w);
    work_free(w);
}

static void ref_detach_node(ref_t *r)
{
    node_t *n = r->node;
    if (!n) return;
    ref_hn_unhash(r);
    if (r->nprev) r->nprev->nnext = r->nnext; else n->refs = r->nnext;
    if (r->nnext) r->nnext->nprev = r->nprev;
    r->nnext = r->nprev = NULL;
    if (ref_strong(r) > 0 && n->internal_strong > 0) n->internal_strong--;
    n->nrefs--;
    r->node = NULL;
}

static void ref_free(ref_t *r)
{
    ref_drop_death_work(r);
    ref_detach_node(r);
    ref_t **pp = &g_ref_hh[hmix((uintptr_t)r->proc, r->handle)];
    while (*pp && *pp != r) pp = &(*pp)->hh_next;
    if (*pp) *pp = r->hh_next;
    proc_t *p = r->proc;
    if (r->pprev) r->pprev->pnext = r->pnext; else p->refs = r->pnext;
    if (r->pnext) r->pnext->pprev = r->pprev;
    p->nrefs--;
    g_nrefs_total--;
    free(r);
}

static void dec_clamped(int *v)
{
    if (*v > 0) (*v)--; else st_ref_underflow++;
}

// Changes one count of a ref by +1 or -1 (clamped at 0) and propagates 0<->1 transitions of its strong total to
// the node. Does not free the ref nor re-evaluate the node: call ref_settle afterwards.
static void ref_add(ref_t *r, int *field, int delta)
{
    bool old = ref_strong(r) > 0;
    if (delta > 0) (*field)++; else dec_clamped(field);
    bool now = ref_strong(r) > 0;
    if (r->node) {
        if (!old && now) r->node->internal_strong++;
        if (old && !now && r->node->internal_strong > 0) r->node->internal_strong--;
    }
}

// Frees the ref if nothing holds it any more, then re-evaluates its node.
static void ref_settle(ref_t *r)
{
    node_t *n = r->node;
    if (ref_idle(r)) {
        // The original never freed refs to live nodes; legacy keeps that (handles stay stable), but the death
        // subscription goes, as the kernel's would with the ref.
        if (!g_legacy || !n) ref_free(r);
        else { r->death = false; ref_drop_death_work(r); }
    }
    if (n) node_changed(n);
}

// ------------------------------------------------------------------------------------------------ holds

static void holds_add(struct holds *h, int kind, void *p)
{
    if (h->n == h->cap) {
        h->cap = h->cap ? h->cap * 2 : 4;
        h->v = xrealloc(h->v, (size_t)h->cap * sizeof *h->v);
    }
    h->v[h->n].kind = kind;
    h->v[h->n].p = p;
    h->n++;
}

static void home_hold(node_t *n, bool strong, struct holds *h)
{
    if (g_legacy) return;
    if (strong) { n->home_q_strong++; n->local_strong++; holds_add(h, H_HOME_S, n); }
    else { n->home_q_weak++; n->local_weak++; holds_add(h, H_HOME_W, n); }
}

// Undoes every hold recorded, newest first.
static void holds_undo(struct holds *h)
{
    while (h->n > 0) {
        struct hold *x = &h->v[--h->n];
        switch (x->kind) {
        case H_REF_S: { ref_t *r = x->p; ref_add(r, &r->q_strong, -1); ref_settle(r); break; }
        case H_REF_W: { ref_t *r = x->p; ref_add(r, &r->q_weak, -1); ref_settle(r); break; }
        case H_HOME_S: { node_t *n = x->p; dec_clamped(&n->home_q_strong); dec_clamped(&n->local_strong); node_changed(n); break; }
        case H_HOME_W: { node_t *n = x->p; dec_clamped(&n->home_q_weak); dec_clamped(&n->local_weak); node_changed(n); break; }
        }
    }
}

// The buffer reached the guest: its pins become ones the guest releases (REF op 4/5, NODE_FREE).
static void holds_commit(struct holds *h)
{
    for (int i = 0; i < h->n; i++) {
        struct hold *x = &h->v[i];
        switch (x->kind) {
        case H_REF_S: { ref_t *r = x->p; dec_clamped(&r->q_strong); r->b_strong++; break; }
        case H_REF_W: { ref_t *r = x->p; dec_clamped(&r->q_weak); r->b_weak++; break; }
        case H_HOME_S: { node_t *n = x->p; dec_clamped(&n->home_q_strong); n->home_strong++; break; }
        case H_HOME_W: { node_t *n = x->p; dec_clamped(&n->home_q_weak); n->home_weak++; break; }
        }
    }
    h->n = 0;
}

// ------------------------------------------------------------------------------------------------ txns

static void txn_link(txn_t *t)
{
    t->gnext = g_txns;
    if (g_txns) g_txns->gprev = t;
    g_txns = t;
    g_ntxns++;
}

// Unlinks and frees a txn record, releasing its target hold. Txns called from inside this one (from_parent)
// now hang off its own parent, as in the kernel's chain.
static void txn_free(txn_t *t)
{
    txn_t *up = t->from_parent;
    for (txn_t *o = g_txns; o && t->nchildren > 0; o = o->gnext)
        if (o->from_parent == t) {
            o->from_parent = up;
            t->nchildren--;
            if (up) up->nchildren++;
        }
    if (up) up->nchildren--;
    if (t->gprev) t->gprev->gnext = t->gnext; else g_txns = t->gnext;
    if (t->gnext) t->gnext->gprev = t->gprev;
    g_ntxns--;
    node_t *n = t->to_node;
    free(t);
    if (n) node_tgt_release(n);
}

// Tells a caller its call failed because the server side vanished.
static void dead_reply_to(conn_t *from)
{
    if (!live(from)) return;
    send_empty(from, SB_R_DEAD_REPLY);
    if (from->outstanding > 0) from->outstanding--;
}

static void node_async_next(node_t *n);

// Drops an undelivered work item: undoes its holds, answers a pending two-way call with DEAD_REPLY.
static void work_drop(work_t *w)
{
    wq_remove(w);
    holds_undo(&w->holds);
    if (w->type == W_NODE) {
        node_t *n = w->node;
        n->work_queued = false;
        n->work_item = NULL;
        work_free(w);
        node_changed(n);
        return;
    }
    if (w->txn) {
        txn_t *t = w->txn;
        w->txn = NULL;
        if (t->from) dead_reply_to(t->from);
        txn_free(t);
    } else if (w->tgt_hold && w->node) {
        node_t *n = w->node;
        w->tgt_hold = false;
        // The node's next one-way may go now; w's hold keeps n alive until the release below.
        if (n->async_pending == w) { n->async_pending = NULL; node_async_next(n); }
        node_tgt_release(n);
    }
    work_free(w);
}

static void proc_enqueue(proc_t *p, work_t *w)
{
    if (p->dying) { work_drop(w); return; }
    wq_push_tail(&p->todo, w);
}

// ------------------------------------------------------------------------------------------------ async slot

// Releases the one-way slot of a conn: the node lock (if this conn holds it) and the target hold.
static void slot_release(conn_t *c)
{
    node_t *n = c->async_node;
    if (!n) return;
    c->async_node = NULL;
    c->async_stale = false;
    if (n->async_holder == c) n->async_holder = NULL;
    node_async_next(n);             // the slot's hold keeps n alive until the release below
    node_tgt_release(n);
}

// One-ways to a node wait behind it in the node's own queue (kernel node->async_todo); only one at a time is
// in the process queue, so the delivery loop never walks over blocked items.
static void oneway_enqueue(proc_t *p, work_t *w)
{
    node_t *n = w->node;
    if (g_async_off || p->dying) { proc_enqueue(p, w); return; }
    if (n->async_pending || (n->async_holder && live(n->async_holder))) {
        wq_push_tail(&n->async_todo, w);
        p->async_blocked++;
        return;
    }
    n->async_pending = w;
    wq_push_tail(&p->todo, w);
}

// The node is free (or its holder is gone): its next one-way moves to the process queue.
static void node_async_next(node_t *n)
{
    proc_t *p = n->owner;
    if (!p || n->async_pending || !n->async_todo.head) return;
    if (p->dying) {
        while (n->async_todo.head) {
            p->async_blocked--;
            work_drop(n->async_todo.head);
        }
        return;
    }
    if (!g_async_off && n->async_holder && live(n->async_holder)) return;
    work_t *w = n->async_todo.head;
    wq_remove(w);
    p->async_blocked--;
    n->async_pending = w;
    wq_push_tail(&p->todo, w);
    kick(p);
}

// ------------------------------------------------------------------------------------------------ delivery

static bool item_blocked(const work_t *w)
{
    return !g_async_off && w->oneway && w->node && w->node->async_holder && live(w->node->async_holder);
}

static bool conn_eligible(const conn_t *c, const work_t *w, bool allow_main)
{
    if (!live(c) || !c->waiting || c->outstanding || c->stack || !c->looper || c->is_wake) return false;
    if (!allow_main && c->tid == c->proc->pid) return false;
    // A thread still holding a one-way gets no second one-way: the shim would cancel the first's ASYNC_DONE.
    // Other work may go to it: with WAIT credits, "waiting" inside a handler only comes from a WAIT that found
    // nothing unread, and a thread whose slot outlives its handler (buffer freed by another thread, GB:660)
    // really is in its pool loop.
    if (w->oneway && c->async_node && !c->async_stale) return false;
    return true;
}

// Delivers one item to conn c. Returns true if the conn consumed a message (or died trying), false if the item
// vanished (a NODE item with no op due) and the conn is still free.
static bool deliver(conn_t *c, work_t *w)
{
    proc_t *p = c->proc;
    if (w->type == W_NODE) {
        node_t *n = w->node;
        int op = node_eval(n);
        wq_remove(w);
        if (op < 0) {
            n->work_queued = false;
            n->work_item = NULL;
            work_free(w);
            node_maybe_free(n);
            return false;
        }
        lg("  работа -> pid=%u/%u тип=%u", p->pid, c->tid, SB_R_REF);
        if (send_ref(c, (uint32_t)op, n) < 0) {
            // The conn is dead: the op is still due, another thread gets it.
            wq_push_head(&p->todo, w);
            return true;
        }
        node_apply(n, op);
        if (node_eval(n) >= 0) {
            // The follow-up op (ACQUIRE after INCREFS, DECREFS after RELEASE) goes to the same thread, so the
            // guest executes them in order.
            wq_push_head(&c->todo, w);
        } else {
            n->work_queued = false;
            n->work_item = NULL;
            work_free(w);
            node_maybe_free(n);
        }
        return true;
    }

    wq_remove(w);
    if (w->txn && c->stack && c->outstanding == 0 && !w->private_routed) {
        st_reentrant++;
        err("★ pid=%u/%u получает транзакцию код=%u, не ответив на предыдущую", p->pid, c->tid, w->code);
    }
    struct stat_e *s = NULL;
    if (w->is_txn && (s = stat_get(p->pid, w->code))) s->delivered++;
    if (w->txn) { w->txn->next = c->stack; c->stack = w->txn; }
    if (w->type == SB_R_SPAWN) p->loopers++;
    if (w->oneway && c->async_node) slot_release(c);   // a stale slot: the shim forgot it already
    lg("  работа -> pid=%u/%u тип=%u", p->pid, c->tid, w->type);
    if (send_msg(c, w->type, w->body, w->len, w->fds, w->nfds) < 0) {
        if (s) s->delivered--;
        if (w->txn && c->stack == w->txn) { c->stack = w->txn->next; w->txn->next = NULL; }
        if (w->type == SB_R_SPAWN && p->loopers > 0) p->loopers--;
        ERR_RL("РАБОТА НЕ УШЛА", "★★ РАБОТА НЕ УШЛА к pid=%u/%u (тип=%u) — соединение мертво, возвращаю в очередь",
               p->pid, c->tid, w->type);
        st_requeue++;
        // A private item stays with its (dead) thread: closing it answers the caller with DEAD_REPLY.
        wq_push_head(w->private_routed ? &c->todo : &p->todo, w);
        return true;
    }
    free(w->fds);
    w->fds = NULL;
    w->nfds = 0;   // now owned by the output path
    if (w->oneway && w->node) {
        node_t *n = w->node;
        if (n->async_pending == w) n->async_pending = NULL;
        n->async_holder = c;
        n->async_since = time(NULL);
        c->async_node = n;          // the target hold moves to the slot
        c->async_since = n->async_since;
        c->async_stale = false;
        w->tgt_hold = false;
    }
    holds_commit(&w->holds);        // the pins now belong to the guest buffer
    work_free(w);
    return true;
}

// True while the pump has not read our previous wake: another one would only pile up. The shim turns each
// into a byte in a blocking socketpair that the guest drains only in its ioctl; once that fills, the pump
// stops reading and the daemon would cut it at OUT_MAX, after which the process is never woken again.
static bool wake_unread(conn_t *c)
{
    if (c->outoff < c->outlen) return true;
    int q = 0;
    return ioctl(c->fd, SIOCOUTQ, &q) == 0 && q > 0;
}

// No thread can take the queued work: wake the process's pollers and maybe ask for one more looper.
static void no_thread(proc_t *p)
{
    for (conn_t *c = p->conns; c; c = c->pnext)
        if (live(c) && c->waiting && !c->is_wake && c->outstanding > 0) {
            lg("  ⚠ pid=%u/%u ждёт свой ответ — работу ему не даём", p->pid, c->tid);
            break;
        }
    bool woke = false;
    for (conn_t *c = p->conns; c; c = c->pnext)
        if (live(c) && c->is_wake) {
            woke = true;
            if (wake_unread(c)) continue;
            send_empty(c, SB_R_OK);
            lg("  будильник pid=%u", p->pid);
        }
    if (!woke) lg("  ⚠ у pid=%u нет будильника, работа ждёт ioctl", p->pid);
    if (!p->spawn_pending && (uint32_t)p->loopers < p->max_threads) {
        p->spawn_pending = true;
        wq_push_tail(&p->todo, work_new(SB_R_SPAWN));
    }
}

static void kick(proc_t *p)
{
    if (!p || p->dying) return;
    if (p->in_kick) { p->kick_again = true; return; }
    p->in_kick = true;
    do {
        p->kick_again = false;
        // 1. Private queues first: nested calls go to the very thread that waits in its own call.
        for (conn_t *c = p->conns; c; c = c->pnext) {
            while (live(c) && c->waiting && c->todo.head)
                if (deliver(c, c->todo.head)) break;
        }
        // 2. The shared process queue.
        for (;;) {
            work_t *w = p->todo.head;
            while (w && item_blocked(w)) w = w->next;
            if (!w) break;
            conn_t *pick = NULL;
            for (conn_t *c = p->conns; c && !pick; c = c->pnext)
                if (conn_eligible(c, w, false)) pick = c;
            for (conn_t *c = p->conns; c && !pick; c = c->pnext)
                if (conn_eligible(c, w, true)) pick = c;
            if (!pick) { no_thread(p); break; }
            deliver(pick, w);
        }
    } while (p->kick_again);
    p->in_kick = false;
}

// ------------------------------------------------------------------------------------------------ node retire

struct plist { proc_t **v; int n, cap; };

static void plist_add(struct plist *l, proc_t *p)
{
    for (int i = 0; i < l->n; i++) if (l->v[i] == p) return;
    if (l->n == l->cap) { l->cap = l->cap ? l->cap * 2 : 8; l->v = xrealloc(l->v, (size_t)l->cap * sizeof *l->v); }
    l->v[l->n++] = p;
}

static work_t *death_work_new(uint16_t type, uint64_t cookie)
{
    work_t *w = work_new(type);
    w->body = xcalloc(1, 8);
    w->len = 8;
    wr64(w->body, cookie);
    return w;
}

// Links a queued DEAD_BINDER to its ref, so that a CLEAR or the ref's end can take it back.
static void death_work_link(ref_t *r, work_t *w)
{
    ref_drop_death_work(r);
    r->death_work = w;
    w->death_ref = r;
}

// The node is gone (owner died, or its address was reused with another cookie): notify death subscribers,
// detach every ref. The struct itself lives on until nothing pins it any more.
static void node_retire(node_t *n)
{
    struct plist kicks = { 0 };
    while (n->refs) {
        ref_t *r = n->refs;
        bool idle = ref_idle(r);
        // An idle ref would not exist in the kernel any more (nor its subscription).
        if (r->death && !idle && !r->proc->dying) {
            work_t *w = death_work_new(SB_R_DEAD_BINDER, r->death_cookie);
            death_work_link(r, w);
            proc_enqueue(r->proc, w);
            plist_add(&kicks, r->proc);
        }
        ref_detach_node(r);
        if (idle) ref_free(r);
    }
    n->nrefs = 0;
    n->internal_strong = 0;
    node_unhash(n);
    n->dead = true;
    if (n->work_item) {
        work_t *w = n->work_item;
        wq_remove(w);
        n->work_item = NULL;
        n->work_queued = false;
        work_free(w);
    }
    n->async_holder = NULL;
    if (g_ctx_mgr == n) g_ctx_mgr = NULL;
    node_async_next(n);
    for (int i = 0; i < kicks.n; i++) kick(kicks.v[i]);
    free(kicks.v);
    node_maybe_free(n);
}

// ------------------------------------------------------------------------------------------------ translate

// Translates the objects of a transaction or reply from src's view into dst's. Returns 0 or -1.
// in_fds/nin: descriptors that came with the message, in offsets order. out_fds/nout: those used, which the
// receiver gets by index. Holds taken are recorded in h; the caller undoes them on failure.
static int translate(proc_t *src, proc_t *dst, conn_t *conn, uint8_t *data, uint64_t size, const uint8_t *offs,
                     uint64_t nobj, int *in_fds, int nin, int *out_fds, int *nout, struct holds *h)
{
    int fd_idx = 0;
    *nout = 0;
    for (uint64_t i = 0; i < nobj; i++) {
        uint64_t off = rd64(offs + i * 8);
        if (off > size || size - off < 16 || (off & 3)) {
            st_badoff++;
            err("смещение объекта %llu вне данных (%llu байт)", (unsigned long long)off, (unsigned long long)size);
            return -1;
        }
        uint8_t *o = data + off;
        uint32_t type = rd32(o);
        switch (type) {
        case T_BINDER:
        case T_WEAK_BINDER: {
            bool strong = type == T_BINDER;
            node_t *n = node_get(src, rd32(o + 8), rd32(o + 12));
            if (!n) return -1;
            if (n->owner == dst) {
                home_hold(n, strong, h);
                break;
            }
            ref_t *r = ref_get(dst, n);
            if (!r) { node_maybe_free(n); return -1; }
            if (strong) { ref_add(r, &r->q_strong, 1); holds_add(h, H_REF_S, r); }
            else { ref_add(r, &r->q_weak, 1); holds_add(h, H_REF_W, r); }
            wr32(o, strong ? T_HANDLE : T_WEAK_HANDLE);
            wr32(o + 8, r->handle);
            wr32(o + 12, 0);
            // Announce on the sender's own conn, now: the guest must see BR_INCREFS/BR_ACQUIRE before
            // TRANSACTION_COMPLETE (the shim makes that from our R_ACK, which comes last).
            // An op is applied only once it is on its way; if the conn died, node_changed below queues it for
            // another thread of the owner.
            if (g_legacy) {
                if (strong && !n->legacy_announced && live(conn) && conn->proc == n->owner &&
                    send_ref(conn, 0, n) == 0 && send_ref(conn, 1, n) == 0) {
                    n->legacy_announced = true;
                    n->has_weak = n->has_strong = true;
                }
            } else if (live(conn) && conn->proc == n->owner) {
                int op;
                while ((op = node_eval(n)) == 0 || op == 1) {
                    if (send_ref(conn, (uint32_t)op, n) < 0) break;
                    node_apply(n, op);
                }
            }
            node_changed(n);
            break;
        }
        case T_HANDLE:
        case T_WEAK_HANDLE: {
            bool strong = type == T_HANDLE;
            uint32_t handle = rd32(o + 8);
            ref_t *r = ref_lookup(src, handle);
            if (!r) { err("нет ссылки handle=%u у pid=%u", handle, src->pid); return -1; }
            node_t *n = r->node;
            if (!n) { err("ссылка handle=%u указывает на умерший узел", handle); return -1; }
            if (n->owner == dst) {
                wr32(o, strong ? T_BINDER : T_WEAK_BINDER);
                wr32(o + 8, (uint32_t)n->ptr);
                wr32(o + 12, (uint32_t)n->cookie);
                home_hold(n, strong, h);
            } else {
                ref_t *r2 = ref_get(dst, n);
                if (!r2) return -1;
                if (strong) { ref_add(r2, &r2->q_strong, 1); holds_add(h, H_REF_S, r2); }
                else { ref_add(r2, &r2->q_weak, 1); holds_add(h, H_REF_W, r2); }
                wr32(o + 8, r2->handle);
                wr32(o + 12, 0);
                node_changed(n);
            }
            break;
        }
        case T_FD:
            if (fd_idx >= nin) { err("объект FD без описателя в SCM_RIGHTS"); return -1; }
            out_fds[(*nout)++] = in_fds[fd_idx];
            wr32(o + 8, (uint32_t)fd_idx);
            fd_idx++;
            break;
        default:
            err("объект типа 0x%08x не поддержан (PTR/FDA — задел Android 8+)", type);
            return -1;
        }
    }
    return 0;
}

// ------------------------------------------------------------------------------------------------ handlers

// Takes the descriptors bound to this message from the head of the conn's FIFO. Returns how many it got.
static int take_fds(conn_t *c, int want, int *dst)
{
    int got = want < c->nfifo ? want : c->nfifo;
    if (got > 0) {
        memcpy(dst, c->fifo, (size_t)got * sizeof(int));
        memmove(c->fifo, c->fifo + got, (size_t)(c->nfifo - got) * sizeof(int));
        c->nfifo -= got;
    }
    return got < 0 ? 0 : got;
}

static void report_full(const char *what);
static void pool_report(const char *reason);

static void report_full(const char *what)
{
    if (g_reported_full) return;
    g_reported_full = true;
    pool_report(what);
}


static proc_t *proc_find(uint32_t pid)
{
    for (proc_t *p = g_procs; p; p = p->gnext) if (p->pid == pid) return p;
    return NULL;
}

static void h_hello(conn_t *c, const struct sb_hdr_s *hdr, const uint8_t *b, uint32_t blen)
{
    if (blen < 16) return;
    uint32_t pid = rd32(b), uid = rd32(b + 4), gid = rd32(b + 8), first = rd32(b + 12);
    c->tid = hdr->tid;
    if (c->proc) {
        // A second HELLO on a registered conn: only the answer is repeated.
        send_direct(c, SB_R_OK);
        return;
    }
    proc_t *p = proc_find(pid);
    if (!p) {
        if (g_nprocs >= LIM_PROC) {
            ERR_RL("кончились", "кончились %s", "процессы");
            report_full("процессы");
            conn_mark_closing(c);
            return;
        }
        p = xcalloc(1, sizeof *p);
        p->pid = pid; p->uid = uid; p->gid = gid;
        p->gnext = g_procs;
        if (g_procs) g_procs->gprev = p;
        g_procs = p;
        g_nprocs++;
        lg("процесс pid=%u uid=%u пришёл", pid, uid);
    }
    c->proc = p;
    c->is_wake = first == 2;
    c->pprev = p->conns_tail;
    c->pnext = NULL;
    if (p->conns_tail) p->conns_tail->pnext = c; else p->conns = c;
    p->conns_tail = c;
    p->nconns++;
    send_direct(c, SB_R_OK);
}

static void h_set_ctx_mgr(conn_t *c)
{
    if (g_ctx_mgr) {
        err("диспетчер контекста уже занят");
        send_direct(c, SB_R_ERROR);
        return;
    }
    node_t *n = node_get(c->proc, 0, 0);
    if (n) {
        g_ctx_mgr = n;
        n->is_ctx_mgr = true;
        n->has_strong = n->has_weak = true;
        n->local_strong++;
        n->local_weak++;
        lg("★ диспетчер контекста: pid=%u", c->proc->pid);
    }
    send_direct(c, SB_R_OK);
}

// Service name of a servicemanager call, for the verbose log only.
static void svc_name(const uint8_t *d, uint64_t size, char *out, size_t outsz)
{
    out[0] = 0;
    uint64_t p = 0;
    if (size > 3) p = 4;   // strict-mode policy
    for (int s = 0; s < 2; s++) {
        if (p + 4 > size) return;
        int32_t n = (int32_t)rd32(d + p);
        p += 4;
        if (n < 0) { if (s == 1) return; continue; }
        uint64_t bytes = ((uint64_t)n + 1) * 2;
        if (s == 1) {
            size_t k = 0;
            for (int32_t i = 0; i < n && i < 0x78 && p + (uint64_t)i * 2 + 2 <= size && k + 1 < outsz; i++) {
                uint16_t ch;
                memcpy(&ch, d + p + (uint64_t)i * 2, 2);
                out[k++] = ch >= 0x20 && ch < 0x7f ? (char)ch : '?';
            }
            out[k] = 0;
            return;
        }
        p += (bytes + 3) & ~3ull;
    }
}

static void h_transact(conn_t *c, const struct sb_hdr_s *hdr, uint8_t *b, uint32_t blen)
{
    proc_t *p = c->proc;
    int in_fds[SB_MAXFDS];
    int want = hdr->nfds > SB_MAXFDS ? SB_MAXFDS : hdr->nfds;
    int nin = take_fds(c, want, in_fds);

    if (blen < SB_TXN) {
        err("короткая транзакция");
        close_fds(in_fds, nin);
        send_empty(c, SB_R_ACK);
        return;
    }
    uint32_t handle = rd32(b), code = rd32(b + 4), flags = rd32(b + 8);
    uint64_t ds = rd64(b + 0x28), os = rd64(b + 0x30);
    uint64_t room = blen - SB_TXN;
    if (ds > room || os > room - ds || (os & 7)) {
        err("транзакция не влезла");
        close_fds(in_fds, nin);
        send_empty(c, SB_R_ACK);
        return;
    }
    bool oneway = flags & TF_ONE_WAY;
    if (nin < hdr->nfds) {
        err("объект FD без описателя в SCM_RIGHTS");
        close_fds(in_fds, nin);
        send_empty(c, SB_R_FAILED_REPLY);
        send_empty(c, SB_R_ACK);
        return;
    }

    node_t *n = NULL;
    if (handle == 0) {
        n = g_ctx_mgr;
        if (!n) err("нет диспетчера контекста, а обращаются к handle 0");
    } else {
        ref_t *r = ref_find(p, handle);
        if (!r) err("pid=%u не владеет handle=%u", p->pid, handle);
        else if (!r->node) {
            st_nohandle++;
            err("★ handle=%u у pid=%u указывает в пустоту (узел снят)", handle, p->pid);
        } else n = r->node;
    }
    txn_t *t = NULL;
    if (n && (!n->owner || n->dead || n->owner->dying)) n = NULL;
    if (n && !oneway) {
        if (g_ntxns >= LIM_TXN) {
            ERR_RL("кончились", "кончились %s", "записи транзакций");
            report_full("записи транзакций");
            n = NULL;
        } else {
            t = xcalloc(1, sizeof *t);
        }
    }
    if (!n) {
        st_deadtgt++;
        ERR_RL("адресат мёртв", "★ отказ «адресат мёртв»: pid=%u/%u handle=%u код=%u", p->pid, c->tid, handle, code);
        close_fds(in_fds, nin);
        send_empty(c, SB_R_DEAD_REPLY);
        send_empty(c, SB_R_ACK);
        return;
    }
    proc_t *owner = n->owner;
    uint32_t len = (uint32_t)(SB_TXN + ds + os);
    // Queued-work budget of the target process (a message into its empty queue always fits) and the
    // descriptors all queues may hold.
    bool full = g_q_fds + nin > g_fd_budget;
    if (owner->q_bytes > 0 || owner->q_fds > 0)
        full = full || owner->q_bytes + len > QB_PROC || (oneway && owner->q_async + len > QB_ASYNC) ||
               g_q_bytes + len > QB_ALL || owner->q_fds + nin > g_fd_budget / 4;
    if (full) {
        st_qfull++;
        ERR_RL("очередь переполнена", "★ очередь pid=%u переполнена (%zu байт, %d описателей) — отказ pid=%u/%u код=%u%s",
               owner->pid, owner->q_bytes, owner->q_fds, p->pid, c->tid, code, oneway ? " (односторонняя)" : "");
        free(t);
        close_fds(in_fds, nin);
        send_empty(c, SB_R_FAILED_REPLY);
        send_empty(c, SB_R_ACK);
        return;
    }
    uint8_t *data = b + SB_TXN;
    struct holds h = { 0 };
    int out_fds[SB_MAXFDS];
    int nout = 0;
    // Pin the target for the whole translate: a failing translate can release the node otherwise.
    node_tgt_hold(n);
    if (translate(p, owner, c, data, ds, data + ds, os / 8, in_fds, nin, out_fds, &nout, &h) < 0) {
        holds_undo(&h);
        free(h.v);
        free(t);
        close_fds(in_fds, nin);
        send_empty(c, SB_R_FAILED_REPLY);
        send_empty(c, SB_R_ACK);
        node_tgt_release(n);
        return;
    }
    close_fds(in_fds + nout, nin - nout);   // descriptors no FD object asked for

    if (t) {
        t->created = time(NULL);
        t->from = c;
        t->from_parent = c->stack;
        if (c->stack) c->stack->nchildren++;
        t->to_proc = owner;
        t->to_node = n;         // the hold taken above now belongs to the txn
        t->code = code;
        t->flags = flags;
        txn_link(t);
        if (c->outstanding)
            err("★ у pid=%u/%u уже %d незакрытых вызовов, добавляем код=%u", p->pid, c->tid, c->outstanding, code);
        c->outstanding++;
    }

    uint8_t *body = xcalloc(1, len);
    memcpy(body, b, len);
    wr32(body + 0x0c, p->pid);
    wr32(body + 0x10, p->uid);
    wr64(body + 0x18, n->ptr);
    wr64(body + 0x20, n->cookie);

    if (g_verbose && handle == 0 && code >= 1 && code <= 3) {
        char name[0x80];
        svc_name(data, ds, name, sizeof name);
        if (name[0]) lg("  диспетчер: код=%u имя «%s»", code, name);
    }
    lg("транзакция pid=%u/%u -> pid=%u код=%u %s(%llu байт, объектов %llu)", p->pid, c->tid, owner->pid, code,
       oneway ? "односторонняя " : "", (unsigned long long)ds, (unsigned long long)(os / 8));

    work_t *w = work_new(SB_R_TRANSACTION);
    w->txn = t;
    w->is_txn = true;
    w->oneway = oneway;
    w->tgt_hold = oneway;       // for a two-way call the txn owns the hold
    w->code = code;
    w->node = n;
    w->body = body;
    w->len = len;
    w->holds = h;
    if (nout) {
        w->fds = xcalloc((size_t)nout, sizeof(int));
        memcpy(w->fds, out_fds, (size_t)nout * sizeof(int));
        w->nfds = nout;
    }
    w->acct = owner;
    w->acct_bytes = len;
    w->acct_fds = nout;
    owner->q_bytes += len;
    if (oneway) owner->q_async += len;
    owner->q_fds += nout;
    g_q_bytes += len;
    g_q_fds += nout;
    struct stat_e *s = stat_get(owner->pid, code);
    if (s) { s->accepted++; if (oneway) s->oneway++; }

    // Kernel rule: a two-way call into a process that has a thread waiting further up this call chain goes to
    // that thread.
    conn_t *target = NULL;
    if (!oneway)
        for (txn_t *x = c->stack; x; x = x->from_parent)
            if (live(x->from) && x->from->proc == owner) { target = x->from; break; }
    if (target) {
        w->private_routed = true;
        wq_push_tail(&target->todo, w);
    } else if (oneway) {
        oneway_enqueue(owner, w);
    } else {
        proc_enqueue(owner, w);
    }
    kick(owner);
    send_empty(c, SB_R_ACK);
}

static bool is_obj_type(uint32_t w)
{
    return w == T_BINDER || w == T_WEAK_BINDER || w == T_HANDLE || w == T_WEAK_HANDLE || w == T_FD;
}

static void h_reply(conn_t *c, const struct sb_hdr_s *hdr, uint8_t *b, uint32_t blen)
{
    proc_t *p = c->proc;
    int in_fds[SB_MAXFDS];
    int want = hdr->nfds > SB_MAXFDS ? SB_MAXFDS : hdr->nfds;
    int nin = take_fds(c, want, in_fds);
    uint64_t ds = 0, os = 0;
    if (blen >= SB_TXN) { ds = rd64(b + 0x28); os = rd64(b + 0x30); }
    uint64_t room = blen >= SB_TXN ? blen - SB_TXN : 0;
    if (blen < SB_TXN || ds > room || os > room - ds || (os & 7)) {
        err("короткий ответ");
        close_fds(in_fds, nin);
        send_empty(c, SB_R_ACK);
        return;
    }
    txn_t *t = c->stack;
    if (!t) {
        ERR_RL("ответ без транзакции", "ответ без транзакции у pid=%u/%u", p->pid, c->tid);
        close_fds(in_fds, nin);
        send_empty(c, SB_R_ACK);
        return;
    }
    int depth = 0;
    for (txn_t *x = t; x; x = x->next) depth++;
    c->stack = t->next;
    t->next = NULL;
    if (c->stack)
        lg("вложенный вызов: у pid=%u/%u в стеке %d, отвечаем код=%u (под ним код=%u)", p->pid, c->tid, depth,
           t->code, c->stack->code);
    conn_t *from = live(t->from) ? t->from : NULL;
    int waits = from ? from->outstanding : -1;
    uint8_t *data = b + SB_TXN;
    if (from && from->outstanding == 0)
        err("★ ответ коду=%u уходит pid=%u/%u, который ничего не ждёт", t->code, from->proc->pid, from->tid);

    // Diagnostics for BinderGuard: a reply that starts with what looks like a pointer or a bare object.
    if (ds >= 4) {
        uint32_t w0 = rd32(data), w1 = ds >= 8 ? rd32(data + 4) : 0;
        int left = 0;
        for (txn_t *x = c->stack; x; x = x->next) left++;
        if (said_ptr < 40 && !is_obj_type(w0) && w0 >= 0x00100000u && w0 < 0x7f000000u && os <= 7) {
            said_ptr++;
            err("★★★ ОТВЕТ НАЧИНАЕТСЯ С УКАЗАТЕЛЯ 0x%08x (следом 0x%08x) на код=%u: отвечает pid=%u/%u (своих "
                "вызовов без ответа %d, в стеке ещё %d) -> pid=%u/%u (ждёт %d), данных %llu, смещений %llu",
                w0, w1, t->code, p->pid, c->tid, c->outstanding, left, from ? from->proc->pid : 0,
                from ? from->tid : 0, waits, (unsigned long long)ds, (unsigned long long)(os / 8));
        }
        if (said_bare < 40 && t->to_node != g_ctx_mgr &&
            (w0 == T_BINDER || w0 == T_HANDLE || w0 == T_WEAK_BINDER || w0 == T_WEAK_HANDLE)) {
            said_bare++;
            st_bareobj++;
            err("★★★ ОТВЕТ ГОЛЫМ ОБЪЕКТОМ (тип 0x%08x) на код=%u: отвечает pid=%u/%u%s -> pid=%u/%u, смещений %llu, "
                "у получателя незакрытых вызовов %d",
                w0, t->code, p->pid, c->tid, (g_ctx_mgr && g_ctx_mgr->owner == p) ? " (ДИСПЕТЧЕР!)" : "",
                from ? from->proc->pid : 0, from ? from->tid : 0, (unsigned long long)(os / 8), waits);
        }
    }
    uint32_t code = t->code;
    txn_free(t);

    if (!from) {
        close_fds(in_fds, nin);
        send_empty(c, SB_R_ACK);
        return;
    }
    if (!live(from)) { close_fds(in_fds, nin); send_empty(c, SB_R_ACK); return; }
    struct holds h = { 0 };
    int out_fds[SB_MAXFDS];
    int nout = 0;
    // The caller stays "outstanding" through translate, so no kick can hand it process work meanwhile.
    int tr = translate(p, from->proc, c, data, ds, data + ds, os / 8, in_fds, nin, out_fds, &nout, &h);
    if (from->outstanding > 0) from->outstanding--;
    if (tr < 0 || !live(from)) {
        holds_undo(&h);
        free(h.v);
        close_fds(in_fds, nin);
        if (live(from)) send_empty(from, SB_R_FAILED_REPLY);
        send_empty(c, SB_R_ACK);
        return;
    }
    close_fds(in_fds + nout, nin - nout);
    lg("ответ pid=%u/%u -> pid=%u/%u код=%u (%llu байт, объектов %llu, описателей %d)", p->pid, c->tid,
       from->proc->pid, from->tid, code, (unsigned long long)ds, (unsigned long long)(os / 8), nout);
    if (send_msg(from, SB_R_REPLY, b, blen, out_fds, nout) < 0) {
        holds_undo(&h);
        close_fds(out_fds, nout);
    } else {
        holds_commit(&h);
    }
    free(h.v);
    send_empty(c, SB_R_ACK);
}

static void h_ref(conn_t *c, const uint8_t *b, uint32_t blen)
{
    if (blen < 8) return;
    uint32_t op = rd32(b), handle = rd32(b + 4);
    ref_t *r = ref_lookup(c->proc, handle);
    if (!r) {
        if (op <= 1) err("BC_%u на неизвестный handle=%u (pid=%u)", op, handle, c->proc->pid);
        return;
    }
    switch (op) {
    case 0: ref_add(r, &r->u_weak, 1); break;
    case 1: ref_add(r, &r->u_strong, 1); break;
    case 2: ref_add(r, &r->u_strong, -1); break;
    case 3: ref_add(r, &r->u_weak, -1); break;
    case 4: ref_add(r, &r->b_strong, -1); break;
    case 5: ref_add(r, &r->b_weak, -1); break;
    default: break;
    }
    ref_settle(r);
}

// The node a guest names by (ptr, cookie): the live one, or one retired when its address was reused with
// another cookie, which still waits for the frees and REF_DONEs of its old life.
static node_t *node_find_exact(proc_t *p, uint64_t ptr, uint64_t cookie)
{
    node_t *n = node_find(p, ptr);
    if (n && n->cookie == cookie) return n;
    for (n = p->nodes; n; n = n->pnext)
        if (!n->hashed && n->ptr == ptr && n->cookie == cookie) return n;
    return NULL;
}

static void h_ref_done(conn_t *c, const uint8_t *b, uint32_t blen)
{
    if (blen < 24 || g_legacy) return;
    uint32_t op = rd32(b);
    uint64_t ptr = rd64(b + 8), cookie = rd64(b + 16);
    node_t *n = node_find_exact(c->proc, ptr, cookie);
    if (!n) { st_refdone_unmatched++; return; }
    if (op == 0 && n->pending_weak) { n->pending_weak = false; dec_clamped(&n->local_weak); }
    else if (op == 1 && n->pending_strong) { n->pending_strong = false; dec_clamped(&n->local_strong); }
    else { st_refdone_unmatched++; return; }
    node_changed(n);
}

static void h_node_free(conn_t *c, const uint8_t *b, uint32_t blen)
{
    if (blen < 24) return;
    uint32_t op = rd32(b);
    uint64_t ptr = rd64(b + 8), cookie = rd64(b + 16);
    node_t *n = g_legacy ? node_find(c->proc, ptr) : node_find_exact(c->proc, ptr, cookie);
    bool ok = n && n->cookie == cookie;
    if (ok && !g_legacy) {
        if (op == 1 && n->home_strong > 0) { n->home_strong--; dec_clamped(&n->local_strong); }
        else if (op == 0 && n->home_weak > 0) { n->home_weak--; dec_clamped(&n->local_weak); }
        else ok = false;
    }
    if (!ok) {
        st_nf_unmatched++;
        if (st_nf_unmatched <= 20)
            err("NODE_FREE без пары: pid=%u op=%u ptr=0x%llx cookie 0x%llx", c->proc->pid, op,
                (unsigned long long)ptr, (unsigned long long)cookie);
        else
            lg("NODE_FREE без пары: pid=%u op=%u ptr=0x%llx cookie 0x%llx", c->proc->pid, op,
               (unsigned long long)ptr, (unsigned long long)cookie);
        return;
    }
    st_nf_ok++;
    if (!g_legacy) node_changed(n);
}

static void h_looper(conn_t *c, const uint8_t *b, uint32_t blen)
{
    if (blen < 4) return;
    proc_t *p = c->proc;
    switch (rd32(b)) {
    case 0: p->spawn_pending = false; c->looper = true; break;
    case 1: p->loopers++; c->looper = true; break;
    case 2: c->looper = false; if (p->loopers > 0) p->loopers--; break;
    default: break;
    }
}

static bool proc_has_looper(const proc_t *p)
{
    for (const conn_t *c = p->conns; c; c = c->pnext)
        if (live(c) && c->looper && !c->is_wake) return true;
    return false;
}

// The answer to a thread's own death command (DEAD_BINDER for a dead node, CLEAR_DEATH_DONE). The kernel puts
// it on the thread's queue only for a looper, else on the process queue with a wake-up: linkToDeath and
// unlinkToDeath flush their commands without reading, so on a main thread it would sit in the socket until
// some later, unrelated call reads it and runs the handler inside that call. A process with no looper at all
// still gets it on the thread.
static void death_answer(conn_t *c, ref_t *r, uint16_t type, uint64_t cookie)
{
    proc_t *p = c->proc;
    if (c->looper || !proc_has_looper(p)) {
        send_cookie(c, type, cookie);
        return;
    }
    work_t *w = death_work_new(type, cookie);
    if (r) death_work_link(r, w);
    proc_enqueue(p, w);
    kick(p);
}

static void h_death(conn_t *c, const uint8_t *b, uint32_t blen)
{
    if (blen < 16) return;
    uint32_t op = rd32(b), handle = rd32(b + 4);
    uint64_t cookie = rd64(b + 8);
    ref_t *r = ref_lookup(c->proc, handle);
    if (!r) { err("извещение о смерти на неизвестный handle=%u", handle); return; }
    if (op == 0) {
        if (r->node) {
            r->death = true;
            r->death_cookie = cookie;
            lg("подписка на смерть: pid=%u handle=%u", c->proc->pid, handle);
        } else {
            death_answer(c, r, SB_R_DEAD_BINDER, cookie);
        }
        return;
    }
    // A DEAD_BINDER still queued for this ref is dropped, not delivered after the CLEAR_DEATH_DONE: libbinder's
    // CLEAR_DONE does decWeak(proxy), which may free the BpBinder the late DEAD_BINDER would then use. (The
    // kernel delivers DEAD_BINDER first and CLEAR_DONE after BC_DEAD_BINDER_DONE, which the shim does not
    // forward, so that order cannot be kept here.)
    r->death = false;
    ref_drop_death_work(r);
    death_answer(c, NULL, SB_R_CLEAR_DEATH_DONE, cookie);
    ref_settle(r);
}

static void h_async_done(conn_t *c)
{
    if (!c->async_node) return;
    slot_release(c);
    kick(c->proc);
}

static void dispatch(conn_t *c, const struct sb_hdr_s *hdr, uint8_t *b, uint32_t blen)
{
    // Descriptors only ride on TRANSACT/REPLY: anything else that brings some loses them.
    if (hdr->nfds && hdr->type != SB_TRANSACT && hdr->type != SB_REPLY) {
        int tmp[SB_MAXFDS];
        int n = take_fds(c, hdr->nfds > SB_MAXFDS ? SB_MAXFDS : hdr->nfds, tmp);
        close_fds(tmp, n);
        lg("описатели на сообщении тип=%u закрыты: %d", hdr->type, n);
    }
    if (!c->proc && hdr->type != SB_HELLO && hdr->type != SB_BYE) {
        ERR_RL("до HELLO", "сообщение тип=%u до HELLO — пропускаю", hdr->type);
        if (hdr->type == SB_TRANSACT || hdr->type == SB_REPLY) {
            int tmp[SB_MAXFDS];
            close_fds(tmp, take_fds(c, hdr->nfds > SB_MAXFDS ? SB_MAXFDS : hdr->nfds, tmp));
        }
        return;
    }
    switch (hdr->type) {
    case SB_HELLO: h_hello(c, hdr, b, blen); break;
    case SB_SET_CTX_MGR: h_set_ctx_mgr(c); break;
    case SB_SET_MAX_THREADS: if (blen >= 4) c->proc->max_threads = rd32(b); break;
    case SB_TRANSACT: h_transact(c, hdr, b, blen); break;
    case SB_REPLY: h_reply(c, hdr, b, blen); break;
    case SB_REF: h_ref(c, b, blen); break;
    case SB_REF_DONE: h_ref_done(c, b, blen); break;
    case SB_LOOPER: h_looper(c, b, blen); break;
    case SB_DEATH: h_death(c, b, blen); break;
    case SB_DEAD_DONE: break;
    case SB_WAIT:
        if (c->unread > 0) {
            // The shim reads a message we already sent (an R_REF/R_ACK of its own call, a reply that came
            // first): not a thread looking for work.
            c->unread--;
            break;
        }
        lg("  жду работу: pid=%u/%u (очередь %s)", c->proc->pid, c->tid, c->proc->todo.head ? "есть" : "пуста");
        c->waiting = true;
        kick(c->proc);
        break;
    case SB_UNWAIT: c->waiting = false; break;
    case SB_BYE: conn_mark_closing(c); break;
    case SB_ASYNC_DONE: h_async_done(c); break;
    case SB_NODE_FREE: h_node_free(c, b, blen); break;
    default:
        st_unknown++;
        if (st_unknown <= 20 || st_unknown % 1000 == 0) err("неизвестный тип сообщения %u", hdr->type);
        break;
    }
}


// ------------------------------------------------------------------------------------------------ self-check

#ifdef BINDERD_HOST_TEST
// Test builds recompute every count from scratch after each message and abort on the first mismatch.
#define INV(c) do { if (!(c)) { err("ИНВАРИАНТ нарушен: %s (строка %d)", #c, __LINE__); abort(); } } while (0)

static void check_node(node_t *n)
{
    int nr = 0, strong = 0;
    for (ref_t *r = n->refs; r; r = r->nnext) {
        INV(r->node == n);
        nr++;
        if (ref_strong(r) > 0) strong++;
    }
    INV(nr == n->nrefs);
    INV(strong == n->internal_strong);
    int ctx = n->is_ctx_mgr ? 1 : 0;
    INV(n->local_strong == n->home_strong + n->home_q_strong + n->txn_hold + (n->pending_strong ? 1 : 0) + ctx);
    INV(n->local_weak == n->home_weak + n->home_q_weak + (n->pending_weak ? 1 : 0) + ctx);
    int th = 0;
    for (work_t *w = n->async_todo.head; w; w = w->next) {
        INV(w->q == &n->async_todo && w->oneway && w->node == n && w->tgt_hold);
        th++;
    }
    if (n->async_pending) INV(n->async_pending->q == &n->owner->todo && n->async_pending->node == n);
    if (n->async_todo.head && !g_async_off) INV(n->async_pending || n->async_holder);
    for (txn_t *t = g_txns; t; t = t->gnext) if (t->to_node == n) th++;
    for (conn_t *c = g_conns; c; c = c->gnext) {
        if (c->async_node == n) th++;
        for (work_t *w = c->todo.head; w; w = w->next) if (w->tgt_hold && w->node == n) th++;
    }
    for (proc_t *p = g_procs; p; p = p->gnext)
        for (work_t *w = p->todo.head; w; w = w->next) if (w->tgt_hold && w->node == n) th++;
    INV(th == n->txn_hold);
    INV(n->work_queued == (n->work_item != NULL));
    if (n->work_item) INV(n->work_item->q && n->work_item->type == W_NODE && n->work_item->node == n);
    INV(!n->dead || (n->nrefs == 0 && !n->refs && !n->hashed && !n->work_queued));
    INV(n->home_strong >= 0 && n->home_weak >= 0 && n->home_q_strong >= 0 && n->home_q_weak >= 0);
    if (n->hashed) INV(node_find(n->owner, n->ptr) == n);
}

static void check_invariants(void)
{
    int nn = 0, nref = 0, gqf = 0;
    size_t gqb = 0;
    for (proc_t *p = g_procs; p; p = p->gnext) {
        int k = 0;
        for (node_t *n = p->nodes; n; n = n->pnext) { INV(n->owner == p); check_node(n); k++; }
        INV(k == p->nnodes);
        nn += k;
        k = 0;
        for (ref_t *r = p->refs; r; r = r->pnext) {
            INV(r->proc == p);
            INV(r->u_strong >= 0 && r->u_weak >= 0 && r->b_strong >= 0 && r->b_weak >= 0 && r->q_strong >= 0 &&
                r->q_weak >= 0);
            INV(r->node || !r->hn_hashed);
            if (r->death_work) INV(r->death_work->death_ref == r && r->death_work->q);
            if (r->node) INV(!r->node->dead && ref_find_node(p, r->node) == r);
            k++;
        }
        INV(k == p->nrefs);
        nref += k;
        k = 0;
        for (conn_t *c = p->conns; c; c = c->pnext) {
            INV(c->proc == p);
            INV(c->outstanding >= 0);
            if (c->async_node) INV(c->async_node->owner == p);
            for (txn_t *t = c->stack; t; t = t->next) INV(t->to_proc == p);
            k++;
        }
        INV(k == p->nconns);
        INV(p->loopers >= 0);
        k = 0;
        for (work_t *w = p->todo.head; w; w = w->next) { INV(w->q == &p->todo); k++; }
        INV(k == p->todo.n);
        k = 0;
        for (node_t *n = p->nodes; n; n = n->pnext) k += n->async_todo.n;
        INV(k == p->async_blocked);
        // Queued-work budget: every charged item sits in one of this process's queues.
        size_t qb = 0;
        int qf = 0;
        for (work_t *w = p->todo.head; w; w = w->next) if (w->acct) { INV(w->acct == p); qb += w->acct_bytes; qf += w->acct_fds; }
        for (node_t *n = p->nodes; n; n = n->pnext)
            for (work_t *w = n->async_todo.head; w; w = w->next) { INV(w->acct == p); qb += w->acct_bytes; qf += w->acct_fds; }
        for (conn_t *c = p->conns; c; c = c->pnext)
            for (work_t *w = c->todo.head; w; w = w->next) if (w->acct) { INV(w->acct == p); qb += w->acct_bytes; qf += w->acct_fds; }
        INV(qb == p->q_bytes && qf == p->q_fds);
        gqb += qb;
        gqf += qf;
    }
    INV(gqb == g_q_bytes && gqf == g_q_fds);
    INV(nn == g_nnodes);
    INV(nref == g_nrefs_total);
    int nt = 0;
    for (txn_t *t = g_txns; t; t = t->gnext) {
        nt++;
        int kids = 0;
        for (txn_t *o = g_txns; o; o = o->gnext) if (o->from_parent == t) kids++;
        INV(kids == t->nchildren);
    }
    INV(nt == g_ntxns);
    if (g_ctx_mgr) INV(g_ctx_mgr->is_ctx_mgr && !g_ctx_mgr->dead);
}
#else
static void check_invariants(void) {}
#endif

// ------------------------------------------------------------------------------------------------ conns

static conn_t *conn_new(int fd)
{
    conn_t *c = xcalloc(1, sizeof *c);
    c->fd = fd;
    c->gprev = g_conns_tail;
    if (g_conns_tail) g_conns_tail->gnext = c; else g_conns = c;
    g_conns_tail = c;
    g_nconns++;
    return c;
}

static void proc_gone(proc_t *p);

// Closes a conn for real (it was marked closing): answers callers it was serving, releases its slot, and
// takes the process down with it when it was the last conn.
static void conn_close_now(conn_t *c)
{
    proc_t *p = c->proc;
    lg("соединение закрыто: pid=%u tid=%u", p ? p->pid : 0, c->tid);
    if (c->fd >= 0) close(c->fd);
    c->fd = -1;
    close_fds(c->fifo, c->nfifo);
    c->nfifo = 0;
    for (int i = 0; i < c->nofds; i++) { close_fds(c->ofds[i].fds, c->ofds[i].n); free(c->ofds[i].fds); }
    c->nofds = 0;
    // Private queue: nested calls that never reached this thread.
    while (c->todo.head) work_drop(c->todo.head);
    // Calls this thread was serving.
    while (c->stack) {
        txn_t *t = c->stack;
        c->stack = t->next;
        t->next = NULL;
        if (t->from) dead_reply_to(t->from);
        txn_free(t);
    }
    for (txn_t *t = g_txns; t; t = t->gnext) if (t->from == c) t->from = NULL;
    slot_release(c);
    if (p && c->looper && p->loopers > 0) p->loopers--;
    if (p) {
        if (c->pprev) c->pprev->pnext = c->pnext; else p->conns = c->pnext;
        if (c->pnext) c->pnext->pprev = c->pprev; else p->conns_tail = c->pprev;
        p->nconns--;
    }
    if (c->gprev) c->gprev->gnext = c->gnext; else g_conns = c->gnext;
    if (c->gnext) c->gnext->gprev = c->gprev; else g_conns_tail = c->gprev;
    g_nconns--;
    free(c->rx);
    free(c->fifo);
    free(c->out);
    free(c->ofds);
    free(c);
    if (p) {
        if (p->nconns > 0) kick(p);
        else proc_gone(p);
    }
}

static void proc_gone(proc_t *p)
{
    lg("процесс pid=%u ушёл", p->pid);
    p->dying = true;
    // Undelivered work: undo its pins, fail the two-way calls in it.
    while (p->todo.head) {
        work_t *w = p->todo.head;
        if (w->type == W_NODE) {
            wq_remove(w);
            w->node->work_queued = false;
            w->node->work_item = NULL;
            work_free(w);
            continue;
        }
        work_drop(w);
    }
    // One-ways still waiting behind their nodes.
    for (node_t *n = p->nodes; n; n = n->pnext)
        while (n->async_todo.head) {
            p->async_blocked--;
            work_drop(n->async_todo.head);
        }
    // Calls into it. Freeing a txn only rewrites other txns' from_parent, so the next pointer stays valid.
    for (txn_t *t = g_txns, *nx; t; t = nx) {
        nx = t->gnext;
        if (t->to_proc != p) continue;
        if (t->from) dead_reply_to(t->from);
        txn_free(t);
    }
    // References this process held: release them on their owners.
    while (p->refs) {
        ref_t *r = p->refs;
        node_t *n = r->node;
        ref_free(r);    // detaching drops its share of the node's counts
        if (n) node_changed(n);
    }
    // Its own nodes: death notifications to the holders.
    for (node_t *n = p->nodes; n; n = n->pnext) if (!n->dead) node_retire(n);
    while (p->nodes) {
        node_t *n = p->nodes;
        p->nodes = n->pnext;   // nothing points at these any more: the process's work and conns are gone
        if (g_ctx_mgr == n) g_ctx_mgr = NULL;
        node_unhash(n);
        g_nnodes--;
        free(n);
    }
    stats_forget(p->pid);
    if (p->gprev) p->gprev->gnext = p->gnext; else g_procs = p->gnext;
    if (p->gnext) p->gnext->gprev = p->gprev;
    g_nprocs--;
    free(p);
}

static void reap(void)
{
    for (;;) {
        conn_t *c = g_conns;
        while (c && !c->closing) c = c->gnext;
        if (!c) return;
        conn_close_now(c);
        check_invariants();
    }
}

// Reads what is there and handles every complete message.
static void conn_read(conn_t *c)
{
    for (;;) {
        if (c->closing) return;
        if (c->rxcap - c->rxlen < RX_STEP) {
            size_t cap = c->rxcap ? c->rxcap * 2 : RX_STEP;
            while (cap - c->rxlen < RX_STEP) cap *= 2;
            if (cap > SB_MAXMSG + 2 * RX_STEP) cap = SB_MAXMSG + 2 * RX_STEP;
            if (cap - c->rxlen == 0) {
                err("★ посылка %zu байт больше предела %d — рвём связь", c->rxlen, (int)SB_MAXMSG);
                conn_mark_closing(c);
                return;
            }
            uint8_t *nb = realloc(c->rx, cap);
            if (!nb) {
                err("нет памяти под буфер приёма (%zu байт)", cap);
                conn_mark_closing(c);
                return;
            }
            c->rx = nb;
            c->rxcap = cap;
        }
        union { char b[CMSG_SPACE(SB_MAXFDS * sizeof(int))]; struct cmsghdr a; } cb;
        struct iovec iov = { c->rx + c->rxlen, c->rxcap - c->rxlen };
        struct msghdr mh = { 0 };
        mh.msg_iov = &iov; mh.msg_iovlen = 1;
        mh.msg_control = cb.b; mh.msg_controllen = sizeof cb.b;
        ssize_t k = recvmsg(c->fd, &mh, MSG_CMSG_CLOEXEC | MSG_DONTWAIT);
        if (k < 0) {
            if (errno == EINTR) continue;
            if (errno == EAGAIN || errno == EWOULDBLOCK) {
                // Idle: give back a buffer that one large parcel made large.
                if (c->rxlen == 0 && c->rxcap > BUF_KEEP) {
                    free(c->rx);
                    c->rx = NULL;
                    c->rxcap = 0;
                }
                return;
            }
            conn_mark_closing(c);
            return;
        }
        for (struct cmsghdr *cm = CMSG_FIRSTHDR(&mh); cm; cm = CMSG_NXTHDR(&mh, cm)) {
            if (cm->cmsg_level != SOL_SOCKET || cm->cmsg_type != SCM_RIGHTS) continue;
            int n = (int)((cm->cmsg_len - CMSG_LEN(0)) / sizeof(int));
            if (c->nfifo + n > c->capfifo) {
                c->capfifo = (c->nfifo + n) * 2;
                c->fifo = xrealloc(c->fifo, (size_t)c->capfifo * sizeof(int));
            }
            memcpy(c->fifo + c->nfifo, CMSG_DATA(cm), (size_t)n * sizeof(int));
            c->nfifo += n;
        }
        if (mh.msg_flags & MSG_CTRUNC) err("описатели обрезаны (MSG_CTRUNC) у pid=%u/%u", c->proc ? c->proc->pid : 0, c->tid);
        if (k == 0) { conn_mark_closing(c); return; }
        c->rxlen += (size_t)k;

        size_t off = 0;
        while (c->rxlen - off >= SB_HDR) {
            struct sb_hdr_s h;
            const uint8_t *hp = c->rx + off;
            h.len = rd32(hp);
            memcpy(&h.type, hp + 4, 2);
            memcpy(&h.nfds, hp + 6, 2);
            h.tid = rd32(hp + 8);
            h.flags = rd32(hp + 12);
            if ((h.flags >> 16) != (SB_F_MAGIC >> 16) || h.len < SB_HDR || h.len > SB_MAXMSG) {
                err("★ РАССИНХРОН от pid=%u/%u: len=%u тип=%u флаги=%#x — рвём связь", c->proc ? c->proc->pid : 0,
                    c->tid, h.len, h.type, h.flags);
                conn_mark_closing(c);
                return;
            }
            if (c->rxlen - off < h.len) break;
            dispatch(c, &h, c->rx + off + SB_HDR, h.len - SB_HDR);
            check_invariants();
            off += h.len;
            if (c->closing) return;
        }
        if (off) {
            memmove(c->rx, c->rx + off, c->rxlen - off);
            c->rxlen -= off;
        }
    }
}

// ------------------------------------------------------------------------------------------------ report

static void pool_report(const char *reason)
{
    int nrefs = 0, dead = 0, zero = 0;
    for (proc_t *p = g_procs; p; p = p->gnext)
        for (ref_t *r = p->refs; r; r = r->pnext) {
            nrefs++;
            if (!r->node) dead++;
            if (!r->u_strong && !r->u_weak && !r->b_strong && !r->b_weak && !r->q_strong && !r->q_weak) zero++;
        }
    err("=== ОТЧЁТ О ПУЛАХ (%s) ===", reason);
    err("  соединений %d/%d, процессов %d/%d, узлов %d/%d, ссылок %d/%d, транзакций %d/%d", g_nconns, LIM_CONN,
        g_nprocs, LIM_PROC, g_nnodes, LIM_NODE, nrefs, LIM_REF, g_ntxns, LIM_TXN);
    err("  из ссылок: на умерший узел %d, с нулевыми счётчиками %d", dead, zero);
    err("  ★ неисправности с начала работы: работа возвращена в очередь %u, адресат мёртв %u, битых смещений %u, "
        "handle в пустоту %u, вложенных вызовов %u, ответов голым объектом %u, залежавшейся работы %u",
        st_requeue, st_deadtgt, st_badoff, st_nohandle, st_reentrant, st_bareobj, st_stall);
    time_t now = time(NULL);
    for (proc_t *p = g_procs; p; p = p->gnext) {
        int nconn = 0, waiting = 0, inpool = 0, outst = 0, locked = 0;
        bool old = false;
        for (conn_t *c = p->conns; c; c = c->pnext) {
            nconn++;
            if (c->waiting) waiting++;
            if (c->looper) inpool++;
            outst += c->outstanding;
        }
        if (p->async_blocked > 0)
            for (node_t *n = p->nodes; n; n = n->pnext) {
                if (!n->async_todo.n) continue;
                locked += n->async_todo.n;
                if (n->async_holder && now - n->async_since >= ASYNC_STALL_S) old = true;
            }
        if (p->todo.n > 0 || outst > 0)
            err("  pid=%-6u очередь %-3d соединений %-3d (ждут %d, в пуле %d), своих вызовов без ответа %d", p->pid,
                p->todo.n, nconn, waiting, inpool, outst);
        if (locked > 0 && !g_async_off)
            err("      заперто односторонних (узел занят): %d%s", locked, old ? "  ⚠ дольше 5 с — ПОДОЗРИТЕЛЬНО" : "");
    }
    for (proc_t *p = g_procs; p; p = p->gnext) {
        int nr = 0, nd = 0, sum = 0;
        for (ref_t *r = p->refs; r; r = r->pnext) {
            nr++;
            if (!r->node) nd++;
            sum += ref_strong(r);
        }
        if (nr > 0 || p->nnodes > 0)
            err("  pid=%-6u ссылок %-6d (на мёртвые %-6d, сумма strong %-7d) своих узлов %d, выдано handle %u", p->pid,
                nr, nd, sum, p->nnodes, p->next_handle);
    }
    int k = 0;
    for (txn_t *t = g_txns; t && k < 24; t = t->gnext, k++)
        err("  txn: от pid=%u/%u -> pid=%u код=%u флаги=0x%x%s", t->from ? t->from->proc->pid : 0,
            t->from ? t->from->tid : 0, t->to_proc ? t->to_proc->pid : 0, t->code, t->flags,
            t->from ? "" : " (отправитель уже отвалился)");
    k = 0;
    for (conn_t *c = g_conns; c && k < 24; c = c->gnext) {
        if (!c->proc || !(c->waiting || c->outstanding)) continue;
        k++;
        err("  поток pid=%u/%u: ждёт работу=%d, своих вызовов без ответа=%d, стек=%s", c->proc->pid, c->tid,
            c->waiting, c->outstanding, c->stack ? "есть" : "пуст");
    }
    bool hdr = false;
    for (int i = 0; i < 4096; i++) {
        struct stat_e *s = &g_stats[i];
        if (!s->accepted && !s->delivered) continue;
        if (!hdr) {
            err("  --- транзакции: принято демоном / выдано гостю (ОДНОСТ — из них односторонних) ---");
            hdr = true;
        }
        err("  pid=%-6u код=%-6u принято %-6u выдано %-6u одност %-6u%s", s->pid, s->code, s->accepted, s->delivered,
            s->oneway, s->accepted > s->delivered ? "   ⚠ НЕ ВЫДАНО" : "");
    }
    if (g_stats_full) err("  ⚠ переписи не хватило места %u раз — счёт занижен", g_stats_full);
    err("  ★ узлы: NODE_FREE принято %u, без пары %u; RELEASE %u, DECREFS %u, недобор счётчиков %u", st_nf_ok,
        st_nf_unmatched, st_release_sent, st_decrefs_sent, st_ref_underflow);
    if (st_qfull || g_q_bytes)
        err("  ★ очереди: в них %zu байт и %d описателей, отказов по переполнению %u", g_q_bytes, g_q_fds, st_qfull);
    err("=== конец отчёта ===");
}

// ------------------------------------------------------------------------------------------------ watchdogs

#define STALE_LINES 10      // "РАБОТА ЛЕЖИТ" lines per process per pass, then one count
#define HUNG_LINES 10       // "ЗАВИСШАЯ ТРАНЗАКЦИЯ" lines per pass, then one count
#define HUNG_REPORT_S 30    // at most one pool_report for hung txns per this many seconds

// Runs once a second (main loop).
static void watchdogs(time_t now)
{
    static time_t last_hung_report;
    for (proc_t *p = g_procs; p; p = p->gnext) {
        // A one-way stuck behind a node whose holder never said "done": let the queue move (one node per pass).
        if (!g_async_off && p->async_blocked > 0) {
            for (node_t *n = p->nodes; n; n = n->pnext) {
                if (!n->async_todo.head) continue;
                conn_t *hc = n->async_holder;
                if (!live(hc) || now - n->async_since < ASYNC_STALL_S) continue;
                err("★★ УЗЕЛ ЗАПЕРТ %ld с (pid=%u, держит поток %u) — отпускаю силой; это значит, что шим не прислал "
                    "«разобрал»", (long)(now - n->async_since), p->pid, hc->tid);
                st_stall++;
                n->async_holder = NULL;
                if (hc->async_node == n) hc->async_stale = true;   // a late ASYNC_DONE still releases this slot
                node_async_next(n);
                break;
            }
        }
        bool oneway_queued = false;
        for (work_t *w = p->todo.head; w; w = w->next) if (w->oneway) { oneway_queued = true; break; }
        for (conn_t *c = p->conns; c; c = c->pnext) {
            if (!c->async_node || !live(c)) continue;
            long age = (long)(now - c->async_since);
            if (age >= ASYNC_EXPIRE_S) {
                err("★★ УЗЕЛ ЗАПЕРТ %ld с (pid=%u, держит поток %u) — отпускаю силой; это значит, что шим не прислал "
                    "«разобрал»", age, p->pid, c->tid);
                slot_release(c);
                kick(p);
            } else if (age >= ASYNC_STALL_S && !c->async_stale && oneway_queued) {
                // The holder blocks no node but cannot take the next one-way: treat its slot as forgotten.
                lg("  слот односторонней у pid=%u/%u старше %ld с — считаю забытым", p->pid, c->tid, age);
                c->async_stale = true;
                kick(p);
            }
        }
        int qn = p->todo.n, said = 0, unsaid = 0;
        for (work_t *w = p->todo.head; w; w = w->next) {
            if (w->stale_reported || now - w->queued < WORK_STALE_S) continue;
            w->stale_reported = true;
            st_stall++;
            if (said >= STALE_LINES) { unsaid++; continue; }
            said++;
            err("★★ РАБОТА ЛЕЖИТ %ld с НЕДОСТАВЛЕННОЙ: pid=%u тип=%u (в очереди %d); потоков в пуле %d, просили ещё %s",
                (long)(now - w->queued), p->pid, w->type == W_NODE ? SB_R_REF : w->type, qn, p->loopers,
                p->spawn_pending ? "да" : "нет");
        }
        if (unsaid) err("★★ и ещё %d недоставленной работы у pid=%u лежит дольше %d с", unsaid, p->pid, WORK_STALE_S);
        // Work no thread took for a second: try again. This also repeats the pump wake in case the guest lost
        // one (no_thread skips it while the pump has not read the previous one).
        if (p->todo.head && now - p->todo.head->queued >= 1) kick(p);
    }
    int hung = 0, unsaid = 0;
    for (txn_t *t = g_txns; t; t = t->gnext) {
        if (t->hung_reported || now - t->created < TXN_HUNG_S) continue;
        t->hung_reported = true;
        if (hung >= HUNG_LINES) { unsaid++; continue; }
        hung++;
        err("★★ ЗАВИСШАЯ ТРАНЗАКЦИЯ %ld с: от pid=%u/%u -> pid=%u код=%u флаги=0x%x%s", (long)(now - t->created),
            t->from ? t->from->proc->pid : 0, t->from ? t->from->tid : 0, t->to_proc ? t->to_proc->pid : 0, t->code,
            t->flags, t->from ? "" : " (отправитель уже отвалился)");
        if (t->to_proc) {
            int n = 0, w = 0, l = 0;
            for (conn_t *c = t->to_proc->conns; c; c = c->pnext) { n++; w += c->waiting; l += c->looper; }
            err("   у адресата pid=%u: соединений %d (ждут работу %d, в пуле %d), отложенной работы %s", t->to_proc->pid,
                n, w, l, t->to_proc->todo.head ? "ЕСТЬ" : "нет");
        }
    }
    if (unsaid) err("★★ и ещё %d зависших транзакций", unsaid);
    if (hung && (last_hung_report == 0 || now - last_hung_report >= HUNG_REPORT_S)) {
        last_hung_report = now;
        pool_report("зависшая транзакция");
    }
}

static bool timers_pending(void)
{
    if (g_txns) return true;
    for (proc_t *p = g_procs; p; p = p->gnext) {
        if (p->todo.head || p->async_blocked) return true;
        for (conn_t *c = p->conns; c; c = c->pnext) if (c->async_node || c->todo.head) return true;
    }
    return false;
}

// ------------------------------------------------------------------------------------------------ signals

static void on_usr1(int sig) { (void)sig; g_want_report = 1; }
static void on_term(int sig) { (void)sig; g_want_exit = 1; }

// Formatting for the crash line without stdio (not async-signal-safe; SIGABRT may come from inside malloc).
static char *fmt_s(char *p, const char *s)
{
    while (*s) *p++ = *s++;
    return p;
}

static char *fmt_u(char *p, unsigned long v, unsigned base)
{
    char t[24];
    int n = 0;
    do { t[n++] = "0123456789abcdef"[v % base]; v /= base; } while (v);
    while (n) *p++ = t[--n];
    return p;
}

static void on_fatal(int sig, siginfo_t *si, void *ucv)
{
    unsigned long pc = 0;
    ucontext_t *uc = ucv;
#if defined(__aarch64__)
    if (uc) pc = (unsigned long)uc->uc_mcontext.pc;
#elif defined(__x86_64__)
    if (uc) pc = (unsigned long)uc->uc_mcontext.gregs[REG_RIP];
#else
    (void)uc;
#endif
    unsigned long off = (pc && g_load_base) ? pc - g_load_base : 0;
    // "\nbinderd: ★★ ПАДЕНИЕ сигнал %d код %d, обращение к %p, PC=0x%lx (база 0x%lx, смещение 0x%lx)\n"
    char buf[512], *q = buf;
    int code = si ? si->si_code : 0;
    q = fmt_s(q, "\nbinderd: ★★ ПАДЕНИЕ сигнал ");
    q = fmt_u(q, (unsigned long)sig, 10);
    q = fmt_s(q, " код ");
    if (code < 0) { *q++ = '-'; q = fmt_u(q, (unsigned long)-(long)code, 10); }
    else q = fmt_u(q, (unsigned long)code, 10);
    q = fmt_s(q, ", обращение к 0x");
    q = fmt_u(q, (unsigned long)(uintptr_t)(si ? si->si_addr : NULL), 16);
    q = fmt_s(q, ", PC=0x");
    q = fmt_u(q, pc, 16);
    q = fmt_s(q, " (база 0x");
    q = fmt_u(q, g_load_base, 16);
    q = fmt_s(q, ", смещение 0x");
    q = fmt_u(q, off, 16);
    q = fmt_s(q, ")\n");
    ssize_t w = write(1, buf, (size_t)(q - buf));
    (void)w;
    _exit(128 + sig);
}

// ------------------------------------------------------------------------------------------------ main

int main(int argc, char **argv)
{
    g_async_off = env_flag("BINDERD_ASYNC_OFF");
    g_legacy = env_flag("BINDERD_LEGACY_REFS");
    const char *sock = NULL, *logf = NULL;
    for (int i = 1; i < argc; i++) {
        if (!strcmp(argv[i], "-s") && i + 1 < argc) sock = argv[++i];
        else if (!strcmp(argv[i], "-v")) g_verbose = true;
        else if (!strcmp(argv[i], "-l") && i + 1 < argc) logf = argv[++i];
    }
    if (!sock) {
        fwrite("binderd -s <сокет> [-v] [-l лог]\n", 1, strlen("binderd -s <сокет> [-v] [-l лог]\n"), stderr);
        return 2;
    }
    if (logf) {
        int fd = open(logf, O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0600);
        if (fd >= 0) {
            dup2(fd, 1);
            dup2(fd, 2);
            if (fd > 2) close(fd);
        }
        lg("=== binderd запущен, журнал продолжается ===");
    }

    signal(SIGPIPE, SIG_IGN);
    struct sigaction sa;
    memset(&sa, 0, sizeof sa);
    sa.sa_handler = on_usr1;         // no SA_RESTART: poll must return EINTR
    sigemptyset(&sa.sa_mask);
    sigaction(SIGUSR1, &sa, NULL);
#ifdef BINDERD_HOST_TEST
    sa.sa_handler = on_term;         // test builds exit cleanly so the leak checker can run
    sigaction(SIGTERM, &sa, NULL);
#else
    (void)on_term;
#endif
    sigset_t ss;
    sigemptyset(&ss);
    sigaddset(&ss, SIGUSR1);
    sigprocmask(SIG_UNBLOCK, &ss, NULL);
    memset(&sa, 0, sizeof sa);
    sa.sa_sigaction = on_fatal;
    sa.sa_flags = SA_SIGINFO | SA_RESETHAND;
    sigemptyset(&sa.sa_mask);
#ifndef BINDERD_NO_FATAL_HANDLER
    sigaction(SIGSEGV, &sa, NULL);
    sigaction(SIGBUS, &sa, NULL);
    sigaction(SIGABRT, &sa, NULL);
    sigaction(SIGILL, &sa, NULL);
#endif
    Dl_info di;
    if (dladdr((void *)on_fatal, &di) && di.dli_fbase) g_load_base = (unsigned long)di.dli_fbase;

    struct rlimit rl;
    if (getrlimit(RLIMIT_NOFILE, &rl) == 0) {
        if (rl.rlim_cur < rl.rlim_max) {
            rl.rlim_cur = rl.rlim_max;
            if (setrlimit(RLIMIT_NOFILE, &rl) != 0) getrlimit(RLIMIT_NOFILE, &rl);
        }
        // Half of the descriptors may sit in queued work; the rest is for conns and descriptors in flight.
        rlim_t half = rl.rlim_cur == RLIM_INFINITY ? (rlim_t)1 << 20 : rl.rlim_cur / 2;
        if (half > (rlim_t)1 << 20) half = (rlim_t)1 << 20;
        g_fd_budget = half < 16 ? 16 : (int)half;
    }
    // One spare descriptor: with none left, accept() would fail and leave the listener readable for ever.
    int spare = open("/dev/null", O_RDONLY | O_CLOEXEC);

    unlink(sock);
    int ls = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (ls < 0) { perror("socket"); return 1; }
    struct sockaddr_un sun;
    memset(&sun, 0, sizeof sun);
    sun.sun_family = AF_UNIX;
    snprintf(sun.sun_path, sizeof sun.sun_path, "%s", sock);
    if (bind(ls, (struct sockaddr *)&sun, sizeof sun) < 0) { perror("bind"); return 1; }
    if (listen(ls, 64) < 0) { perror("listen"); return 1; }
    chmod(sock, 0666);
    fcntl(ls, F_SETFL, fcntl(ls, F_GETFL) | O_NONBLOCK);
    err("binderd слушает %s", sock);

    struct pollfd *pfd = NULL;
    conn_t **pc = NULL;
    int pcap = 0;
    time_t last_wd = 0, listen_off = 0;
    while (!g_want_exit) {
        if (g_nconns + 1 > pcap) {
            pcap = (g_nconns + 1) * 2;
            pfd = xrealloc(pfd, (size_t)pcap * sizeof *pfd);
            pc = xrealloc(pc, (size_t)pcap * sizeof *pc);
        }
        int n = 0;
        if (listen_off && time(NULL) >= listen_off) {
            listen_off = 0;
            if (spare < 0) spare = open("/dev/null", O_RDONLY | O_CLOEXEC);
        }
        pfd[n].fd = listen_off ? -1 : ls; pfd[n].events = POLLIN; pfd[n].revents = 0; pc[n] = NULL; n++;
        for (conn_t *c = g_conns; c; c = c->gnext) {
            pfd[n].fd = c->fd;
            pfd[n].events = POLLIN | (c->outoff < c->outlen ? POLLOUT : 0);
            pfd[n].revents = 0;
            pc[n] = c;
            n++;
        }
        int r = poll(pfd, (nfds_t)n, timers_pending() ? 1000 : 5000);
        if (r < 0) {
            if (errno != EINTR) { perror("poll"); return 0; }
            if (g_want_report) { g_want_report = 0; pool_report("по требованию"); }
            continue;
        }
        if (g_want_report) { g_want_report = 0; pool_report("по требованию"); }
        // Once a second. Conns are freed only by reap() at the end of the loop: the snapshot in pc[] must stay
        // valid while it is walked (a watchdog kick can mark a conn closing).
        time_t now = time(NULL);
        if (now != last_wd) {
            last_wd = now;
            watchdogs(now);
        }
        if (pfd[0].revents & POLLIN) {
            for (;;) {
                int fd = accept4(ls, NULL, NULL, SOCK_NONBLOCK | SOCK_CLOEXEC);
                if (fd < 0) {
                    int e = errno;
                    if (e != EMFILE && e != ENFILE) break;
                    // Out of descriptors: turn the pending connection away instead of spinning on it.
                    ERR_RL("нет описателей", "★ нет свободных описателей (%s) — соединение отклонено", strerror(e));
                    if (spare >= 0) {
                        close(spare);
                        fd = accept4(ls, NULL, NULL, SOCK_CLOEXEC);
                        if (fd >= 0) close(fd);
                        spare = open("/dev/null", O_RDONLY | O_CLOEXEC);
                        if (fd >= 0) continue;
                    }
                    listen_off = time(NULL) + 1;   // no spare either: stop polling the listener for a moment
                    break;
                }
                if (g_nconns >= LIM_CONN) {
                    ERR_RL("кончились соединения", "★ кончились соединения (предел %d)", LIM_CONN);
                    close(fd);
                    continue;
                }
                conn_new(fd);
                if (g_nconns * 10 >= LIM_CONN * 9)
                    ERR_RL("предел близко", "★ соединений %d из %d — предел близко", g_nconns, LIM_CONN);
            }
        }
        // Conns are only freed by reap(), so the snapshot stays valid until then.
        for (int i = 1; i < n; i++) {
            conn_t *c = pc[i];
            if (c->closing) continue;
            if (pfd[i].revents & POLLOUT) conn_flush(c);
            if (pfd[i].revents & (POLLIN | POLLERR | POLLHUP)) conn_read(c);
        }
        reap();
    }
#ifdef BINDERD_HOST_TEST
    // Orderly teardown, so the leak checker sees every path that frees.
    for (conn_t *c = g_conns; c; c = c->gnext) conn_mark_closing(c);
    reap();
    free(pfd);
    free(pc);
    if (spare >= 0) close(spare);
    close(ls);
    unlink(sock);
#endif
    return 0;
}
