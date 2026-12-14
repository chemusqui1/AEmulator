// harness: drives a host build of binderd_kk over the real "sb" wire protocol, acting as several fake guest
// processes and threads the way the shim (guest_binder.c) does, and checks the exact messages that come back.
//
//   harness <binderd host binary> [legacy]
//   harness <binderd host binary> extra [legacy]          cases for review fixes (fresh daemon, ~10 s)
//   harness <binderd host binary> fuzz <seed> <steps> [legacy]
//
// "legacy" runs the daemon with BINDERD_LEGACY_REFS=1 and expects the original reference behaviour
// (announce once, never BR_RELEASE/BR_DECREFS). Exits 0 when every check passed.
//
// Like the shim, a worker thread sends one WAIT before it reads each message (also one already in its socket),
// never two at a time, and reads the HELLO and SET_CTX_MGR answers without one. expect() does that.
#define _GNU_SOURCE
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/resource.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#define MAGIC 0x4d390000u
#define F_MORE 1u
#define MAXFDS 253

enum {
    HELLO = 1, SET_CTX_MGR, SET_MAX_THREADS, TRANSACT, REPLY, REF, REF_DONE, LOOPER, DEATH, DEAD_DONE, WAIT, UNWAIT,
    BYE, ASYNC_DONE, NODE_FREE,
    SR_OK = 64, SR_ERROR, SR_TRANSACTION, SR_REPLY, SR_COMPLETE, SR_DEAD_REPLY, SR_FAILED_REPLY, SR_REF, SR_SPAWN,
    SR_DEAD_BINDER, SR_CLEAR_DEATH_DONE, SR_ACK,
};

#define T_BINDER 0x73622a85u
#define T_WEAK_BINDER 0x77622a85u
#define T_HANDLE 0x73682a85u
#define T_WEAK_HANDLE 0x77682a85u
#define T_FD 0x66642a85u

static pid_t g_dpid;
static char g_dir[256], g_sock[300], g_log[300];
static bool g_legacy;
static bool g_fuzz;         // the fuzzer tolerates conns the daemon dropped
static int g_checks;

#define CHECK(cond, ...) do { g_checks++; if (!(cond)) fail(__LINE__, #cond, __VA_ARGS__); } while (0)

__attribute__((noreturn, format(printf, 3, 4))) static void fail(int line, const char *cond, const char *fmt, ...)
{
    va_list ap;
    fprintf(stderr, "FAIL line %d: %s: ", line, cond);
    va_start(ap, fmt);
    vfprintf(stderr, fmt, ap);
    va_end(ap);
    fprintf(stderr, "\n--- daemon log tail (%s) ---\n", g_log);
    char cmd[400];
    snprintf(cmd, sizeof cmd, "tail -n 60 '%s' >&2", g_log);
    if (system(cmd)) {}
    if (g_dpid > 0) kill(g_dpid, SIGKILL);
    exit(1);
}

static uint32_t rd32(const uint8_t *p) { uint32_t v; memcpy(&v, p, 4); return v; }
static uint64_t rd64(const uint8_t *p) { uint64_t v; memcpy(&v, p, 8); return v; }
static void wr32(uint8_t *p, uint32_t v) { memcpy(p, &v, 4); }
static void wr64(uint8_t *p, uint64_t v) { memcpy(p, &v, 8); }

static const char *tname(int t)
{
    static const char *n[] = { "OK", "ERROR", "TRANSACTION", "REPLY", "COMPLETE", "DEAD_REPLY", "FAILED_REPLY", "REF",
                               "SPAWN", "DEAD_BINDER", "CLEAR_DEATH_DONE", "ACK" };
    return t >= 64 && t <= 75 ? n[t - 64] : "?";
}

// ------------------------------------------------------------------------------------------------ threads

typedef struct {
    int fd;
    uint32_t seq, pid, tid;
    char name[16];
    bool wake;      // pump conn: never WAITs
    int armed;      // a WAIT was sent and no message read for it yet (0 or 1, as in the shim)
} th_t;

typedef struct {
    uint16_t type, nfds;
    uint32_t seq, flags, blen;
    uint8_t *b;
    int fds[MAXFDS];
    int nfd;
} msg_t;

static void wr_all(int fd, const void *p, size_t n)
{
    const uint8_t *q = p;
    while (n) {
        ssize_t k = write(fd, q, n);
        if (k < 0 && errno == EINTR) continue;
        if (k <= 0) { if (g_fuzz) return; perror("write"); exit(1); }
        q += k;
        n -= (size_t)k;
    }
}

static void sendm(th_t *t, uint16_t type, const void *body, uint32_t len, const int *fds, int nfds)
{
    if (type == WAIT) {
        if (t->armed) return;   // the shim never has two WAITs out
        t->armed = 1;
    }
    if (type == UNWAIT) t->armed = 0;
    uint8_t h[16];
    wr32(h, 16 + len);
    memcpy(h + 4, &type, 2);
    uint16_t n16 = (uint16_t)nfds;
    memcpy(h + 6, &n16, 2);
    wr32(h + 8, t->tid);
    wr32(h + 12, MAGIC);
    if (nfds > 0) {
        union { char b[CMSG_SPACE(MAXFDS * sizeof(int))]; struct cmsghdr a; } cb;
        memset(&cb, 0, sizeof cb);
        struct iovec iov = { h, 16 };
        struct msghdr mh = { 0 };
        mh.msg_iov = &iov; mh.msg_iovlen = 1;
        mh.msg_control = cb.b; mh.msg_controllen = CMSG_SPACE(nfds * sizeof(int));
        struct cmsghdr *cm = CMSG_FIRSTHDR(&mh);
        cm->cmsg_level = SOL_SOCKET; cm->cmsg_type = SCM_RIGHTS; cm->cmsg_len = CMSG_LEN(nfds * sizeof(int));
        memcpy(CMSG_DATA(cm), fds, nfds * sizeof(int));
        ssize_t k = sendmsg(t->fd, &mh, MSG_NOSIGNAL);
        if (k != 16) { if (g_fuzz) return; perror("sendmsg"); exit(1); }
    } else {
        wr_all(t->fd, h, 16);
    }
    if (len) wr_all(t->fd, body, len);
}

static void msg_free(msg_t *m)
{
    for (int i = 0; i < m->nfd; i++) close(m->fds[i]);
    m->nfd = 0;
    free(m->b);
    m->b = NULL;
}

// Reads one message like the shim: header by recvmsg (with descriptors), body by read(). 1 = got, 0 = timeout.
static int recvm(th_t *t, msg_t *m, int ms)
{
    memset(m, 0, sizeof *m);
    struct pollfd p = { t->fd, POLLIN, 0 };
    if (poll(&p, 1, ms) <= 0) return 0;
    uint8_t h[16];
    union { char b[CMSG_SPACE(MAXFDS * sizeof(int))]; struct cmsghdr a; } cb;
    struct iovec iov = { h, 16 };
    struct msghdr mh = { 0 };
    mh.msg_iov = &iov; mh.msg_iovlen = 1;
    mh.msg_control = cb.b; mh.msg_controllen = sizeof cb.b;
    ssize_t k = recvmsg(t->fd, &mh, MSG_WAITALL | MSG_CMSG_CLOEXEC);
    CHECK(k == 16, "%s: header read %zd (EOF/short)", t->name, k);
    for (struct cmsghdr *cm = CMSG_FIRSTHDR(&mh); cm; cm = CMSG_NXTHDR(&mh, cm))
        if (cm->cmsg_level == SOL_SOCKET && cm->cmsg_type == SCM_RIGHTS) {
            int n = (int)((cm->cmsg_len - CMSG_LEN(0)) / sizeof(int));
            memcpy(m->fds + m->nfd, CMSG_DATA(cm), n * sizeof(int));
            m->nfd += n;
        }
    uint32_t len = rd32(h);
    memcpy(&m->type, h + 4, 2);
    memcpy(&m->nfds, h + 6, 2);
    m->seq = rd32(h + 8);
    m->flags = rd32(h + 12);
    CHECK((m->flags & 0xffff0000u) == MAGIC, "%s: bad magic %#x", t->name, m->flags);
    CHECK(len >= 16, "%s: len %u", t->name, len);
    CHECK(m->type != SR_COMPLETE, "%s: daemon sent SR_COMPLETE", t->name);
    CHECK(m->nfds == m->nfd, "%s: hdr nfds %u, got %d fds", t->name, m->nfds, m->nfd);
    m->blen = len - 16;
    m->b = malloc(m->blen ? m->blen : 1);
    size_t got = 0;
    while (got < m->blen) {
        struct pollfd q = { t->fd, POLLIN, 0 };
        CHECK(poll(&q, 1, 2000) == 1, "%s: body stalled", t->name);
        ssize_t r = read(t->fd, m->b + got, m->blen - got);
        CHECK(r > 0, "%s: body read %zd", t->name, r);
        got += (size_t)r;
    }
    CHECK(m->seq == t->seq + 1, "%s: seq %u, expected %u (type %s)", t->name, m->seq, t->seq + 1, tname(m->type));
    t->seq = m->seq;
    if (t->armed) t->armed--;
    return 1;
}

// Reads the next message the way the shim does: WAIT first unless one is out already.
static void expect(th_t *t, int type, msg_t *m)
{
    if (!t->wake) sendm(t, WAIT, NULL, 0, NULL, 0);
    int r = recvm(t, m, 3000);
    CHECK(r == 1, "%s: expected %s, got nothing", t->name, tname(type));
    CHECK(m->type == type, "%s: expected %s, got %s (%u)", t->name, tname(type), tname(m->type), m->type);
}

// An answer the shim reads without a WAIT (HELLO, SET_CTX_MGR).
static void expect_direct(th_t *t, int type, msg_t *m)
{
    int r = recvm(t, m, 3000);
    CHECK(r == 1, "%s: expected %s, got nothing", t->name, tname(type));
    CHECK(m->type == type, "%s: expected %s, got %s (%u)", t->name, tname(type), tname(m->type), m->type);
}

static void expect_drop(th_t *t, int type)
{
    msg_t m;
    expect(t, type, &m);
    CHECK(m.blen == 0 || type != SR_ACK, "%s: ACK with a body", t->name);
    msg_free(&m);
}

static void none(th_t *t, int ms)
{
    struct pollfd p = { t->fd, POLLIN, 0 };
    int r = poll(&p, 1, ms);
    if (r > 0) {
        msg_t m;
        recvm(t, &m, 0);
        CHECK(0, "%s: expected silence, got %s", t->name, tname(m.type));
    }
}

static void wait_for(th_t *t, int type, msg_t *m)
{
    sendm(t, WAIT, NULL, 0, NULL, 0);
    expect(t, type, m);
}

static th_t *th_open(const char *name, uint32_t pid, uint32_t tid, uint32_t first)
{
    th_t *t = calloc(1, sizeof *t);
    snprintf(t->name, sizeof t->name, "%s", name);
    t->pid = pid;
    t->tid = tid;
    t->fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    struct sockaddr_un sun = { 0 };
    sun.sun_family = AF_UNIX;
    snprintf(sun.sun_path, sizeof sun.sun_path, "%s", g_sock);
    CHECK(connect(t->fd, (struct sockaddr *)&sun, sizeof sun) == 0, "connect: %s", strerror(errno));
    uint8_t b[16];
    wr32(b, pid); wr32(b + 4, 1000 + pid); wr32(b + 8, 1000 + pid); wr32(b + 12, first);
    t->wake = first == 2;
    sendm(t, HELLO, b, 16, NULL, 0);
    // Worker threads require SR_OK with no body as the very first message, seq 1. The pump gets one too.
    msg_t m;
    expect_direct(t, SR_OK, &m);
    CHECK(m.seq == 1 && m.blen == 0, "%s: HELLO answer seq %u len %u", name, m.seq, m.blen);
    msg_free(&m);
    return t;
}

static void th_close(th_t *t)
{
    close(t->fd);
    free(t);
}

// Reads whatever is there (a WAIT for each message, as the shim would).
static void drain(th_t *t)
{
    msg_t m;
    for (;;) {
        struct pollfd p = { t->fd, POLLIN, 0 };
        if (poll(&p, 1, 150) <= 0) return;
        if (!t->wake) sendm(t, WAIT, NULL, 0, NULL, 0);
        if (!recvm(t, &m, 1000)) return;
        msg_free(&m);
    }
}

// ------------------------------------------------------------------------------------------------ parcels

typedef struct {
    uint8_t d[16384];
    uint32_t ds;
    uint64_t off[300];
    int n;
} parcel_t;

static void p_u32(parcel_t *p, uint32_t v) { wr32(p->d + p->ds, v); p->ds += 4; }

static void p_str16(parcel_t *p, const char *s)
{
    uint32_t n = (uint32_t)strlen(s);
    p_u32(p, n);
    for (uint32_t i = 0; i <= n; i++) { uint16_t c = (uint8_t)s[i]; memcpy(p->d + p->ds + i * 2, &c, 2); }
    p->ds += ((n + 1) * 2 + 3) & ~3u;
}

static void p_obj(parcel_t *p, uint32_t type, uint32_t flags, uint32_t binder, uint32_t cookie)
{
    p->off[p->n++] = p->ds;
    p_u32(p, type); p_u32(p, flags); p_u32(p, binder); p_u32(p, cookie);
}

static void send_txn(th_t *t, int type, uint32_t handle, uint32_t code, uint32_t flags, const parcel_t *p,
                     const int *fds, int nfds)
{
    uint32_t os = (uint32_t)(p ? p->n * 8 : 0), ds = p ? p->ds : 0;
    uint32_t len = 0x38 + ds + os;
    uint8_t *b = calloc(1, len);
    wr32(b, handle); wr32(b + 4, code); wr32(b + 8, flags);
    wr64(b + 0x28, ds); wr64(b + 0x30, os);
    if (p) {
        memcpy(b + 0x38, p->d, ds);
        for (int i = 0; i < p->n; i++) wr64(b + 0x38 + ds + i * 8, p->off[i]);
    }
    sendm(t, (uint16_t)type, b, len, fds, nfds);
    free(b);
}

// Fields of a received SR_TRANSACTION / SR_REPLY.
static uint32_t m_code(const msg_t *m) { return rd32(m->b + 4); }
static uint32_t m_flags(const msg_t *m) { return rd32(m->b + 8); }
static uint32_t m_spid(const msg_t *m) { return rd32(m->b + 12); }
static uint32_t m_seuid(const msg_t *m) { return rd32(m->b + 16); }
static uint64_t m_ptr(const msg_t *m) { return rd64(m->b + 0x18); }
static uint64_t m_cookie(const msg_t *m) { return rd64(m->b + 0x20); }
static uint64_t m_ds(const msg_t *m) { return rd64(m->b + 0x28); }
static uint64_t m_os(const msg_t *m) { return rd64(m->b + 0x30); }
static const uint8_t *m_obj(const msg_t *m, int i)
{
    uint64_t off = rd64(m->b + 0x38 + m_ds(m) + (uint64_t)i * 8);
    return m->b + 0x38 + off;
}

static void ref_op(th_t *t, uint32_t op, uint32_t handle)
{
    uint8_t b[8];
    wr32(b, op); wr32(b + 4, handle);
    sendm(t, REF, b, 8, NULL, 0);
}

static void ptr_cookie(th_t *t, int type, uint32_t op, uint64_t ptr, uint64_t cookie)
{
    uint8_t b[24] = { 0 };
    wr32(b, op); wr64(b + 8, ptr); wr64(b + 16, cookie);
    sendm(t, (uint16_t)type, b, 24, NULL, 0);
}

static void death(th_t *t, uint32_t op, uint32_t handle, uint64_t cookie)
{
    uint8_t b[16];
    wr32(b, op); wr32(b + 4, handle); wr64(b + 8, cookie);
    sendm(t, DEATH, b, 16, NULL, 0);
}

static void looper(th_t *t, uint32_t op)
{
    uint8_t b[4];
    wr32(b, op);
    sendm(t, LOOPER, b, 4, NULL, 0);
}

static void expect_ref(th_t *t, uint32_t op, uint64_t ptr, uint64_t cookie)
{
    msg_t m;
    expect(t, SR_REF, &m);
    CHECK(m.blen == 24, "%s: SR_REF body %u", t->name, m.blen);
    CHECK(rd32(m.b) == op && rd64(m.b + 8) == ptr && rd64(m.b + 16) == cookie,
          "%s: SR_REF op %u ptr %#llx cookie %#llx, expected op %u ptr %#llx", t->name, rd32(m.b),
          (unsigned long long)rd64(m.b + 8), (unsigned long long)rd64(m.b + 16), op, (unsigned long long)ptr);
    msg_free(&m);
}

static void expect_cookie(th_t *t, int type, uint64_t cookie)
{
    msg_t m;
    expect(t, type, &m);
    CHECK(m.blen == 8 && rd64(m.b) == cookie, "%s: %s cookie %#llx expected %#llx", t->name, tname(type),
          m.blen == 8 ? (unsigned long long)rd64(m.b) : 0ull, (unsigned long long)cookie);
    msg_free(&m);
}

// Round trip on one conn: a too-short TRANSACT is answered with a lone ACK, so once that is back the daemon has
// handled everything sent on this conn before. (A pending WAIT is spent on it.)
static void sync_th(th_t *t)
{
    uint8_t junk[8] = { 0 };
    sendm(t, TRANSACT, junk, sizeof junk, NULL, 0);
    expect_drop(t, SR_ACK);
}

// One of several threads receives a message; returns its index.
static int recv_any(th_t **ts, int n, msg_t *m, int ms)
{
    struct pollfd p[8];
    for (int i = 0; i < n; i++) { p[i].fd = ts[i]->fd; p[i].events = POLLIN; p[i].revents = 0; }
    if (poll(p, (nfds_t)n, ms) <= 0) return -1;
    for (int i = 0; i < n; i++)
        if (p[i].revents & POLLIN) { recvm(ts[i], m, 0); return i; }
    return -1;
}

static int daemon_fds(void)
{
    char path[64];
    snprintf(path, sizeof path, "/proc/%d/fd", (int)g_dpid);
    DIR *d = opendir(path);
    if (!d) return -1;
    int n = 0;
    struct dirent *e;
    while ((e = readdir(d))) if (e->d_name[0] != '.') n++;
    closedir(d);
    return n;
}

static char *slurp(const char *path)
{
    FILE *f = fopen(path, "r");
    if (!f) return strdup("");
    fseek(f, 0, SEEK_END);
    long n = ftell(f);
    fseek(f, 0, SEEK_SET);
    char *s = malloc((size_t)n + 1);
    size_t r = fread(s, 1, (size_t)n, f);
    s[r] = 0;
    fclose(f);
    return s;
}

static void msleep(int ms) { struct timespec ts = { ms / 1000, (ms % 1000) * 1000000L }; nanosleep(&ts, NULL); }


// ------------------------------------------------------------------------------------------------ fuzz

// Reads and discards whatever the daemon sent on this conn (closing any descriptors).
static void fz_drain(int fd)
{
    for (;;) {
        static uint8_t buf[1 << 16];
        union { char b[CMSG_SPACE(MAXFDS * sizeof(int))]; struct cmsghdr a; } cb;
        struct iovec iov = { buf, sizeof buf };
        struct msghdr mh = { 0 };
        mh.msg_iov = &iov; mh.msg_iovlen = 1;
        mh.msg_control = cb.b; mh.msg_controllen = sizeof cb.b;
        ssize_t k = recvmsg(fd, &mh, MSG_DONTWAIT | MSG_CMSG_CLOEXEC);
        for (struct cmsghdr *cm = k > 0 ? CMSG_FIRSTHDR(&mh) : NULL; cm; cm = CMSG_NXTHDR(&mh, cm))
            if (cm->cmsg_level == SOL_SOCKET && cm->cmsg_type == SCM_RIGHTS) {
                int n = (int)((cm->cmsg_len - CMSG_LEN(0)) / sizeof(int));
                for (int i = 0; i < n; i++) close(((int *)CMSG_DATA(cm))[i]);
            }
        if (k <= 0) return;
    }
}

static uint32_t fz_rand(void) { return (uint32_t)random(); }

// Random streams from NC threads of NP processes: valid-looking and broken messages, objects pointing at
// random handles/nodes, descriptors (also with a wrong count in the header, or on messages that take none),
// parcels up to 1 MiB, abrupt closes. The last conn never reads, so the daemon's output to it backs up. The
// daemon must survive all of it, sanitizer-clean.
static int fuzz(const char *bin, unsigned seed, int steps)
{
    enum { NC = 12, NP = 4 };
    srandom(seed);
    g_fuzz = true;
    th_t *c[NC] = { 0 };
    int nullfd = open("/dev/null", O_RDONLY | O_CLOEXEC);
    for (int step = 0; step < steps; step++) {
        int i = (int)(fz_rand() % NC);
        if (!c[i]) {
            uint32_t pid = 1000 + (uint32_t)(i % NP);
            uint32_t first = (i / NP) == 0 ? 1 : (i / NP) == 1 ? 2 : 0;
            c[i] = th_open("fz", pid, pid * 10 + (uint32_t)i, first);
            if (i == 0 && step == 0) {
                sendm(c[i], SET_CTX_MGR, NULL, 0, NULL, 0);
            }
            continue;
        }
        th_t *t = c[i];
        if (i != NC - 1) fz_drain(t->fd);
        uint32_t r = fz_rand() % 100;
        if (r == 99 && fz_rand() % 3 == 0) {    // descriptors with a header count that does not match
            int fds[3] = { nullfd, nullfd, nullfd };
            int nfd = 1 + (int)(fz_rand() % 3);
            uint16_t types[] = { TRANSACT, REPLY, WAIT, REF, DEATH };
            uint16_t ty = types[fz_rand() % 5];
            uint8_t b[0x40] = { 0 };
            uint32_t blen = ty == TRANSACT || ty == REPLY ? 0x38 : 16;
            uint8_t h[16];
            wr32(h, 16 + blen);
            memcpy(h + 4, &ty, 2);
            uint16_t claim = (uint16_t)(fz_rand() % 2 ? nfd + 1 + fz_rand() % 3 : fz_rand() % 300);
            memcpy(h + 6, &claim, 2);
            wr32(h + 8, t->tid);
            wr32(h + 12, MAGIC);
            union { char cb[CMSG_SPACE(3 * sizeof(int))]; struct cmsghdr a; } u;
            memset(&u, 0, sizeof u);
            struct iovec iov = { h, 16 };
            struct msghdr mh = { 0 };
            mh.msg_iov = &iov; mh.msg_iovlen = 1;
            mh.msg_control = u.cb; mh.msg_controllen = CMSG_SPACE(nfd * sizeof(int));
            struct cmsghdr *cm = CMSG_FIRSTHDR(&mh);
            cm->cmsg_level = SOL_SOCKET; cm->cmsg_type = SCM_RIGHTS; cm->cmsg_len = CMSG_LEN(nfd * sizeof(int));
            memcpy(CMSG_DATA(cm), fds, nfd * sizeof(int));
            if (sendmsg(t->fd, &mh, MSG_NOSIGNAL) == 16) wr_all(t->fd, b, blen);
            continue;
        }
        if (r == 98 && fz_rand() % 4 == 0) {    // a large parcel, one-way or two-way, to a random handle
            uint32_t ds = (64u << 10) + fz_rand() % (960u << 10);
            uint32_t len = 0x38 + ds;
            uint8_t *b = calloc(1, len);
            wr32(b, fz_rand() % 6); wr32(b + 4, fz_rand() % 8); wr32(b + 8, fz_rand() % 2);
            wr64(b + 0x28, ds);
            sendm(t, TRANSACT, b, len, NULL, 0);
            free(b);
            continue;
        }
        if (r < 3) { th_close(t); c[i] = NULL; continue; }
        if (r < 6) { sendm(t, BYE, NULL, 0, NULL, 0); th_close(t); c[i] = NULL; continue; }
        if (r < 40) {
            parcel_t p;
            memset(&p, 0, sizeof p);
            int nobj = (int)(fz_rand() % 4), nfd = 0;
            int fds[4];
            p_u32(&p, fz_rand());
            for (int k = 0; k < nobj; k++) {
                static const uint32_t types[] = { T_BINDER, T_WEAK_BINDER, T_HANDLE, T_WEAK_HANDLE, T_FD, 0x70742a85u };
                uint32_t ty = types[fz_rand() % 6];
                if (ty == T_FD && nfd < 4 && fz_rand() % 4) fds[nfd++] = nullfd;
                p_obj(&p, ty, 0x7f, (ty == T_BINDER || ty == T_WEAK_BINDER) ? 0x1000 * (fz_rand() % 6) : fz_rand() % 6,
                      (ty == T_BINDER || ty == T_WEAK_BINDER) ? fz_rand() % 3 : 0);
            }
            if (fz_rand() % 10 == 0 && p.n) p.off[fz_rand() % p.n] = fz_rand() % 64;
            int type = fz_rand() % 3 ? TRANSACT : REPLY;
            send_txn(t, type, fz_rand() % 6, fz_rand() % 8, fz_rand() % 2, &p, fds, nfd);
            continue;
        }
        if (r < 55) { ref_op(t, fz_rand() % 7, fz_rand() % 6); continue; }
        if (r < 60) { ptr_cookie(t, fz_rand() % 2 ? NODE_FREE : REF_DONE, fz_rand() % 2, 0x1000 * (fz_rand() % 6), fz_rand() % 3); continue; }
        if (r < 65) { death(t, fz_rand() % 2, fz_rand() % 6, fz_rand()); continue; }
        if (r < 80) { sendm(t, WAIT, NULL, 0, NULL, 0); continue; }
        if (r < 84) { sendm(t, UNWAIT, NULL, 0, NULL, 0); continue; }
        if (r < 89) { sendm(t, ASYNC_DONE, NULL, 0, NULL, 0); continue; }
        if (r < 93) { looper(t, fz_rand() % 3); continue; }
        if (r < 95) { uint8_t b[4]; wr32(b, fz_rand() % 4); sendm(t, SET_MAX_THREADS, b, 4, NULL, 0); continue; }
        if (r < 97) {   // short or junk bodies of random types
            uint8_t b[40];
            for (int k = 0; k < 40; k++) b[k] = (uint8_t)fz_rand();
            sendm(t, (uint16_t)(1 + fz_rand() % 15), b, fz_rand() % 40, NULL, 0);
            continue;
        }
        if (r < 98) {   // a desynced header: the daemon drops the conn
            uint8_t b[16];
            for (int k = 0; k < 16; k++) b[k] = (uint8_t)fz_rand();
            wr_all(t->fd, b, 16);
            th_close(t);
            c[i] = NULL;
            continue;
        }
        sendm(t, SET_CTX_MGR, NULL, 0, NULL, 0);
    }
    for (int i = 0; i < NC; i++) if (c[i]) th_close(c[i]);
    close(nullfd);
    (void)bin;
    return 0;
}

// ------------------------------------------------------------------------------------------------ extra

static pid_t spawn_daemon(const char *bin, const char *sock, const char *log, int nofile)
{
    pid_t pid = fork();
    if (pid == 0) {
        if (g_legacy) setenv("BINDERD_LEGACY_REFS", "1", 1); else unsetenv("BINDERD_LEGACY_REFS");
        unsetenv("BINDERD_ASYNC_OFF");
        if (nofile > 0) {
            struct rlimit rl = { (rlim_t)nofile, (rlim_t)nofile };
            setrlimit(RLIMIT_NOFILE, &rl);
        }
        execl(bin, bin, "-v", "-s", sock, "-l", log, (char *)NULL);
        _exit(127);
    }
    for (int i = 0; i < 300 && access(sock, F_OK) != 0; i++) msleep(10);
    CHECK(access(sock, F_OK) == 0, "socket %s did not appear", sock);
    msleep(50);
    return pid;
}

static void send_small(th_t *t, int type, uint32_t handle, uint32_t code, uint32_t flags)
{
    parcel_t p;
    memset(&p, 0, sizeof p);
    p_u32(&p, code);
    send_txn(t, type, handle, code, flags, &p, NULL, 0);
}

// A transaction with ds bytes of plain data.
static void send_big(th_t *t, uint32_t handle, uint32_t code, uint32_t flags, uint32_t ds)
{
    uint32_t len = 0x38 + ds;
    uint8_t *b = calloc(1, len);
    wr32(b, handle); wr32(b + 4, code); wr32(b + 8, flags);
    wr64(b + 0x28, ds); wr64(b + 0x30, 0);
    sendm(t, TRANSACT, b, len, NULL, 0);
    free(b);
}

// The call reaches t: a TRANSACTION with this code.
static void expect_call(th_t *t, uint32_t code, msg_t *m)
{
    expect(t, SR_TRANSACTION, m);
    CHECK(m_code(m) == code, "%s: call code %u, expected %u", t->name, m_code(m), code);
}

static unsigned long cpu_ticks(pid_t pid)
{
    char path[64];
    snprintf(path, sizeof path, "/proc/%d/stat", (int)pid);
    char *s = slurp(path);
    const char *q = strrchr(s, ')');
    unsigned long ut = 0, st = 0;
    // after ") ": state ppid pgrp session tty tpgid flags minflt cminflt majflt cmajflt utime stime
    if (q) sscanf(q + 2, "%*c %*d %*d %*d %*d %*d %*u %*u %*u %*u %*u %lu %lu", &ut, &st);
    free(s);
    return ut + st;
}

static void extra(const char *bin)
{
    msg_t m;
    parcel_t p;
    th_t *sm = th_open("sm", 100, 100, 1);
    th_t *smw = th_open("sm.wake", 100, 101, 2);
    th_t *smp = th_open("sm.pool", 100, 102, 0);
    sendm(sm, SET_CTX_MGR, NULL, 0, NULL, 0);
    expect_direct(sm, SR_OK, &m); msg_free(&m);
    looper(sm, 1);
    looper(smp, 1);
    th_t *c = th_open("c.main", 900, 900, 1);
    th_t *c2 = th_open("c.t2", 900, 901, 0);

    // --- E1. A watchdog kick hands work to a looper whose guest end closed in the same poll round. The send
    // fails, the conn is marked closing; it must not be freed before the loop has walked its snapshot.
    sendm(sm, WAIT, NULL, 0, NULL, 0);
    send_small(c, TRANSACT, 0, 7, 1);
    expect_drop(c, SR_ACK);
    expect_call(sm, 7, &m); msg_free(&m);          // sm keeps the one-way slot (no ASYNC_DONE)
    send_small(c, TRANSACT, 0, 8, 1);
    expect_drop(c, SR_ACK);
    sendm(smp, WAIT, NULL, 0, NULL, 0);
    none(smp, 200);                                 // 8 waits for the node
    kill(g_dpid, SIGSTOP);
    msleep(5800);                                   // the forced unlock is due when the daemon runs again
    th_close(smp);                                  // ... in the very round that sees this close
    kill(g_dpid, SIGCONT);
    msleep(400);
    int st = 0;
    CHECK(waitpid(g_dpid, &st, WNOHANG) == 0, "E1: daemon died (status %#x)", st);
    sync_th(sm);
    sendm(sm, ASYNC_DONE, NULL, 0, NULL, 0);        // late: releases the stale slot
    expect_call(sm, 8, &m); msg_free(&m);           // 8 went back to the queue when its send failed
    sendm(sm, ASYNC_DONE, NULL, 0, NULL, 0);
    printf("ok: E1 watchdog kick into a conn closed in the same round, no use after free\n");

    // --- E2. WAIT credits. Inside a one-way handler sm makes a one-way call and spends a WAIT on its ACK;
    // a queued two-way call must not ride on that WAIT (GT-I9300 finishReceiver deadlock pattern).
    sendm(sm, WAIT, NULL, 0, NULL, 0);
    send_small(c, TRANSACT, 0, 7, 1);
    expect_drop(c, SR_ACK);
    expect_call(sm, 7, &m); msg_free(&m);
    send_small(c2, TRANSACT, 0, 9, 0);
    expect_drop(c2, SR_ACK);
    send_small(sm, TRANSACT, 0, 5, 1);              // one-way to itself, from inside the handler
    expect_drop(sm, SR_ACK);
    none(sm, 300);
    sendm(sm, UNWAIT, NULL, 0, NULL, 0);
    sendm(sm, ASYNC_DONE, NULL, 0, NULL, 0);        // handler done, buffer freed
    expect_call(sm, 9, &m); msg_free(&m);
    send_small(sm, REPLY, 0, 0, 0);
    expect_drop(sm, SR_ACK);
    expect(c2, SR_REPLY, &m); msg_free(&m);
    expect_call(sm, 5, &m); msg_free(&m);
    sendm(sm, ASYNC_DONE, NULL, 0, NULL, 0);
    // A reply that is sent before the caller's WAIT spends that WAIT: the caller, a looper, gets no process work
    // with it. 900 needs a node first: c hands sm a binder in a one-way.
    memset(&p, 0, sizeof p);
    p_obj(&p, T_BINDER, 0x7f, 0x9000, 0x9001);
    sendm(sm, WAIT, NULL, 0, NULL, 0);
    send_txn(c, TRANSACT, 0, 11, 1, &p, NULL, 0);
    expect_ref(c, 0, 0x9000, 0x9001);
    expect_ref(c, 1, 0x9000, 0x9001);
    expect_drop(c, SR_ACK);
    ptr_cookie(c, REF_DONE, 0, 0x9000, 0x9001);
    ptr_cookie(c, REF_DONE, 1, 0x9000, 0x9001);
    expect_call(sm, 11, &m);
    uint32_t hc = rd32(m_obj(&m, 0) + 8);
    msg_free(&m);
    ref_op(sm, 0, hc);
    ref_op(sm, 1, hc);
    ref_op(sm, 4, hc);
    sendm(sm, ASYNC_DONE, NULL, 0, NULL, 0);
    looper(c2, 1);
    send_small(c2, TRANSACT, 0, 12, 0);
    expect_drop(c2, SR_ACK);
    expect_call(sm, 12, &m); msg_free(&m);
    send_small(sm, TRANSACT, hc, 13, 1);            // work for 900 while c2 is in its call
    expect_drop(sm, SR_ACK);
    send_small(sm, REPLY, 0, 0, 0);
    expect_drop(sm, SR_ACK);
    msleep(50);                                     // the reply is in c2's socket before its WAIT
    expect(c2, SR_REPLY, &m); msg_free(&m);
    none(c2, 300);                                  // 13 must not come with the WAIT spent on the reply
    expect_call(c2, 13, &m); msg_free(&m);          // the next WAIT is a real one
    sendm(c2, ASYNC_DONE, NULL, 0, NULL, 0);
    printf("ok: E2 WAIT credits: no work on WAITs spent on ACK or an early reply\n");

    // --- E3. unlinkToDeath while the DEAD_BINDER is still queued: the DEAD_BINDER is dropped, CLEAR_DONE alone
    // comes (to a looper: c is not one), and no DEAD_BINDER follows it.
    th_t *x = th_open("x.main", 600, 600, 1);
    memset(&p, 0, sizeof p);
    p_obj(&p, T_BINDER, 0x7f, 0x6000, 0x6001);
    sendm(sm, WAIT, NULL, 0, NULL, 0);
    send_txn(x, TRANSACT, 0, 14, 1, &p, NULL, 0);
    expect_ref(x, 0, 0x6000, 0x6001);
    expect_ref(x, 1, 0x6000, 0x6001);
    expect_drop(x, SR_ACK);
    ptr_cookie(x, REF_DONE, 0, 0x6000, 0x6001);
    ptr_cookie(x, REF_DONE, 1, 0x6000, 0x6001);
    expect_call(sm, 14, &m);
    uint32_t hx = rd32(m_obj(&m, 0) + 8);
    msg_free(&m);
    memset(&p, 0, sizeof p);
    p_obj(&p, T_HANDLE, 0x7f, hx, 0);
    sendm(c2, WAIT, NULL, 0, NULL, 0);
    send_txn(sm, TRANSACT, hc, 15, 1, &p, NULL, 0);  // sm passes x's binder on to 900
    expect_drop(sm, SR_ACK);
    sendm(sm, ASYNC_DONE, NULL, 0, NULL, 0);
    expect_call(c2, 15, &m);
    uint32_t px = rd32(m_obj(&m, 0) + 8);
    msg_free(&m);
    ref_op(c, 0, px);
    ref_op(c, 1, px);
    death(c, 0, px, 0xC0);
    sendm(c2, ASYNC_DONE, NULL, 0, NULL, 0);
    sync_th(c);
    th_close(x);                                    // x dies; c2 is not waiting, so the DEAD_BINDER stays queued
    msleep(200);
    death(c, 1, px, 0xC0);
    sync_th(c);
    expect_cookie(c2, SR_CLEAR_DEATH_DONE, 0xC0);
    sendm(c2, WAIT, NULL, 0, NULL, 0);
    none(c2, 300);
    none(c, 50);
    sendm(c2, UNWAIT, NULL, 0, NULL, 0);
    printf("ok: E3 CLEAR drops a queued DEAD_BINDER of the same link\n");

    // --- E4. servicemanager overrides a registration: binder_release(old handle) without clearing its death
    // link, then links the new handle with the same cookie. The released ref (and its link) must be gone: when
    // the old owner dies, servicemanager hears nothing.
    th_t *a = th_open("a.main", 210, 210, 1);
    th_t *a1 = th_open("a.pool", 210, 211, 0);
    looper(a1, 1);
    sendm(sm, WAIT, NULL, 0, NULL, 0);
    memset(&p, 0, sizeof p);
    p_u32(&p, 0x100);
    p_str16(&p, "svc");
    p_obj(&p, T_BINDER, 0x7f, 0x1000, 0x2000);
    send_txn(a, TRANSACT, 0, 3, 0, &p, NULL, 0);
    expect_ref(a, 0, 0x1000, 0x2000);
    expect_ref(a, 1, 0x1000, 0x2000);
    expect_drop(a, SR_ACK);
    expect_call(sm, 3, &m);
    uint32_t ha = rd32(m_obj(&m, 0) + 8);
    msg_free(&m);
    ref_op(sm, 1, ha);
    death(sm, 0, ha, 0xD1);
    ref_op(sm, 4, ha);
    send_small(sm, REPLY, 0, 0, 0);
    expect_drop(sm, SR_ACK);
    expect(a, SR_REPLY, &m); msg_free(&m);
    ptr_cookie(a, REF_DONE, 0, 0x1000, 0x2000);
    ptr_cookie(a, REF_DONE, 1, 0x1000, 0x2000);
    sendm(a1, WAIT, NULL, 0, NULL, 0);
    ref_op(sm, 2, ha);                              // binder_release, death link left in place
    sync_th(sm);
    if (!g_legacy) {
        expect_ref(a1, 2, 0x1000, 0x2000);         // the last count went: RELEASE, DECREFS
        expect_ref(a1, 3, 0x1000, 0x2000);
    }
    none(a1, 200);
    th_close(a1);
    th_close(a);
    msleep(200);
    sendm(sm, WAIT, NULL, 0, NULL, 0);
    none(sm, 300);
    sendm(sm, UNWAIT, NULL, 0, NULL, 0);
    printf("ok: E4 a released ref takes its death link with it (%s)\n", g_legacy ? "legacy: ref kept, link dropped" : "ref freed, RELEASE/DECREFS");

    // --- E5. Wake de-duplication: while the pump has not read the last wake, no more are sent.
    drain(smw);
    for (int i = 0; i < 100; i++) {
        send_small(c, TRANSACT, 0, 20, 1);
        expect_drop(c, SR_ACK);
    }
    msleep(100);
    int wakes = 0;
    while (recvm(smw, &m, 100)) { CHECK(m.type == SR_OK, "pump got %s", tname(m.type)); wakes++; msg_free(&m); }
    CHECK(wakes >= 1 && wakes <= 2, "E5: %d wakes for 100 one-ways", wakes);
    for (int i = 0; i < 100; i++) {
        expect_call(sm, 20, &m); msg_free(&m);
        sendm(sm, ASYNC_DONE, NULL, 0, NULL, 0);
    }
    drain(smw);
    printf("ok: E5 %d pump wake(s) for 100 queued one-ways\n", wakes);

    // --- E6. Queued-work budget: one-ways into a held node pile up until the sender gets FAILED_REPLY.
    sendm(sm, WAIT, NULL, 0, NULL, 0);
    send_small(c, TRANSACT, 0, 30, 1);
    expect_drop(c, SR_ACK);
    expect_call(sm, 30, &m); msg_free(&m);          // held: the rest queue behind it
    int okn = 0, failn = 0;
    for (int i = 0; i < 64; i++) {
        send_big(c, 0, 31, 1, 64 << 10);
        sendm(c, WAIT, NULL, 0, NULL, 0);
        CHECK(recvm(c, &m, 3000) == 1, "E6: no answer");
        if (m.type == SR_FAILED_REPLY) { failn++; msg_free(&m); expect_drop(c, SR_ACK); }
        else { CHECK(m.type == SR_ACK, "E6: %s", tname(m.type)); okn++; msg_free(&m); }
    }
    CHECK(okn >= 20 && failn > 0, "E6: %d queued, %d refused", okn, failn);
    sendm(sm, ASYNC_DONE, NULL, 0, NULL, 0);
    for (int i = 0; i < okn; i++) {
        expect_call(sm, 31, &m);
        CHECK(m_ds(&m) == 64u << 10, "E6: data size");
        msg_free(&m);
        sendm(sm, ASYNC_DONE, NULL, 0, NULL, 0);
    }
    send_small(c, TRANSACT, 0, 32, 1);              // the queue drained: accepted again
    expect_drop(c, SR_ACK);
    expect_call(sm, 32, &m); msg_free(&m);
    sendm(sm, ASYNC_DONE, NULL, 0, NULL, 0);
    drain(smw);
    printf("ok: E6 budget: %d one-ways of 64 KiB queued, %d refused with FAILED_REPLY\n", okn, failn);

    th_close(c2); th_close(c); th_close(smw); th_close(sm);

    // --- E7. A second daemon with 24 descriptors: connections beyond that are turned away, no busy loop.
    char sock2[320], log2[320];
    snprintf(sock2, sizeof sock2, "%s/emfile.sock", g_dir);
    snprintf(log2, sizeof log2, "%s/emfile.log", g_dir);
    pid_t d2 = spawn_daemon(bin, sock2, log2, 24);
    char save[300];
    snprintf(save, sizeof save, "%s", g_sock);
    snprintf(g_sock, sizeof g_sock, "%s", sock2);
    int cl[40];
    for (int i = 0; i < 40; i++) {
        cl[i] = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
        struct sockaddr_un sun = { 0 };
        sun.sun_family = AF_UNIX;
        snprintf(sun.sun_path, sizeof sun.sun_path, "%s", sock2);
        CHECK(connect(cl[i], (struct sockaddr *)&sun, sizeof sun) == 0, "E7 connect %d: %s", i, strerror(errno));
    }
    msleep(300);
    unsigned long t0 = cpu_ticks(d2);
    msleep(1000);
    unsigned long t1 = cpu_ticks(d2);
    CHECK(t1 - t0 < 20, "E7: daemon used %lu ticks in 1 s with descriptors exhausted", t1 - t0);
    for (int i = 0; i < 40; i++) close(cl[i]);
    msleep(300);
    th_t *e = th_open("e7", 700, 700, 1);           // it serves again
    sync_th(e);
    th_close(e);
    snprintf(g_sock, sizeof g_sock, "%s", save);
    kill(d2, SIGTERM);
    CHECK(waitpid(d2, &st, 0) == d2 && WIFEXITED(st) && WEXITSTATUS(st) == 0, "E7: daemon exit %#x", st);
    char *log = slurp(log2);
    CHECK(strstr(log, "нет свободных описателей"), "E7: refusal logged");
    CHECK(!strstr(log, "AddressSanitizer") && !strstr(log, "LeakSanitizer") && !strstr(log, "runtime error"),
          "E7: sanitizer report");
    free(log);
    printf("ok: E7 out of descriptors: %lu ticks of CPU in 1 s, refusals logged, serves again\n", t1 - t0);
}

// ------------------------------------------------------------------------------------------------ main

int main(int argc, char **argv)
{
    if (argc < 2) {
        fprintf(stderr, "usage: harness <binderd> [legacy] | <binderd> extra [legacy] | <binderd> fuzz <seed> <steps> [legacy]\n");
        return 2;
    }
    bool fz = argc > 4 && !strcmp(argv[2], "fuzz");
    bool ex = argc > 2 && !strcmp(argv[2], "extra");
    g_legacy = (argc > 2 && !strcmp(argv[2], "legacy")) || (ex && argc > 3 && !strcmp(argv[3], "legacy")) ||
               (fz && argc > 5 && !strcmp(argv[5], "legacy"));
    signal(SIGPIPE, SIG_IGN);
    const char *tmp = getenv("TMPDIR") ? getenv("TMPDIR") : "/tmp";
    snprintf(g_dir, sizeof g_dir, "%s/bdh.XXXXXX", tmp);
    if (!mkdtemp(g_dir)) { perror("mkdtemp"); return 1; }
    snprintf(g_sock, sizeof g_sock, "%s/binder.sock", g_dir);
    snprintf(g_log, sizeof g_log, "%s/binderd.log", g_dir);

    g_dpid = spawn_daemon(argv[1], g_sock, g_log, 0);
    int fds0 = daemon_fds();
    printf("mode: %s, daemon pid %d, fds at start %d\n", g_legacy ? "legacy" : "kernel refs", (int)g_dpid, fds0);

    if (ex) {
        extra(argv[1]);
        int fds1 = -1;
        for (int i = 0; i < 100; i++) { msleep(20); if ((fds1 = daemon_fds()) == fds0) break; }
        CHECK(fds1 == fds0, "extra: daemon descriptors %d at start, %d at the end", fds0, fds1);
        kill(g_dpid, SIGTERM);
        int st = 0;
        CHECK(waitpid(g_dpid, &st, 0) == g_dpid, "waitpid");
        g_dpid = 0;
        char *log = slurp(g_log);
        CHECK(WIFEXITED(st) && WEXITSTATUS(st) == 0, "extra: daemon exit status %#x", st);
        static const char *bad[] = { "AddressSanitizer", "LeakSanitizer", "runtime error", "неизвестный тип сообщения",
                                     "РАССИНХРОН", "ПАДЕНИЕ", "ИНВАРИАНТ" };
        for (size_t i = 0; i < sizeof bad / sizeof *bad; i++) CHECK(!strstr(log, bad[i]), "log contains \"%s\"", bad[i]);
        CHECK(strstr(log, "РАБОТА НЕ УШЛА"), "E1: the failed send was logged");
        CHECK(strstr(log, "переполнена"), "E6: the refusal was logged");
        free(log);
        printf("PASS extra (%s): %d checks\n", g_legacy ? "legacy" : "kernel refs", g_checks);
        char cmd[400];
        snprintf(cmd, sizeof cmd, "rm -rf '%s'", g_dir);
        if (system(cmd)) {}
        return 0;
    }

    if (fz) {
        unsigned seed = (unsigned)strtoul(argv[3], NULL, 0);
        int steps = atoi(argv[4]);
        fuzz(argv[1], seed, steps);
        kill(g_dpid, SIGUSR1);
        msleep(200);
        int fds1 = -1;
        for (int i = 0; i < 100; i++) { msleep(20); if ((fds1 = daemon_fds()) == fds0) break; }
        CHECK(fds1 == fds0, "fuzz: daemon descriptors %d at start, %d at the end", fds0, fds1);
        kill(g_dpid, SIGTERM);
        int st = 0;
        CHECK(waitpid(g_dpid, &st, 0) == g_dpid, "waitpid");
        g_dpid = 0;
        char *log = slurp(g_log);
        CHECK(WIFEXITED(st) && WEXITSTATUS(st) == 0, "fuzz: daemon exit status %#x", st);
        CHECK(!strstr(log, "AddressSanitizer") && !strstr(log, "LeakSanitizer") && !strstr(log, "runtime error") &&
              !strstr(log, "ПАДЕНИЕ"), "fuzz: sanitizer report in the log");
        CHECK(strstr(log, "=== конец отчёта ==="), "fuzz: report after the run");
        free(log);
        printf("PASS fuzz seed %u, %d steps (%s)\n", seed, steps, g_legacy ? "legacy" : "kernel refs");
        char cmd[400];
        snprintf(cmd, sizeof cmd, "rm -rf '%s'", g_dir);
        if (system(cmd)) {}
        return 0;
    }

    msg_t m;
    parcel_t p;

    // --- 0. A message before HELLO is ignored, not a crash.
    {
        th_t raw = { 0 };
        snprintf(raw.name, sizeof raw.name, "raw");
        raw.fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
        struct sockaddr_un sun = { 0 };
        sun.sun_family = AF_UNIX;
        snprintf(sun.sun_path, sizeof sun.sun_path, "%s", g_sock);
        CHECK(connect(raw.fd, (struct sockaddr *)&sun, sizeof sun) == 0, "connect");
        raw.tid = 9;
        sendm(&raw, WAIT, NULL, 0, NULL, 0);
        ref_op(&raw, 1, 5);
        none(&raw, 100);
        close(raw.fd);
    }

    // --- 1. Processes: servicemanager (100), service (200), client (300); each with a pump.
    th_t *sm = th_open("sm", 100, 100, 1);
    th_t *smw = th_open("sm.wake", 100, 101, 2);
    th_t *cm = th_open("c.main", 300, 300, 1);
    th_t *cw = th_open("c.wake", 300, 303, 2);
    th_t *c2 = th_open("c.pool", 300, 302, 0);

    // handle 0 without a context manager: DEAD_REPLY then ACK.
    memset(&p, 0, sizeof p);
    p_u32(&p, 0);
    send_txn(cm, TRANSACT, 0, 1, 0, &p, NULL, 0);
    expect_drop(cm, SR_DEAD_REPLY);
    expect_drop(cm, SR_ACK);
    // A short transaction: ACK only.
    { uint8_t junk[10] = { 0 }; sendm(cm, TRANSACT, junk, 10, NULL, 0); }
    expect_drop(cm, SR_ACK);
    none(cm, 100);

    sendm(sm, SET_CTX_MGR, NULL, 0, NULL, 0);
    expect_direct(sm, SR_OK, &m); CHECK(m.blen == 0, "ctx ok body"); msg_free(&m);
    sendm(cm, SET_CTX_MGR, NULL, 0, NULL, 0);
    expect_direct(cm, SR_ERROR, &m); CHECK(m.blen == 0, "SR_ERROR must have no body"); msg_free(&m);
    printf("ok: hello, ctx mgr, dead handle 0, short txn\n");

    // --- 2. Register a service: the BINDER goes to servicemanager as HANDLE 1; the owner sees INCREFS and
    // ACQUIRE on its own conn before the ACK.
    th_t *sv = th_open("s.main", 200, 200, 1);
    th_t *svw = th_open("s.wake", 200, 203, 2);
    th_t *s1 = th_open("s.pool1", 200, 201, 0);
    th_t *s2 = th_open("s.pool2", 200, 202, 0);
    looper(sm, 1);
    sendm(sm, WAIT, NULL, 0, NULL, 0);
    memset(&p, 0, sizeof p);
    p_u32(&p, 0x100);
    p_str16(&p, "android.os.IServiceManager");
    p_str16(&p, "svc");
    p_obj(&p, T_BINDER, 0x7f, 0x1000, 0x2000);
    send_txn(sv, TRANSACT, 0, 3, 0, &p, NULL, 0);
    expect_ref(sv, 0, 0x1000, 0x2000);
    expect_ref(sv, 1, 0x1000, 0x2000);
    expect_drop(sv, SR_ACK);
    expect(sm, SR_TRANSACTION, &m);
    CHECK(m_code(&m) == 3 && m_spid(&m) == 200 && m_seuid(&m) == 1200, "add_service fields code %u pid %u euid %u",
          m_code(&m), m_spid(&m), m_seuid(&m));
    CHECK(m_ptr(&m) == 0 && m_cookie(&m) == 0, "ctx node ptr");
    CHECK(m_os(&m) == 8, "one object");
    CHECK(rd32(m_obj(&m, 0)) == T_HANDLE && rd32(m_obj(&m, 0) + 8) == 1 && rd32(m_obj(&m, 0) + 12) == 0,
          "service arrives as HANDLE 1, got type %#x handle %u", rd32(m_obj(&m, 0)), rd32(m_obj(&m, 0) + 8));
    msg_free(&m);
    ref_op(sm, 1, 1);                       // binder_acquire
    death(sm, 0, 1, 0xD1);                  // binder_link_to_death
    ref_op(sm, 4, 1);                       // BC_FREE_BUFFER of the request
    memset(&p, 0, sizeof p);
    p_u32(&p, 0);
    send_txn(sm, REPLY, 0, 0, 0, &p, NULL, 0);
    expect_drop(sm, SR_ACK);
    expect(sv, SR_REPLY, &m);
    CHECK(m_ds(&m) == 4 && rd32(m.b + 0x38) == 0, "add_service reply");
    msg_free(&m);
    ptr_cookie(sv, REF_DONE, 0, 0x1000, 0x2000);
    ptr_cookie(sv, REF_DONE, 1, 0x1000, 0x2000);
    printf("ok: service registered via handle 0, INCREFS/ACQUIRE before ACK\n");

    // --- 3. Lookup: the client gets its own HANDLE 1 for the service.
    sendm(sm, WAIT, NULL, 0, NULL, 0);
    memset(&p, 0, sizeof p);
    p_u32(&p, 0x100);
    p_str16(&p, "android.os.IServiceManager");
    p_str16(&p, "svc");
    send_txn(cm, TRANSACT, 0, 1, 0, &p, NULL, 0);
    expect_drop(cm, SR_ACK);
    expect(sm, SR_TRANSACTION, &m);
    CHECK(m_code(&m) == 1 && m_spid(&m) == 300, "get_service");
    msg_free(&m);
    memset(&p, 0, sizeof p);
    p_obj(&p, T_HANDLE, 0x7f, 1, 0);
    send_txn(sm, REPLY, 0, 0, 0, &p, NULL, 0);
    expect_drop(sm, SR_ACK);
    sendm(cm, WAIT, NULL, 0, NULL, 0);
    expect(cm, SR_REPLY, &m);
    CHECK(rd32(m_obj(&m, 0)) == T_HANDLE && rd32(m_obj(&m, 0) + 8) == 1, "client handle %u", rd32(m_obj(&m, 0) + 8));
    CHECK(m_ptr(&m) == 0, "reply target ptr untouched");
    msg_free(&m);
    ref_op(cm, 0, 1);
    ref_op(cm, 1, 1);
    ref_op(cm, 4, 1);
    // A transaction with a bad offset fails: FAILED_REPLY then ACK.
    memset(&p, 0, sizeof p);
    p_u32(&p, 1);
    p.off[p.n++] = 400;
    send_txn(cm, TRANSACT, 1, 9, 0, &p, NULL, 0);
    expect_drop(cm, SR_FAILED_REPLY);
    expect_drop(cm, SR_ACK);
    printf("ok: lookup, client handle 1, bad offset -> FAILED_REPLY\n");

    // --- 4. Two-way call with a callback object, and a nested call back into the waiting caller.
    looper(s1, 1); looper(s2, 1); looper(c2, 1);
    sendm(s1, WAIT, NULL, 0, NULL, 0);
    sendm(c2, WAIT, NULL, 0, NULL, 0);
    memset(&p, 0, sizeof p);
    p_u32(&p, 0x55);
    p_obj(&p, T_BINDER, 0x7f, 0x3000, 0x4000);
    send_txn(cm, TRANSACT, 1, 10, 0, &p, NULL, 0);
    expect_ref(cm, 0, 0x3000, 0x4000);      // owner of the callback hears about it before the ACK
    expect_ref(cm, 1, 0x3000, 0x4000);
    expect_drop(cm, SR_ACK);
    expect(s1, SR_TRANSACTION, &m);
    CHECK(m_code(&m) == 10 && m_spid(&m) == 300 && m_ptr(&m) == 0x1000 && m_cookie(&m) == 0x2000,
          "call fields code %u pid %u ptr %#llx", m_code(&m), m_spid(&m), (unsigned long long)m_ptr(&m));
    CHECK(rd32(m_obj(&m, 0)) == T_HANDLE && rd32(m_obj(&m, 0) + 8) == 1, "callback as HANDLE 1 in the service");
    msg_free(&m);
    ref_op(s1, 0, 1);
    ref_op(s1, 1, 1);
    sendm(s2, WAIT, NULL, 0, NULL, 0);      // an idle service looper must not take anything of this
    msleep(50);                             // let both idle loopers' WAITs land first
    memset(&p, 0, sizeof p);
    p_u32(&p, 0x66);
    send_txn(s1, TRANSACT, 1, 20, 0, &p, NULL, 0);
    expect_drop(s1, SR_ACK);
    wait_for(cm, SR_TRANSACTION, &m);         // the nested call goes to the thread waiting in its call
    CHECK(m_code(&m) == 20 && m_ptr(&m) == 0x3000 && m_cookie(&m) == 0x4000 && m_spid(&m) == 200, "nested fields");
    msg_free(&m);
    none(c2, 200);                          // not to the idle looper of the same process
    none(s2, 50);
    memset(&p, 0, sizeof p);
    p_u32(&p, 0x77);
    send_txn(cm, REPLY, 0, 0, 0, &p, NULL, 0);
    expect_drop(cm, SR_ACK);
    sendm(s1, WAIT, NULL, 0, NULL, 0);
    expect(s1, SR_REPLY, &m);
    CHECK(rd32(m.b + 0x38) == 0x77, "nested reply data");
    msg_free(&m);
    // The service answers the first call with the callback handle: back home it is the BINDER again.
    memset(&p, 0, sizeof p);
    p_u32(&p, 0);
    p_obj(&p, T_HANDLE, 0x7f, 1, 0);
    send_txn(s1, REPLY, 0, 0, 0, &p, NULL, 0);
    expect_drop(s1, SR_ACK);
    sendm(cm, WAIT, NULL, 0, NULL, 0);
    expect(cm, SR_REPLY, &m);
    CHECK(rd32(m_obj(&m, 0)) == T_BINDER && rd32(m_obj(&m, 0) + 8) == 0x3000 && rd32(m_obj(&m, 0) + 12) == 0x4000,
          "handle home becomes BINDER 0x3000/0x4000, got %#x %#x", rd32(m_obj(&m, 0)), rd32(m_obj(&m, 0) + 8));
    msg_free(&m);
    printf("ok: two-way call, nested call to the waiting caller, object home restored\n");

    // --- 5. Releases reach the owner only after the last holder, its buffer, the home buffer and REF_DONE.
    ref_op(s1, 4, 1);                       // service frees the call buffer (HANDLE 1)
    none(c2, 150);
    ref_op(s1, 2, 1);                       // and drops its proxy
    ref_op(s1, 3, 1);
    sync_th(s1);
    none(c2, 150);                          // home buffer + REF_DONE gate still pin it
    ptr_cookie(cm, NODE_FREE, 1, 0x3000, 0x4000);   // client frees the reply that carried its own object
    none(c2, 150);                          // gate: no ACQUIRE_DONE yet
    ptr_cookie(cm, REF_DONE, 0, 0x3000, 0x4000);
    none(c2, 150);
    ptr_cookie(cm, REF_DONE, 1, 0x3000, 0x4000);
    if (!g_legacy) {
        expect_ref(c2, 2, 0x3000, 0x4000);  // RELEASE
        sendm(c2, WAIT, NULL, 0, NULL, 0);
        expect_ref(c2, 3, 0x3000, 0x4000);  // then DECREFS, on the same thread
        sendm(c2, WAIT, NULL, 0, NULL, 0);
    }
    none(c2, 200);
    none(cm, 50);
    printf("ok: %s\n", g_legacy ? "legacy: no RELEASE/DECREFS" : "RELEASE then DECREFS after holder, buffer, NODE_FREE, REF_DONE");

    // --- 6. One-way calls to one node are serialized until ASYNC_DONE.
    th_t *pool[2] = { s1, s2 };
    sendm(s2, UNWAIT, NULL, 0, NULL, 0);    // queue both one-ways while no service thread waits
    sync_th(s2);
    memset(&p, 0, sizeof p);
    p_u32(&p, 30);
    send_txn(cm, TRANSACT, 1, 30, 1, &p, NULL, 0);
    expect_drop(cm, SR_ACK);
    memset(&p, 0, sizeof p);
    p_u32(&p, 31);
    send_txn(cm, TRANSACT, 1, 31, 1, &p, NULL, 0);
    expect_drop(cm, SR_ACK);
    expect_drop(svw, SR_OK);                // work and nobody to take it: the pump is woken
    sendm(s1, WAIT, NULL, 0, NULL, 0);
    sendm(s2, WAIT, NULL, 0, NULL, 0);
    int h = recv_any(pool, 2, &m, 2000);
    CHECK(h >= 0 && m.type == SR_TRANSACTION && m_code(&m) == 30, "first one-way");
    CHECK(m_flags(&m) & 1, "TF_ONE_WAY kept");
    CHECK(m.flags & F_MORE, "MORE: the second one-way is still queued");
    msg_free(&m);
    th_t *other = pool[1 - h];
    none(other, 300);                       // the node is busy: 31 must wait
    sendm(pool[h], ASYNC_DONE, NULL, 0, NULL, 0);
    expect(other, SR_TRANSACTION, &m);
    CHECK(m_code(&m) == 31, "second one-way after ASYNC_DONE");
    CHECK(!(m.flags & F_MORE), "no more work");
    msg_free(&m);
    sendm(other, ASYNC_DONE, NULL, 0, NULL, 0);
    printf("ok: one-way serialization with ASYNC_DONE, MORE flag\n");
    // A holder that never says ASYNC_DONE: after 5 s the watchdog lets the queue move; the late ASYNC_DONE
    // then releases exactly that stale slot (no counter underflow, checked in the report).
    sendm(s1, UNWAIT, NULL, 0, NULL, 0);
    sync_th(s1);
    sendm(s2, UNWAIT, NULL, 0, NULL, 0);
    sync_th(s2);
    for (uint32_t code = 33; code <= 34; code++) {
        memset(&p, 0, sizeof p);
        p_u32(&p, code);
        send_txn(cm, TRANSACT, 1, code, 1, &p, NULL, 0);
        expect_drop(cm, SR_ACK);
    }
    drain(svw);
    sendm(s1, WAIT, NULL, 0, NULL, 0);
    sendm(s2, WAIT, NULL, 0, NULL, 0);
    int hh = recv_any(pool, 2, &m, 2000);
    CHECK(hh >= 0 && m.type == SR_TRANSACTION && m_code(&m) == 33, "one-way 33");
    msg_free(&m);
    other = pool[1 - hh];
    none(other, 3000);
    CHECK(recvm(other, &m, 6000) == 1 && m.type == SR_TRANSACTION && m_code(&m) == 34, "forced unlock delivers 34");
    msg_free(&m);
    sendm(pool[hh], ASYNC_DONE, NULL, 0, NULL, 0);   // late
    sendm(other, ASYNC_DONE, NULL, 0, NULL, 0);
    printf("ok: forced unlock after 5 s, late ASYNC_DONE\n");
    // The callback object again: a node freed after DECREFS is announced afresh; legacy announced it once.
    sendm(s1, WAIT, NULL, 0, NULL, 0);
    sendm(s2, WAIT, NULL, 0, NULL, 0);
    memset(&p, 0, sizeof p);
    p_obj(&p, T_BINDER, 0x7f, 0x3000, 0x4000);
    send_txn(cm, TRANSACT, 1, 32, 1, &p, NULL, 0);
    if (!g_legacy) {
        expect_ref(cm, 0, 0x3000, 0x4000);
        expect_ref(cm, 1, 0x3000, 0x4000);
    }
    expect_drop(cm, SR_ACK);
    h = recv_any(pool, 2, &m, 2000);
    CHECK(h >= 0 && m.type == SR_TRANSACTION && m_code(&m) == 32, "one-way with object");
    uint32_t cbh = rd32(m_obj(&m, 0) + 8);
    CHECK(rd32(m_obj(&m, 0)) == T_HANDLE && cbh == (g_legacy ? 1u : 2u), "handle %u (handles are never reused)", cbh);
    msg_free(&m);
    ref_op(pool[h], 0, cbh);
    ref_op(pool[h], 1, cbh);
    ref_op(pool[h], 4, cbh);
    sendm(pool[h], ASYNC_DONE, NULL, 0, NULL, 0);
    if (!g_legacy) {
        ptr_cookie(cm, REF_DONE, 0, 0x3000, 0x4000);
        ptr_cookie(cm, REF_DONE, 1, 0x3000, 0x4000);
    }
    none(c2, 150);
    printf("ok: %s\n", g_legacy ? "legacy: a node is announced once" : "a node freed after DECREFS is announced afresh");

    // --- 7. Descriptors: the FD objects carry the index, descriptors arrive in order.
    int pa[2], pb[2];
    CHECK(pipe(pa) == 0 && pipe(pb) == 0, "pipe");
    sendm(pool[h], WAIT, NULL, 0, NULL, 0);
    memset(&p, 0, sizeof p);
    p_obj(&p, T_FD, 0, 51, 0);
    p_obj(&p, T_FD, 0, 52, 0);
    int two[2] = { pa[1], pb[1] };
    send_txn(cm, TRANSACT, 1, 40, 0, &p, two, 2);
    expect_drop(cm, SR_ACK);
    int fh = recv_any(pool, 2, &m, 2000);
    CHECK(fh >= 0 && m.type == SR_TRANSACTION && m_code(&m) == 40, "fd call");
    CHECK(m.nfd == 2, "two descriptors, got %d", m.nfd);
    CHECK(rd32(m_obj(&m, 0) + 8) == 0 && rd32(m_obj(&m, 1) + 8) == 1, "fd indexes");
    CHECK(write(m.fds[0], "A", 1) == 1 && write(m.fds[1], "B", 1) == 1, "write via passed fds");
    char ca = 0, cbb = 0;
    CHECK(read(pa[0], &ca, 1) == 1 && read(pb[0], &cbb, 1) == 1 && ca == 'A' && cbb == 'B', "fd order");
    msg_free(&m);
    // The reply is a bare object word with no offsets: the BinderGuard detector fires once.
    memset(&p, 0, sizeof p);
    p_u32(&p, T_HANDLE);
    p_u32(&p, 0);
    send_txn(pool[fh], REPLY, 0, 0, 0, &p, NULL, 0);
    expect_drop(pool[fh], SR_ACK);
    sendm(cm, WAIT, NULL, 0, NULL, 0);
    expect_drop(cm, SR_REPLY);
    // Many descriptors in one one-way message.
    enum { NF = 60 };
    int many[NF];
    memset(&p, 0, sizeof p);
    for (int i = 0; i < NF; i++) { many[i] = i % 2 ? pa[1] : pb[1]; p_obj(&p, T_FD, 0, 100 + i, 0); }
    sendm(pool[fh], WAIT, NULL, 0, NULL, 0);
    send_txn(cm, TRANSACT, 1, 41, 1, &p, many, NF);
    expect_drop(cm, SR_ACK);
    fh = recv_any(pool, 2, &m, 2000);
    CHECK(fh >= 0 && m.type == SR_TRANSACTION && m_code(&m) == 41 && m.nfd == NF, "%d descriptors, got %d", NF, m.nfd);
    for (int i = 0; i < NF; i++) CHECK(rd32(m_obj(&m, i) + 8) == (uint32_t)i, "index %d", i);
    msg_free(&m);
    sendm(pool[fh], ASYNC_DONE, NULL, 0, NULL, 0);
    close(pa[0]); close(pa[1]); close(pb[0]); close(pb[1]);
    printf("ok: fd passing (2 and %d descriptors)\n", NF);

    // --- 8. The server thread goes away in the middle of a call: the caller gets DEAD_REPLY.
    sendm(s1, WAIT, NULL, 0, NULL, 0);
    sendm(s2, WAIT, NULL, 0, NULL, 0);
    memset(&p, 0, sizeof p);
    p_u32(&p, 50);
    send_txn(cm, TRANSACT, 1, 50, 0, &p, NULL, 0);
    expect_drop(cm, SR_ACK);
    h = recv_any(pool, 2, &m, 2000);
    CHECK(h >= 0 && m.type == SR_TRANSACTION && m_code(&m) == 50, "call 50");
    msg_free(&m);
    sendm(pool[h], BYE, NULL, 0, NULL, 0);
    th_close(pool[h]);
    sendm(cm, WAIT, NULL, 0, NULL, 0);
    expect_drop(cm, SR_DEAD_REPLY);
    th_t *left = pool[1 - h];
    printf("ok: server thread BYE mid-call -> DEAD_REPLY\n");

    // --- 9. SPAWN: no idle looper -> the pump is woken and a SPAWN is queued behind the work.
    drain(svw);
    drain(left);
    sendm(left, UNWAIT, NULL, 0, NULL, 0);
    sync_th(left);
    uint8_t mt[4];
    wr32(mt, 4);
    sendm(sv, SET_MAX_THREADS, mt, 4, NULL, 0);
    sync_th(sv);
    memset(&p, 0, sizeof p);
    p_u32(&p, 60);
    send_txn(cm, TRANSACT, 1, 60, 1, &p, NULL, 0);
    expect_drop(cm, SR_ACK);
    expect_drop(svw, SR_OK);                 // pump woken
    wait_for(left, SR_TRANSACTION, &m);
    CHECK(m_code(&m) == 60 && (m.flags & F_MORE), "work first, SPAWN still queued (MORE)");
    msg_free(&m);
    sendm(left, ASYNC_DONE, NULL, 0, NULL, 0);
    wait_for(left, SR_SPAWN, &m);
    msg_free(&m);
    printf("ok: wake + SPAWN\n");

    // --- 10. Death notifications. The answer to a non-looper's own death command goes to a looper of its
    // process (kernel: thread queue for loopers only), here c2, whose WAIT is out.
    death(cm, 0, 1, 0xD2);
    death(cm, 1, 1, 0xD2);
    expect_cookie(c2, SR_CLEAR_DEATH_DONE, 0xD2);
    none(cm, 100);
    death(cm, 0, 1, 0xD3);
    none(cm, 100);
    drain(c2);
    sendm(c2, WAIT, NULL, 0, NULL, 0);
    sendm(sm, WAIT, NULL, 0, NULL, 0);
    th_close(sv); th_close(svw); th_close(left);   // the service process dies
    expect_cookie(sm, SR_DEAD_BINDER, 0xD1);
    // The client: the dead holder's refs on the callback are released (kernel mode), then the death notice.
    int rel = 0, dec = 0;
    bool got_dead = false;
    for (int i = 0; i < 6 && !got_dead; i++) {
        CHECK(recvm(c2, &m, 3000) == 1, "c2: nothing after the service died");
        if (m.type == SR_REF) {
            uint32_t op = rd32(m.b);
            CHECK(rd64(m.b + 8) == 0x3000, "release of the callback");
            if (op == 2) rel++;
            else if (op == 3) { CHECK(rel == 1, "DECREFS before RELEASE"); dec++; }
            else CHECK(0, "unexpected SR_REF op %u", op);
        } else if (m.type == SR_DEAD_BINDER) {
            CHECK(m.blen == 8 && rd64(m.b) == 0xD3, "death cookie");
            got_dead = true;
        } else {
            CHECK(0, "c2: unexpected %s", tname(m.type));
        }
        msg_free(&m);
        if (!got_dead) sendm(c2, WAIT, NULL, 0, NULL, 0);
    }
    CHECK(got_dead, "client got DEAD_BINDER");
    CHECK(g_legacy ? (rel == 0 && dec == 0) : (rel == 1 && dec == 1), "release on holder death: rel %d dec %d", rel, dec);
    death(cm, 0, 1, 0xD4);                         // subscribing to a dead node answers at once, via a looper
    expect_cookie(c2, SR_DEAD_BINDER, 0xD4);
    none(cm, 100);
    memset(&p, 0, sizeof p);
    p_u32(&p, 1);
    send_txn(cm, TRANSACT, 1, 70, 0, &p, NULL, 0);
    expect_drop(cm, SR_DEAD_REPLY);
    expect_drop(cm, SR_ACK);
    printf("ok: death notifications (clear, delivery on process death, request on a dead node)\n");

    // --- 11. SIGUSR1: pool report with the BinderGuard line, byte-exact.
    kill(g_dpid, SIGUSR1);
    char *log = NULL;
    for (int i = 0; i < 300; i++) {
        free(log);
        log = slurp(g_log);
        if (strstr(log, "=== конец отчёта ===")) break;
        msleep(10);
    }
    CHECK(strstr(log, "binderd: === ОТЧЁТ О ПУЛАХ (по требованию) ===\n"), "report header");
    const char *fl = strstr(log, "\nbinderd:   ★ неисправности с начала работы: ");
    CHECK(fl, "faults line");
    unsigned rq, dt, bo, nh, re, bare, stall;
    int nconv = sscanf(fl + 1, "binderd:   ★ неисправности с начала работы: работа возвращена в очередь %u, адресат мёртв %u, "
                       "битых смещений %u, handle в пустоту %u, вложенных вызовов %u, ответов голым объектом %u, "
                       "залежавшейся работы %u", &rq, &dt, &bo, &nh, &re, &bare, &stall);
    CHECK(nconv == 7, "faults line format (%d fields)", nconv);
    CHECK(rq == 0 && dt == 2 && bo == 1 && nh == 1 && re == 0 && bare == 1 && stall == 1,
          "fault counters %u %u %u %u %u %u %u", rq, dt, bo, nh, re, bare, stall);
    CHECK(strstr(log, "★★★ ОТВЕТ ГОЛЫМ ОБЪЕКТОМ (тип 0x73682a85) на код=40"), "bare-object detector line");
    const char *nl = strstr(log, "binderd:   ★ узлы: ");
    CHECK(nl, "nodes line");
    unsigned nf, nfu, r2, r3, und;
    CHECK(sscanf(nl, "binderd:   ★ узлы: NODE_FREE принято %u, без пары %u; RELEASE %u, DECREFS %u, недобор счётчиков %u",
                 &nf, &nfu, &r2, &r3, &und) == 5, "nodes line format");
    CHECK(nf == 1 && nfu == 0 && und == 0, "NODE_FREE ok %u unmatched %u underflow %u", nf, nfu, und);
    CHECK(g_legacy ? (r2 == 0 && r3 == 0) : (r2 == 2 && r3 == 2), "RELEASE %u DECREFS %u", r2, r3);
    printf("ok: SIGUSR1 report, BinderGuard line: работа возвращена в очередь %u, адресат мёртв %u, битых смещений %u, "
           "handle в пустоту %u, вложенных вызовов %u, ответов голым объектом %u, залежавшейся работы %u\n",
           rq, dt, bo, nh, re, bare, stall);
    printf("ok: nodes: NODE_FREE %u/%u unmatched, RELEASE %u, DECREFS %u, underflow %u\n", nf, nfu, r2, r3, und);

    // --- 12. Everything closes: no descriptor left behind, clean exit, no sanitizer report, no log spam.
    th_close(sm); th_close(smw); th_close(cm); th_close(cw); th_close(c2);
    int fds1 = -1;
    for (int i = 0; i < 100; i++) { msleep(20); if ((fds1 = daemon_fds()) == fds0) break; }
    CHECK(fds1 == fds0, "daemon descriptors: %d at start, %d at the end", fds0, fds1);
    kill(g_dpid, SIGTERM);
    int st = 0;
    CHECK(waitpid(g_dpid, &st, 0) == g_dpid, "waitpid");
    g_dpid = 0;
    free(log);
    log = slurp(g_log);
    CHECK(WIFEXITED(st) && WEXITSTATUS(st) == 0, "daemon exit status %#x", st);
    CHECK(strstr(log, "★★ УЗЕЛ ЗАПЕРТ "), "forced unlock logged");
    static const char *bad[] = { "AddressSanitizer", "LeakSanitizer", "runtime error", "неизвестный тип сообщения",
                                 "РАССИНХРОН", "ПАДЕНИЕ", "РАБОТА НЕ УШЛА", "R_COMPLETE" };
    for (size_t i = 0; i < sizeof bad / sizeof *bad; i++) CHECK(!strstr(log, bad[i]), "log contains \"%s\"", bad[i]);
    CHECK(strstr(log, "процесс pid=200 ушёл"), "process death logged");
    free(log);
    printf("ok: %d descriptors before and after, clean exit, log clean\n", fds0);
    printf("PASS (%s): %d checks\n", g_legacy ? "legacy" : "kernel refs", g_checks);
    char cmd[400];
    snprintf(cmd, sizeof cmd, "rm -rf '%s'", g_dir);
    if (system(cmd)) {}
    return 0;
}
