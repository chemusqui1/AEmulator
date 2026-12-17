/*
 * OneAEmu hardware video decoder for Android 4.0 - 6.0 guests (Stagefright / OpenMAX IL).
 *
 * Installed as the guest's vendor OMX plugin, /system/lib/libstagefrighthw.so (the firmware's own is set aside by TreeFixer).
 * OMXMaster loads the vendor plugin before the software one and keeps the first component of a name, so the components here
 * take the name of AOSP's software decoder, OMX.google.h264.decoder (and of Samsung's, OMX.SEC.avc.sw.dec): every client that picks a
 * software decoder (AwesomePlayer, NuPlayer, MediaCodec, thumbnails) gets this one, with the software decoder's behaviour the
 * framework expects (YUV420Planar byte buffers, its software renderer), and nothing in the firmware's codec lists changes.
 *
 * Compressed frames go to the phone's hardware decoder through the host program of the video bridge (native/videobridge,
 * host_decode.c from RedMagicEMU) over the Unix socket /dev/aemu_video, and come back as I420 frames, which is
 * YUV420Planar with stride = width. When the host program is not there, the component made is the firmware's own software
 * decoder (libstagefright_soft_*.so), so playback works exactly as before.
 *
 * Written for OneAEmu, 2026-12-17. GPL-3.0; see LICENSE and NOTICE.md.
 */
#include "omx_il.h"
#include "../videobridge/video_wire.h"

#include <dlfcn.h>
#include <errno.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <elf.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>

#define EXPORT __attribute__((visibility("default")))
#define VIDEO_SOCKET "/dev/aemu_video"
#define MAX_BUFFERS 64
#define MAX_COMMANDS 32
#define IN_BUFFERS 8
#define OUT_BUFFERS 4
#define IN_BUFFER_SIZE (2u * 1024u * 1024u)
#define DEFAULT_WIDTH 320
#define DEFAULT_HEIGHT 240

/* ---- log (guest logcat, tag AemuOmx) ---- */
static int (*log_write)(int, const char *, const char *);
static void log_line(int prio, const char *fmt, ...) __attribute__((format(printf, 2, 3)));
#include <stdarg.h>
static void log_line(int prio, const char *fmt, ...) {
    static int tried;
    if (!tried) {
        tried = 1;
        void *l = dlopen("liblog.so", RTLD_NOW | RTLD_LOCAL);
        if (l) *(void **)&log_write = dlsym(l, "__android_log_write");
    }
    if (!log_write) return;
    char text[300];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(text, sizeof text, fmt, ap);
    va_end(ap);
    log_write(prio, "AemuOmx", text);
}
#define LOGI(...) log_line(4, __VA_ARGS__)
#define LOGW(...) log_line(5, __VA_ARGS__)
#define LOGE(...) log_line(6, __VA_ARGS__)

/* ARMv7 without a divide instruction calls these; bionic's libc.so does not export them (they live in libgcc). */
#if defined(__arm__) && !defined(__ARM_FEATURE_IDIV)
__attribute__((visibility("hidden"))) unsigned __aeabi_uidiv(unsigned n, unsigned d) {
    if (!d) return 0;
    unsigned q = 0, r = 0;
    for (int i = 31; i >= 0; i--) { r = (r << 1) | ((n >> i) & 1); if (r >= d) { r -= d; q |= 1u << i; } }
    return q;
}
#endif

/* ---- the components ---- */
struct kind {
    const char *name, *role, *mime, *soft_library;
    uint32_t codec, coding;
    uint32_t profiles[3], level;
    int nprofiles;
};
static const struct kind KINDS[] = {
    { "OMX.google.h264.decoder", "video_decoder.avc", "video/avc", "libstagefright_soft_h264dec.so", VIDEO_AVC,
      OMX_VIDEO_CodingAVC, { OMX_VIDEO_AVCProfileBaseline, OMX_VIDEO_AVCProfileMain, OMX_VIDEO_AVCProfileHigh },
      OMX_VIDEO_AVCLevel51, 3 },
    /* Samsung's software decoder (libsomxcore), which TouchWiz lists instead of, or ahead of, AOSP's: same component */
    { "OMX.SEC.avc.sw.dec", "video_decoder.avc", "video/avc", "libstagefright_soft_h264dec.so", VIDEO_AVC,
      OMX_VIDEO_CodingAVC, { OMX_VIDEO_AVCProfileBaseline, OMX_VIDEO_AVCProfileMain, OMX_VIDEO_AVCProfileHigh },
      OMX_VIDEO_AVCLevel51, 3 },
    /* HEVC is not offered yet: the host bridge speaks it, but the S25+'s decoder refused the test stream through it */
};
#define NKINDS (sizeof KINDS / sizeof KINDS[0])

struct port {
    OMX_PARAM_PORTDEFINITIONTYPE def;
    OMX_BUFFERHEADERTYPE *all[MAX_BUFFERS];   /* every buffer of the port */
    unsigned char owned_memory[MAX_BUFFERS];  /* AllocateBuffer: the data is ours to free */
    int count;
    OMX_BUFFERHEADERTYPE *queue[MAX_BUFFERS]; /* buffers the client handed to the component, oldest first */
    int queued;
    int enabling, disabling;
};

struct command { OMX_U32 cmd, param; };

struct comp {
    OMX_COMPONENTTYPE handle;
    const struct kind *kind;
    OMX_CALLBACKTYPE callbacks;
    OMX_PTR app;
    pthread_mutex_t lock;
    pthread_cond_t wake;
    pthread_t worker;
    int quit;
    OMX_STATETYPE state, target;      /* target != state while a state change waits for buffers */
    struct port port[2];
    struct command commands[MAX_COMMANDS];
    int ncommands;
    /* the host decoder session */
    int fd;
    int failed;                       /* the session broke: the client got an error event */
    uint8_t *csd;                     /* codec configuration the client sent before the first frame */
    uint32_t csd_size;
    int csd_done;                     /* a frame came after the configuration */
    int eos_in, eos_out;
    /* a frame of a new size, kept while the output port is reconfigured */
    uint8_t *pending;
    uint32_t pending_size, pending_width, pending_height, pending_flags;
    int64_t pending_pts;
    int reconfiguring;
    /* statistics */
    uint32_t frames_in, frames_out;
    int64_t stats_since_ms;
    char host_decoder[96];
};

static int64_t now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (int64_t)t.tv_sec * 1000 + t.tv_nsec / 1000000;
}

static void init_header(void *p, size_t size) {
    memset(p, 0, size);
    *(OMX_U32 *)p = (OMX_U32)size;
    OMX_VERSIONTYPE *v = (OMX_VERSIONTYPE *)((char *)p + 4);
    v->s.nVersionMajor = 1; v->s.nVersionMinor = 1; v->s.nRevision = 2; v->s.nStep = 0;
}

static uint32_t frame_bytes(uint32_t w, uint32_t h) {
    return w * h + 2 * (((w + 1) >> 1) * ((h + 1) >> 1));
}

/* the output port follows the frame size: stride = width, slice height = height (I420 straight from the host) */
static void set_output_size(struct comp *c, uint32_t w, uint32_t h) {
    OMX_PARAM_PORTDEFINITIONTYPE *in = &c->port[0].def, *out = &c->port[1].def;
    in->format.video.nFrameWidth = w; in->format.video.nFrameHeight = h;
    in->format.video.nStride = (OMX_S32)w; in->format.video.nSliceHeight = h;
    out->format.video.nFrameWidth = w; out->format.video.nFrameHeight = h;
    out->format.video.nStride = (OMX_S32)w; out->format.video.nSliceHeight = h;
    out->nBufferSize = frame_bytes(w, h);
}

/* ---- callbacks, made with the lock released ---- */
static void notify(struct comp *c, OMX_EVENTTYPE e, OMX_U32 d1, OMX_U32 d2) {
    pthread_mutex_unlock(&c->lock);
    if (c->callbacks.EventHandler) c->callbacks.EventHandler(&c->handle, c->app, e, d1, d2, NULL);
    pthread_mutex_lock(&c->lock);
}
static void give_back(struct comp *c, int port, OMX_BUFFERHEADERTYPE *b) {
    pthread_mutex_unlock(&c->lock);
    if (port == 0) { if (c->callbacks.EmptyBufferDone) c->callbacks.EmptyBufferDone(&c->handle, c->app, b); }
    else if (c->callbacks.FillBufferDone) c->callbacks.FillBufferDone(&c->handle, c->app, b);
    pthread_mutex_lock(&c->lock);
}

static OMX_BUFFERHEADERTYPE *dequeue(struct port *p) {
    if (!p->queued) return NULL;
    OMX_BUFFERHEADERTYPE *b = p->queue[0];
    memmove(p->queue, p->queue + 1, (size_t)(p->queued - 1) * sizeof p->queue[0]);
    p->queued--;
    return b;
}

/* every buffer the component holds on [port] goes back to the client, empty */
static void return_all(struct comp *c, int port) {
    OMX_BUFFERHEADERTYPE *b;
    while ((b = dequeue(&c->port[port])) != NULL) {
        if (port == 0) b->nFilledLen = 0;
        else { b->nFilledLen = 0; b->nOffset = 0; b->nFlags = 0; }
        give_back(c, port, b);
    }
}

/* ---- host connection ---- */
static int io(int fd, void *data, size_t size, int writing) {
    char *p = data;
    while (size) {
        ssize_t n = writing ? send(fd, p, size, MSG_NOSIGNAL) : read(fd, p, size);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return -1;
        p += n;
        size -= (size_t)n;
    }
    return 0;
}

static int host_connect(void) {
    struct sockaddr_un a;
    memset(&a, 0, sizeof a);
    a.sun_family = AF_UNIX;
    memcpy(a.sun_path, VIDEO_SOCKET, sizeof VIDEO_SOCKET);
    int fd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (fd < 0) return -1;
    struct timeval t = { 10, 0 };
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &t, sizeof t);
    setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &t, sizeof t);
    if (connect(fd, (struct sockaddr *)&a, sizeof a) != 0) { close(fd); return -1; }
    return fd;
}

static uint32_t even(uint32_t v) { return v < 2 ? 2 : (v + 1) & ~1u; }

static void close_session(struct comp *c) {
    if (c->fd >= 0) close(c->fd);
    c->fd = -1;
}

/* opens the host session with the configuration collected so far; the decoder is adaptive (the size may change) */
static int open_session(struct comp *c) {
    uint32_t w = even(c->port[0].def.format.video.nFrameWidth), h = even(c->port[0].def.format.video.nFrameHeight);
    if (w > RME_VIDEO_MAX_WIDTH) w = RME_VIDEO_MAX_WIDTH;
    if (h > RME_VIDEO_MAX_HEIGHT) h = RME_VIDEO_MAX_HEIGHT;
    struct video_open o;
    memset(&o, 0, sizeof o);
    o.magic = RME_VIDEO_MAGIC; o.codec = c->kind->codec; o.width = w; o.height = h;
    o.csd0_size = c->csd_size;
    o.max_width = w > 1920 ? w : 1920;
    o.max_height = h > 1920 ? h : 1920;
    if (o.max_height > RME_VIDEO_MAX_HEIGHT) o.max_height = RME_VIDEO_MAX_HEIGHT;
    struct video_format f;
    int fd = host_connect();
    if (fd < 0 || io(fd, &o, sizeof o, 1) || io(fd, c->csd, c->csd_size, 1) || io(fd, &f, sizeof f, 0) ||
        f.status != VIDEO_OK) {
        if (fd >= 0) close(fd);
        LOGE("%s: the host decoder did not open %ux%u (%s)", c->kind->name, w, h, fd < 0 ? "no host program" : "refused");
        return -1;
    }
    f.decoder[sizeof f.decoder - 1] = 0;
    memcpy(c->host_decoder, f.decoder, sizeof c->host_decoder);
    c->fd = fd;
    LOGI("%s: decoding %ux%u on the phone's %s", c->kind->name, w, h, c->host_decoder);
    return 0;
}

static void fail(struct comp *c, const char *what) {
    if (c->failed) return;
    LOGE("%s: %s; the host decoder session ended", c->kind->name, what);
    c->failed = 1;
    close_session(c);
    notify(c, OMX_EventError, OMX_ErrorUndefined, 0);
}

/* one request to the host; the reply header lands in [reply] */
static int transact(struct comp *c, struct video_packet *request, const void *data, struct video_packet *reply) {
    if (io(c->fd, request, sizeof *request, 1) || (request->size && io(c->fd, (void *)data, request->size, 1)) ||
        io(c->fd, reply, sizeof *reply, 0) || reply->type > VIDEO_ERROR) return -1;
    return 0;
}

static void count_stats(struct comp *c) {
    int64_t now = now_ms();
    if (!c->stats_since_ms) c->stats_since_ms = now;
    if (now - c->stats_since_ms >= 5000) {
        uint32_t ms = (uint32_t)(now - c->stats_since_ms);
        LOGI("%s: %u frames in, %u out in %u ms (%u.%u fps) on %s", c->kind->name, c->frames_in, c->frames_out, ms,
             c->frames_out * 1000 / ms, (c->frames_out * 10000 / ms) % 10, c->host_decoder);
        c->frames_in = c->frames_out = 0;
        c->stats_since_ms = now;
    }
}

/* a frame of [w]x[h] that the output port does not have the size for: keep it and ask the client to reconfigure */
static void start_reconfigure(struct comp *c, uint32_t w, uint32_t h) {
    LOGI("%s: output size %ux%u -> %ux%u", c->kind->name, (unsigned)c->port[1].def.format.video.nFrameWidth,
         (unsigned)c->port[1].def.format.video.nFrameHeight, w, h);
    set_output_size(c, w, h);
    c->reconfiguring = 1;
    notify(c, OMX_EventPortSettingsChanged, 1, 0);
}

/* hands a decoded frame (or the end of the stream) to an output buffer; [frame] is NULL when the data comes off the socket */
static int deliver(struct comp *c, OMX_BUFFERHEADERTYPE *b, const uint8_t *frame, uint32_t size, int64_t pts, uint32_t flags) {
    if (size) {
        if (b->nAllocLen < size) return -1;
        if (frame) memcpy(b->pBuffer, frame, size);
        else {
            pthread_mutex_unlock(&c->lock);
            int r = io(c->fd, b->pBuffer, size, 0);
            pthread_mutex_lock(&c->lock);
            if (r) return -1;
        }
        c->frames_out++;
    }
    b->nOffset = 0;
    b->nFilledLen = size;
    b->nTimeStamp = pts;
    b->nFlags = (flags & VIDEO_EOS) ? OMX_BUFFERFLAG_EOS : 0;
    if (size) b->nFlags |= OMX_BUFFERFLAG_ENDOFFRAME;
    give_back(c, 1, b);
    if (flags & VIDEO_EOS) {
        c->eos_out = 1;
        LOGI("%s: end of stream", c->kind->name);
        notify(c, OMX_EventBufferFlag, 1, OMX_BUFFERFLAG_EOS);
    }
    return 0;
}

/* One step of decoding; returns 1 when something moved, 0 when it has to wait for the client, -1 when the host is busy. */
static int decode_step(struct comp *c) {
    struct port *in = &c->port[0], *out = &c->port[1];
    if (c->failed || c->reconfiguring || !in->def.bEnabled) return 0;

    /* a frame kept across a reconfiguration goes out first */
    if (c->pending) {
        if (!out->def.bEnabled || !out->queued) return 0;
        OMX_BUFFERHEADERTYPE *b = dequeue(out);
        uint8_t *frame = c->pending;
        c->pending = NULL;
        int r = deliver(c, b, frame, c->pending_size, c->pending_pts, c->pending_flags);
        free(frame);
        if (r) fail(c, "a kept frame does not fit the new output buffers");
        return 1;
    }

    /* the configuration (SPS/PPS) before the first frame becomes the session's csd-0 */
    if (c->fd < 0 && in->queued) {
        OMX_BUFFERHEADERTYPE *b = in->queue[0];
        if ((b->nFlags & OMX_BUFFERFLAG_CODECCONFIG) && !(b->nFlags & OMX_BUFFERFLAG_EOS)) {
            if (c->csd_done) { c->csd_size = 0; c->csd_done = 0; }
            if (c->csd_size + b->nFilledLen <= RME_VIDEO_MAX_CONFIG) {
                uint8_t *grown = realloc(c->csd, c->csd_size + b->nFilledLen + 1);
                if (grown) {
                    c->csd = grown;
                    memcpy(c->csd + c->csd_size, b->pBuffer + b->nOffset, b->nFilledLen);
                    c->csd_size += b->nFilledLen;
                }
            }
            dequeue(in);
            b->nFilledLen = 0;
            give_back(c, 0, b);
            return 1;
        }
        c->csd_done = 1;
        if (open_session(c)) { fail(c, "no host decoder"); return 0; }
    }
    if (c->fd < 0) return 0;

    int moved = 0, busy = 0;
    /* compressed data to the host */
    if (in->queued && !c->eos_in) {
        OMX_BUFFERHEADERTYPE *b = in->queue[0];
        if (!b->nFilledLen && !(b->nFlags & OMX_BUFFERFLAG_EOS)) {
            dequeue(in);
            give_back(c, 0, b);
            return 1;
        }
        struct video_packet rq, rp;
        memset(&rq, 0, sizeof rq);
        rq.type = VIDEO_SUBMIT;
        rq.pts_us = b->nTimeStamp < 0 ? 0 : b->nTimeStamp;
        rq.size = b->nFilledLen > RME_VIDEO_MAX_SAMPLE ? RME_VIDEO_MAX_SAMPLE : b->nFilledLen;
        if (b->nFlags & OMX_BUFFERFLAG_CODECCONFIG) rq.flags |= VIDEO_CONFIG;
        if (b->nFlags & OMX_BUFFERFLAG_SYNCFRAME) rq.flags |= VIDEO_SYNC;
        if (b->nFlags & OMX_BUFFERFLAG_EOS) rq.flags |= VIDEO_EOS;
        pthread_mutex_unlock(&c->lock);
        int r = transact(c, &rq, b->pBuffer + b->nOffset, &rp);
        pthread_mutex_lock(&c->lock);
        if (r || rp.type == VIDEO_ERROR) { fail(c, "the host refused a compressed frame"); return 0; }
        if (rp.type == VIDEO_OK) {
            dequeue(in);
            if (rq.flags & VIDEO_EOS) c->eos_in = 1;
            if (!(rq.flags & VIDEO_CONFIG)) c->frames_in++;
            b->nFilledLen = 0;
            give_back(c, 0, b);
            moved = 1;
        } else busy = 1;
    }
    /* decoded frames back, into the client's buffers */
    if (out->def.bEnabled && out->queued && !c->eos_out && c->fd >= 0) {
        struct video_packet rq, rp;
        memset(&rq, 0, sizeof rq);
        rq.type = VIDEO_RECEIVE;
        pthread_mutex_unlock(&c->lock);
        int r = transact(c, &rq, NULL, &rp);
        pthread_mutex_lock(&c->lock);
        if (r || rp.type == VIDEO_ERROR) { fail(c, "no decoded frame from the host"); return 0; }
        if (rp.type == VIDEO_OK) {
            uint32_t w = 0, h = 0;
            if (rp.size && !video_frame_dimensions(&rp, &w, &h)) { fail(c, "a decoded frame of a size the bridge does not know"); return 0; }
            if (rp.size && (w != out->def.format.video.nFrameWidth || h != out->def.format.video.nFrameHeight)) {
                uint8_t *frame = malloc(rp.size);
                pthread_mutex_unlock(&c->lock);
                int rr = frame ? io(c->fd, frame, rp.size, 0) : -1;
                pthread_mutex_lock(&c->lock);
                if (rr) { free(frame); fail(c, "a frame of a new size did not arrive"); return 0; }
                c->pending = frame; c->pending_size = rp.size; c->pending_width = w; c->pending_height = h;
                c->pending_pts = rp.pts_us; c->pending_flags = rp.flags;
                c->frames_out++;
                start_reconfigure(c, w, h);
                return 1;
            }
            if (rp.size || (rp.flags & VIDEO_EOS)) {
                OMX_BUFFERHEADERTYPE *b = dequeue(out);
                if (deliver(c, b, NULL, rp.size, rp.pts_us, rp.flags)) { fail(c, "a decoded frame did not arrive"); return 0; }
                moved = 1;
            }
        } else if (!moved) busy = 1;
    }
    count_stats(c);
    if (moved) return 1;
    return busy ? -1 : 0;
}

/* ---- commands and state ---- */
static int populated(struct port *p) { return p->count >= (int)p->def.nBufferCountActual && p->count > 0; }

/* completes the state change and port changes that were waiting for buffers */
static void check_transitions(struct comp *c) {
    if (c->target != c->state) {
        int done = 0;
        if (c->state == OMX_StateLoaded && c->target == OMX_StateIdle) {
            done = 1;
            for (int i = 0; i < 2; i++) if (c->port[i].def.bEnabled && !populated(&c->port[i])) done = 0;
        } else if (c->state == OMX_StateIdle && c->target == OMX_StateLoaded) {
            done = c->port[0].count == 0 && c->port[1].count == 0;
        }
        if (done) {
            c->state = c->target;
            for (int i = 0; i < 2; i++) c->port[i].def.bPopulated = populated(&c->port[i]) ? OMX_TRUE : OMX_FALSE;
            LOGI("%s: now %s", c->kind->name, c->state == OMX_StateIdle ? "idle" : "loaded");
            notify(c, OMX_EventCmdComplete, OMX_CommandStateSet, c->state);
        }
    }
    for (int i = 0; i < 2; i++) {
        struct port *p = &c->port[i];
        if (p->disabling && p->count == 0) {
            p->disabling = 0;
            p->def.bPopulated = OMX_FALSE;
            notify(c, OMX_EventCmdComplete, OMX_CommandPortDisable, (OMX_U32)i);
        }
        if (p->enabling && populated(p)) {
            p->enabling = 0;
            p->def.bPopulated = OMX_TRUE;
            if (i == 1 && c->reconfiguring) c->reconfiguring = 0;
            notify(c, OMX_EventCmdComplete, OMX_CommandPortEnable, (OMX_U32)i);
        }
    }
}

static void flush_port(struct comp *c, int i) {
    return_all(c, i);
    if (i == 0) {
        c->eos_in = 0;
        if (c->fd >= 0) {
            struct video_packet rq, rp;
            memset(&rq, 0, sizeof rq);
            rq.type = VIDEO_FLUSH;
            pthread_mutex_unlock(&c->lock);
            int r = transact(c, &rq, NULL, &rp);
            pthread_mutex_lock(&c->lock);
            if (r || rp.type != VIDEO_OK) fail(c, "the host decoder did not flush");
        }
    } else {
        c->eos_out = 0;
        free(c->pending);
        c->pending = NULL;
    }
    notify(c, OMX_EventCmdComplete, OMX_CommandFlush, (OMX_U32)i);
}

static void run_command(struct comp *c, struct command cmd) {
    switch (cmd.cmd) {
    case OMX_CommandStateSet: {
        OMX_STATETYPE to = cmd.param, from = c->state;
        if (to == from) { notify(c, OMX_EventError, OMX_ErrorSameState, 0); break; }
        if (from == OMX_StateLoaded && to == OMX_StateIdle) { c->target = to; break; }
        if (from == OMX_StateIdle && to == OMX_StateLoaded) {
            close_session(c);
            c->failed = 0; c->eos_in = c->eos_out = 0; c->reconfiguring = 0;
            free(c->pending); c->pending = NULL;
            c->target = to;
            break;
        }
        if (from == OMX_StateIdle && to == OMX_StateExecuting) {
            c->state = c->target = to;
            notify(c, OMX_EventCmdComplete, OMX_CommandStateSet, to);
            break;
        }
        if ((from == OMX_StateExecuting || from == OMX_StatePause) && to == OMX_StateIdle) {
            return_all(c, 0);
            return_all(c, 1);
            close_session(c);
            c->failed = 0; c->eos_in = c->eos_out = 0; c->reconfiguring = 0;
            free(c->pending); c->pending = NULL;
            c->csd_done = 0;
            c->state = c->target = to;
            notify(c, OMX_EventCmdComplete, OMX_CommandStateSet, to);
            break;
        }
        if ((from == OMX_StateExecuting && to == OMX_StatePause) || (from == OMX_StatePause && to == OMX_StateExecuting)) {
            c->state = c->target = to;
            notify(c, OMX_EventCmdComplete, OMX_CommandStateSet, to);
            break;
        }
        notify(c, OMX_EventError, OMX_ErrorIncorrectStateTransition, 0);
        break;
    }
    case OMX_CommandFlush:
        for (int i = 0; i < 2; i++) if (cmd.param == OMX_ALL || cmd.param == (OMX_U32)i) flush_port(c, i);
        break;
    case OMX_CommandPortDisable:
        for (int i = 0; i < 2; i++) {
            if (cmd.param != OMX_ALL && cmd.param != (OMX_U32)i) continue;
            struct port *p = &c->port[i];
            p->def.bEnabled = OMX_FALSE;
            p->enabling = 0;
            return_all(c, i);
            if (c->state == OMX_StateLoaded && p->count == 0) {
                notify(c, OMX_EventCmdComplete, OMX_CommandPortDisable, (OMX_U32)i);
            } else p->disabling = 1;
        }
        break;
    case OMX_CommandPortEnable:
        for (int i = 0; i < 2; i++) {
            if (cmd.param != OMX_ALL && cmd.param != (OMX_U32)i) continue;
            struct port *p = &c->port[i];
            p->def.bEnabled = OMX_TRUE;
            if (c->state == OMX_StateLoaded) {
                if (i == 1) c->reconfiguring = 0;
                notify(c, OMX_EventCmdComplete, OMX_CommandPortEnable, (OMX_U32)i);
            } else p->enabling = 1;
        }
        break;
    case OMX_CommandMarkBuffer:
        break;
    }
}

static void *worker_main(void *arg) {
    struct comp *c = arg;
    pthread_mutex_lock(&c->lock);
    while (!c->quit) {
        if (c->ncommands) {
            struct command cmd = c->commands[0];
            memmove(c->commands, c->commands + 1, (size_t)(c->ncommands - 1) * sizeof c->commands[0]);
            c->ncommands--;
            run_command(c, cmd);
            check_transitions(c);
            continue;
        }
        check_transitions(c);
        int r = 0;
        if (c->state == OMX_StateExecuting && c->target == OMX_StateExecuting) r = decode_step(c);
        if (r > 0) continue;
        if (r < 0) {
            /* the host has no input slot or frame yet: look again soon */
            struct timespec t;
            clock_gettime(CLOCK_REALTIME, &t);
            t.tv_nsec += 2 * 1000000;
            if (t.tv_nsec >= 1000000000) { t.tv_sec++; t.tv_nsec -= 1000000000; }
            pthread_cond_timedwait(&c->wake, &c->lock, &t);
        } else {
            pthread_cond_wait(&c->wake, &c->lock);
        }
    }
    pthread_mutex_unlock(&c->lock);
    return NULL;
}

/* ---- OMX entry points ---- */
#define COMP(h) ((struct comp *)((OMX_COMPONENTTYPE *)(h))->pComponentPrivate)

static OMX_ERRORTYPE get_version(OMX_HANDLETYPE h, OMX_STRING name, OMX_VERSIONTYPE *comp, OMX_VERSIONTYPE *spec,
                                 OMX_UUIDTYPE *uuid) {
    struct comp *c = COMP(h);
    strcpy(name, c->kind->name);
    comp->nVersion = spec->nVersion = 0x00020101u;  /* 1.1.2.0 */
    if (uuid) memset(uuid, 0, sizeof *uuid);
    return OMX_ErrorNone;
}

static OMX_ERRORTYPE send_command(OMX_HANDLETYPE h, OMX_COMMANDTYPE cmd, OMX_U32 param, OMX_PTR data) {
    (void)data;
    struct comp *c = COMP(h);
    pthread_mutex_lock(&c->lock);
    if (c->ncommands >= MAX_COMMANDS) { pthread_mutex_unlock(&c->lock); return OMX_ErrorInsufficientResources; }
    c->commands[c->ncommands].cmd = cmd;
    c->commands[c->ncommands].param = param;
    c->ncommands++;
    pthread_cond_signal(&c->wake);
    pthread_mutex_unlock(&c->lock);
    return OMX_ErrorNone;
}

static OMX_ERRORTYPE get_parameter(OMX_HANDLETYPE h, OMX_INDEXTYPE index, OMX_PTR data) {
    struct comp *c = COMP(h);
    OMX_ERRORTYPE e = OMX_ErrorNone;
    pthread_mutex_lock(&c->lock);
    switch (index) {
    case OMX_IndexParamPortDefinition: {
        OMX_PARAM_PORTDEFINITIONTYPE *d = data;
        if (d->nPortIndex > 1) { e = OMX_ErrorBadPortIndex; break; }
        memcpy(d, &c->port[d->nPortIndex].def, sizeof *d);
        break;
    }
    case OMX_IndexParamVideoPortFormat: {
        OMX_VIDEO_PARAM_PORTFORMATTYPE *f = data;
        if (f->nPortIndex > 1) { e = OMX_ErrorBadPortIndex; break; }
        if (f->nIndex != 0) { e = OMX_ErrorNoMore; break; }
        f->eCompressionFormat = f->nPortIndex == 0 ? c->kind->coding : OMX_VIDEO_CodingUnused;
        f->eColorFormat = f->nPortIndex == 0 ? OMX_COLOR_FormatUnused : OMX_COLOR_FormatYUV420Planar;
        f->xFramerate = 0;
        break;
    }
    case OMX_IndexParamVideoProfileLevelQuerySupported: {
        OMX_VIDEO_PARAM_PROFILELEVELTYPE *p = data;
        if (p->nPortIndex != 0) { e = OMX_ErrorBadPortIndex; break; }
        if (p->nProfileIndex >= (OMX_U32)c->kind->nprofiles) { e = OMX_ErrorNoMore; break; }
        p->eProfile = c->kind->profiles[p->nProfileIndex];
        p->eLevel = c->kind->level;
        break;
    }
    case OMX_IndexParamStandardComponentRole: {
        OMX_PARAM_COMPONENTROLETYPE *r = data;
        strncpy((char *)r->cRole, c->kind->role, sizeof r->cRole - 1);
        r->cRole[sizeof r->cRole - 1] = 0;
        break;
    }
    case OMX_IndexParamVideoInit: {
        OMX_PORT_PARAM_TYPE *p = data;
        p->nPorts = 2; p->nStartPortNumber = 0;
        break;
    }
    case OMX_IndexParamAudioInit: case OMX_IndexParamImageInit: case OMX_IndexParamOtherInit: {
        OMX_PORT_PARAM_TYPE *p = data;
        p->nPorts = 0; p->nStartPortNumber = 0;
        break;
    }
    default:
        e = OMX_ErrorUnsupportedIndex;
    }
    pthread_mutex_unlock(&c->lock);
    return e;
}

static OMX_ERRORTYPE set_parameter(OMX_HANDLETYPE h, OMX_INDEXTYPE index, OMX_PTR data) {
    struct comp *c = COMP(h);
    OMX_ERRORTYPE e = OMX_ErrorNone;
    pthread_mutex_lock(&c->lock);
    switch (index) {
    case OMX_IndexParamPortDefinition: {
        OMX_PARAM_PORTDEFINITIONTYPE *d = data;
        if (d->nPortIndex > 1) { e = OMX_ErrorBadPortIndex; break; }
        struct port *p = &c->port[d->nPortIndex];
        if (d->nBufferCountActual < p->def.nBufferCountMin) { e = OMX_ErrorUnsupportedSetting; break; }
        p->def.nBufferCountActual = d->nBufferCountActual;
        uint32_t w = d->format.video.nFrameWidth, hgt = d->format.video.nFrameHeight;
        if (w && hgt && w <= RME_VIDEO_MAX_WIDTH && hgt <= RME_VIDEO_MAX_WIDTH &&
            (w != p->def.format.video.nFrameWidth || hgt != p->def.format.video.nFrameHeight)) {
            if (!c->reconfiguring && !c->pending) set_output_size(c, w, hgt);
        }
        if (d->nPortIndex == 0 && d->nBufferSize > p->def.nBufferSize) p->def.nBufferSize = d->nBufferSize;
        break;
    }
    case OMX_IndexParamVideoPortFormat: {
        OMX_VIDEO_PARAM_PORTFORMATTYPE *f = data;
        if (f->nPortIndex > 1) { e = OMX_ErrorBadPortIndex; break; }
        if (f->nPortIndex == 1 && f->eColorFormat != OMX_COLOR_FormatYUV420Planar) e = OMX_ErrorUnsupportedSetting;
        if (f->nPortIndex == 0 && f->eCompressionFormat != c->kind->coding) e = OMX_ErrorUnsupportedSetting;
        break;
    }
    case OMX_IndexParamStandardComponentRole: {
        OMX_PARAM_COMPONENTROLETYPE *r = data;
        if (strncmp((const char *)r->cRole, c->kind->role, sizeof r->cRole)) e = OMX_ErrorUnsupportedSetting;
        break;
    }
    case OMX_IndexParamVideoProfileLevelCurrent:
        break;
    default:
        e = OMX_ErrorUnsupportedIndex;
    }
    pthread_mutex_unlock(&c->lock);
    return e;
}

static OMX_ERRORTYPE get_config(OMX_HANDLETYPE h, OMX_INDEXTYPE index, OMX_PTR data) {
    struct comp *c = COMP(h);
    if (index != OMX_IndexConfigCommonOutputCrop) return OMX_ErrorUnsupportedIndex;
    OMX_CONFIG_RECTTYPE *r = data;
    if (r->nPortIndex != 1) return OMX_ErrorBadPortIndex;
    pthread_mutex_lock(&c->lock);
    r->nLeft = 0; r->nTop = 0;
    r->nWidth = c->port[1].def.format.video.nFrameWidth;
    r->nHeight = c->port[1].def.format.video.nFrameHeight;
    pthread_mutex_unlock(&c->lock);
    return OMX_ErrorNone;
}

static OMX_ERRORTYPE set_config(OMX_HANDLETYPE h, OMX_INDEXTYPE index, OMX_PTR data) {
    (void)h; (void)index; (void)data;
    return OMX_ErrorUnsupportedIndex;
}

static OMX_ERRORTYPE get_extension_index(OMX_HANDLETYPE h, OMX_STRING name, OMX_INDEXTYPE *index) {
    (void)h; (void)name; (void)index;
    return OMX_ErrorUnsupportedIndex;
}

static OMX_ERRORTYPE get_state(OMX_HANDLETYPE h, OMX_STATETYPE *state) {
    struct comp *c = COMP(h);
    pthread_mutex_lock(&c->lock);
    *state = c->state;
    pthread_mutex_unlock(&c->lock);
    return OMX_ErrorNone;
}

static OMX_ERRORTYPE tunnel_request(OMX_HANDLETYPE h, OMX_U32 port, OMX_HANDLETYPE peer, OMX_U32 peer_port, OMX_PTR setup) {
    (void)h; (void)port; (void)peer; (void)peer_port; (void)setup;
    return OMX_ErrorNotImplemented;
}

static OMX_ERRORTYPE add_buffer(struct comp *c, OMX_BUFFERHEADERTYPE **out, OMX_U32 port, OMX_PTR app, OMX_U32 size,
                                OMX_U8 *data, int owned) {
    if (port > 1) return OMX_ErrorBadPortIndex;
    struct port *p = &c->port[port];
    if (p->count >= MAX_BUFFERS) return OMX_ErrorInsufficientResources;
    OMX_BUFFERHEADERTYPE *b = malloc(sizeof *b);
    if (!b) return OMX_ErrorInsufficientResources;
    init_header(b, sizeof *b);
    b->pBuffer = data;
    b->nAllocLen = size;
    b->pAppPrivate = app;
    b->nInputPortIndex = port;
    b->nOutputPortIndex = port;
    p->all[p->count] = b;
    p->owned_memory[p->count] = (unsigned char)owned;
    p->count++;
    *out = b;
    pthread_cond_signal(&c->wake);
    return OMX_ErrorNone;
}

static OMX_ERRORTYPE use_buffer(OMX_HANDLETYPE h, OMX_BUFFERHEADERTYPE **out, OMX_U32 port, OMX_PTR app, OMX_U32 size,
                                OMX_U8 *data) {
    struct comp *c = COMP(h);
    pthread_mutex_lock(&c->lock);
    OMX_ERRORTYPE e = add_buffer(c, out, port, app, size, data, 0);
    pthread_mutex_unlock(&c->lock);
    return e;
}

static OMX_ERRORTYPE allocate_buffer(OMX_HANDLETYPE h, OMX_BUFFERHEADERTYPE **out, OMX_U32 port, OMX_PTR app, OMX_U32 size) {
    struct comp *c = COMP(h);
    OMX_U8 *data = malloc(size ? size : 1);
    if (!data) return OMX_ErrorInsufficientResources;
    pthread_mutex_lock(&c->lock);
    OMX_ERRORTYPE e = add_buffer(c, out, port, app, size, data, 1);
    pthread_mutex_unlock(&c->lock);
    if (e != OMX_ErrorNone) free(data);
    return e;
}

static OMX_ERRORTYPE free_buffer(OMX_HANDLETYPE h, OMX_U32 port, OMX_BUFFERHEADERTYPE *b) {
    struct comp *c = COMP(h);
    if (port > 1) return OMX_ErrorBadPortIndex;
    pthread_mutex_lock(&c->lock);
    struct port *p = &c->port[port];
    OMX_ERRORTYPE e = OMX_ErrorBadParameter;
    for (int i = 0; i < p->count; i++) {
        if (p->all[i] != b) continue;
        for (int k = 0; k < p->queued; k++) {
            if (p->queue[k] != b) continue;
            memmove(p->queue + k, p->queue + k + 1, (size_t)(p->queued - k - 1) * sizeof p->queue[0]);
            p->queued--;
            break;
        }
        if (p->owned_memory[i]) free(b->pBuffer);
        free(b);
        p->all[i] = p->all[p->count - 1];
        p->owned_memory[i] = p->owned_memory[p->count - 1];
        p->count--;
        p->def.bPopulated = OMX_FALSE;
        e = OMX_ErrorNone;
        break;
    }
    pthread_cond_signal(&c->wake);
    pthread_mutex_unlock(&c->lock);
    return e;
}

static OMX_ERRORTYPE queue_buffer(OMX_HANDLETYPE h, int port, OMX_BUFFERHEADERTYPE *b) {
    struct comp *c = COMP(h);
    pthread_mutex_lock(&c->lock);
    struct port *p = &c->port[port];
    if (p->queued >= MAX_BUFFERS) { pthread_mutex_unlock(&c->lock); return OMX_ErrorInsufficientResources; }
    p->queue[p->queued++] = b;
    pthread_cond_signal(&c->wake);
    pthread_mutex_unlock(&c->lock);
    return OMX_ErrorNone;
}
static OMX_ERRORTYPE empty_this_buffer(OMX_HANDLETYPE h, OMX_BUFFERHEADERTYPE *b) { return queue_buffer(h, 0, b); }
static OMX_ERRORTYPE fill_this_buffer(OMX_HANDLETYPE h, OMX_BUFFERHEADERTYPE *b) { return queue_buffer(h, 1, b); }

static OMX_ERRORTYPE set_callbacks(OMX_HANDLETYPE h, OMX_CALLBACKTYPE *cb, OMX_PTR app) {
    struct comp *c = COMP(h);
    pthread_mutex_lock(&c->lock);
    c->callbacks = *cb;
    c->app = app;
    pthread_mutex_unlock(&c->lock);
    return OMX_ErrorNone;
}

static OMX_ERRORTYPE use_egl_image(OMX_HANDLETYPE h, OMX_BUFFERHEADERTYPE **out, OMX_U32 port, OMX_PTR app, void *image) {
    (void)h; (void)out; (void)port; (void)app; (void)image;
    return OMX_ErrorNotImplemented;
}

static OMX_ERRORTYPE role_enum(OMX_HANDLETYPE h, OMX_U8 *role, OMX_U32 index) {
    struct comp *c = COMP(h);
    if (index) return OMX_ErrorNoMore;
    strcpy((char *)role, c->kind->role);
    return OMX_ErrorNone;
}

static void destroy_comp(struct comp *c) {
    pthread_mutex_lock(&c->lock);
    c->quit = 1;
    pthread_cond_signal(&c->wake);
    pthread_mutex_unlock(&c->lock);
    pthread_join(c->worker, NULL);
    close_session(c);
    for (int i = 0; i < 2; i++) {
        struct port *p = &c->port[i];
        for (int k = 0; k < p->count; k++) {
            if (p->owned_memory[k]) free(p->all[k]->pBuffer);
            free(p->all[k]);
        }
    }
    free(c->csd);
    free(c->pending);
    pthread_cond_destroy(&c->wake);
    pthread_mutex_destroy(&c->lock);
    free(c);
}

static OMX_ERRORTYPE deinit(OMX_HANDLETYPE h) {
    (void)h;  /* the plugin's destroyComponentInstance frees the component */
    return OMX_ErrorNone;
}

static struct comp *make_comp(const struct kind *k, const OMX_CALLBACKTYPE *cb, OMX_PTR app) {
    struct comp *c = calloc(1, sizeof *c);
    if (!c) return NULL;
    c->kind = k;
    c->callbacks = *cb;
    c->app = app;
    c->fd = -1;
    c->state = c->target = OMX_StateLoaded;
    for (int i = 0; i < 2; i++) {
        OMX_PARAM_PORTDEFINITIONTYPE *d = &c->port[i].def;
        init_header(d, sizeof *d);
        d->nPortIndex = (OMX_U32)i;
        d->eDir = i == 0 ? OMX_DirInput : OMX_DirOutput;
        d->nBufferCountMin = d->nBufferCountActual = i == 0 ? IN_BUFFERS : OUT_BUFFERS;
        d->bEnabled = OMX_TRUE;
        d->eDomain = OMX_PortDomainVideo;
        d->format.video.cMIMEType = i == 0 ? (OMX_STRING)k->mime : (OMX_STRING)"video/raw";
        d->format.video.eCompressionFormat = i == 0 ? k->coding : OMX_VIDEO_CodingUnused;
        d->format.video.eColorFormat = i == 0 ? OMX_COLOR_FormatUnused : OMX_COLOR_FormatYUV420Planar;
        d->nBufferAlignment = 1;
    }
    c->port[0].def.nBufferSize = IN_BUFFER_SIZE;
    set_output_size(c, DEFAULT_WIDTH, DEFAULT_HEIGHT);
    OMX_COMPONENTTYPE *h = &c->handle;
    init_header(h, sizeof *h);
    h->pComponentPrivate = c;
    h->GetComponentVersion = get_version;
    h->SendCommand = send_command;
    h->GetParameter = get_parameter;
    h->SetParameter = set_parameter;
    h->GetConfig = get_config;
    h->SetConfig = set_config;
    h->GetExtensionIndex = get_extension_index;
    h->GetState = get_state;
    h->ComponentTunnelRequest = tunnel_request;
    h->UseBuffer = use_buffer;
    h->AllocateBuffer = allocate_buffer;
    h->FreeBuffer = free_buffer;
    h->EmptyThisBuffer = empty_this_buffer;
    h->FillThisBuffer = fill_this_buffer;
    h->SetCallbacks = set_callbacks;
    h->ComponentDeInit = deinit;
    h->UseEGLImage = use_egl_image;
    h->ComponentRoleEnum = role_enum;
    pthread_mutex_init(&c->lock, NULL);
    pthread_cond_init(&c->wake, NULL);
    if (pthread_create(&c->worker, NULL, worker_main, c) != 0) {
        pthread_cond_destroy(&c->wake);
        pthread_mutex_destroy(&c->lock);
        free(c);
        return NULL;
    }
    return c;
}

/* ---- the firmware's own software decoder, made when the host program is not there ----
 * SoftOMXPlugin's way: createSoftOMXComponent() of libstagefright_soft_<x>.so returns a SoftOMXComponent (a RefBase at
 * offset 0) whose OMX_COMPONENTTYPE is already filled in; the plugin holds one strong reference and drops it on destroy. */
struct soft {
    OMX_COMPONENTTYPE *component;
    void *object, *library;
};
static struct soft softs[32];
static pthread_mutex_t softs_lock = PTHREAD_MUTEX_INITIALIZER;

static OMX_ERRORTYPE make_soft(const struct kind *k, const OMX_CALLBACKTYPE *cb, OMX_PTR app, OMX_COMPONENTTYPE **out) {
    void *lib = dlopen(k->soft_library, RTLD_NOW);
    if (!lib) { LOGW("%s: no host decoder and no %s", k->name, k->soft_library); return OMX_ErrorComponentNotFound; }
    void *(*create)(const char *, const OMX_CALLBACKTYPE *, OMX_PTR, OMX_COMPONENTTYPE **) =
        (void *(*)(const char *, const OMX_CALLBACKTYPE *, OMX_PTR, OMX_COMPONENTTYPE **))dlsym(lib,
            "_Z22createSoftOMXComponentPKcPK16OMX_CALLBACKTYPEPvPP17OMX_COMPONENTTYPE");
    void (*inc_strong)(void *, const void *) =
        (void (*)(void *, const void *))dlsym(RTLD_DEFAULT, "_ZNK7android7RefBase9incStrongEPKv");
    if (!create || !inc_strong) { dlclose(lib); return OMX_ErrorComponentNotFound; }
    OMX_COMPONENTTYPE *component = NULL;
    void *object = create(k->name, cb, app, &component);
    if (!object || !component) { dlclose(lib); return OMX_ErrorUndefined; }
    inc_strong(object, softs);
    pthread_mutex_lock(&softs_lock);
    for (unsigned i = 0; i < sizeof softs / sizeof softs[0]; i++) {
        if (softs[i].component) continue;
        softs[i].component = component; softs[i].object = object; softs[i].library = lib;
        break;
    }
    pthread_mutex_unlock(&softs_lock);
    *out = component;
    LOGI("%s: no host decoder, using the firmware's %s", k->name, k->soft_library);
    return OMX_ErrorNone;
}

static int destroy_soft(OMX_COMPONENTTYPE *component) {
    struct soft s = { 0 };
    pthread_mutex_lock(&softs_lock);
    for (unsigned i = 0; i < sizeof softs / sizeof softs[0]; i++) {
        if (softs[i].component != component) continue;
        s = softs[i];
        memset(&softs[i], 0, sizeof softs[i]);
        break;
    }
    pthread_mutex_unlock(&softs_lock);
    if (!s.component) return 0;
    void (*prepare)(void *) = (void (*)(void *))dlsym(RTLD_DEFAULT, "_ZN7android16SoftOMXComponent21prepareForDestructionEv");
    void (*dec_strong)(void *, const void *) =
        (void (*)(void *, const void *))dlsym(RTLD_DEFAULT, "_ZNK7android7RefBase9decStrongEPKv");
    if (prepare) prepare(s.object);
    if (dec_strong) dec_strong(s.object, softs);
    /* the library stays loaded: a looper thread of the component may still be on its way out */
    return 1;
}

/* ---- the plugin: OMXPluginBase's vtable, by hand ----
 * class OMXPluginBase { virtual ~OMXPluginBase(); virtual makeComponentInstance(); virtual destroyComponentInstance();
 * virtual enumerateComponents(); virtual getRolesOfComponent(); }  (the same from Android 2.3 to 6.0) */
struct plugin { const void *const *vtable; };

static const struct kind *find_kind(const char *name) {
    for (unsigned i = 0; i < NKINDS; i++) if (!strcmp(name, KINDS[i].name)) return &KINDS[i];
    return NULL;
}

static int host_available(void) {
    int fd = host_connect();
    if (fd < 0) return 0;
    close(fd);  /* the host program reads no open request and ends that session */
    return 1;
}

static void *plugin_dtor(struct plugin *self) { return self; }

static OMX_ERRORTYPE plugin_make(struct plugin *self, const char *name, const OMX_CALLBACKTYPE *cb, OMX_PTR app,
                                 OMX_COMPONENTTYPE **out) {
    (void)self;
    const struct kind *k = find_kind(name);
    if (!k) return OMX_ErrorInvalidComponentName;
    if (!host_available()) return make_soft(k, cb, app, out);
    struct comp *c = make_comp(k, cb, app);
    if (!c) return OMX_ErrorInsufficientResources;
    *out = &c->handle;
    return OMX_ErrorNone;
}

static OMX_ERRORTYPE plugin_destroy(struct plugin *self, OMX_COMPONENTTYPE *component) {
    (void)self;
    if (destroy_soft(component)) return OMX_ErrorNone;
    destroy_comp(COMP(component));
    return OMX_ErrorNone;
}

/* Set when the plugin is made. Without the host program only AOSP's name is offered, so Samsung's own software decoder
 * keeps its name (and the High profile it decodes where AOSP's 4.x decoder does not). */
static unsigned offered_kinds = 1;

static OMX_ERRORTYPE plugin_enumerate(struct plugin *self, OMX_STRING name, size_t size, OMX_U32 index) {
    (void)self;
    if (index >= offered_kinds) return OMX_ErrorNoMore;
    if (strlen(KINDS[index].name) >= size) return OMX_ErrorUndefined;
    strcpy(name, KINDS[index].name);
    return OMX_ErrorNone;
}

/* roles is an android::Vector<android::String8>: cleared and filled through libutils' exported VectorImpl/String8 */
static OMX_ERRORTYPE plugin_roles(struct plugin *self, const char *name, void *roles) {
    (void)self;
    const struct kind *k = find_kind(name);
    if (!k) return OMX_ErrorInvalidComponentName;
    void (*clear)(void *) = (void (*)(void *))dlsym(RTLD_DEFAULT, "_ZN7android10VectorImpl5clearEv");
    long (*add)(void *, const void *) = (long (*)(void *, const void *))dlsym(RTLD_DEFAULT, "_ZN7android10VectorImpl3addEPKv");
    void (*string8)(void *, const char *) = (void (*)(void *, const char *))dlsym(RTLD_DEFAULT, "_ZN7android7String8C1EPKc");
    void (*string8_dtor)(void *) = (void (*)(void *))dlsym(RTLD_DEFAULT, "_ZN7android7String8D1Ev");
    if (!clear || !add || !string8 || !string8_dtor) return OMX_ErrorUndefined;
    clear(roles);
    void *role[4] = { 0 };  /* String8: one pointer */
    string8(role, k->role);
    add(roles, role);
    string8_dtor(role);
    return OMX_ErrorNone;
}

static const void *const plugin_vtable[] = {
    (const void *)plugin_dtor, (const void *)plugin_dtor, (const void *)plugin_make, (const void *)plugin_destroy,
    (const void *)plugin_enumerate, (const void *)plugin_roles,
};
static struct plugin the_plugin = { plugin_vtable };

/* ---- the renderer ----
 * The mediaserver runs with ro.kernel.qemu=1 (GuestVm gives it the emulator's audio output). Stagefright's SoftwareRenderer,
 * which shows the frames of a software decoder such as this one, reads that property too: on an emulator it converts each
 * frame to RGB565 pixel by pixel in C (ColorConverter), which in the guest costs more than a core for 1080p and drops frames;
 * on a phone it copies the planes into a YV12 buffer that the screen composes. libstagefright's own calls of property_get
 * are sent through here, and "ro.kernel.qemu" is answered as unset for them; nothing else in the process changes. */
typedef int (*property_get_fn)(const char *key, char *value, const char *default_value);
static property_get_fn real_property_get;

static int stagefright_property_get(const char *key, char *value, const char *default_value) {
    if (key && !strcmp(key, "ro.kernel.qemu")) {
        if (!default_value) { value[0] = 0; return 0; }
        size_t n = strlen(default_value);
        if (n > 91) n = 91;  /* PROPERTY_VALUE_MAX - 1 */
        memcpy(value, default_value, n);
        value[n] = 0;
        return (int)n;
    }
    return real_property_get(key, value, default_value);
}

static uintptr_t library_base(const char *suffix) {
    FILE *maps = fopen("/proc/self/maps", "r");
    if (!maps) return 0;
    char line[512];
    uintptr_t base = 0;
    size_t sl = strlen(suffix);
    while (fgets(line, sizeof line, maps)) {
        size_t n = strlen(line);
        while (n && (line[n - 1] == '\n' || line[n - 1] == ' ')) line[--n] = 0;
        if (n < sl || strcmp(line + n - sl, suffix)) continue;
        unsigned long start, offset;
        if (sscanf(line, "%lx-%*lx %*s %lx", &start, &offset) == 2 && offset == 0) { base = start; break; }
    }
    fclose(maps);
    return base;
}

static void hook_renderer(void) {
    uintptr_t base = library_base("/libstagefright.so");
    if (!base) { LOGE("renderer: libstagefright.so is not loaded"); return; }
    const Elf32_Ehdr *eh = (const Elf32_Ehdr *)base;
    if (memcmp(eh->e_ident, ELFMAG, SELFMAG) || eh->e_ident[EI_CLASS] != ELFCLASS32) return;
    const Elf32_Phdr *ph = (const Elf32_Phdr *)(base + eh->e_phoff);
    uintptr_t bias = 0;
    const Elf32_Dyn *dyn = NULL;
    int have_bias = 0;
    for (int i = 0; i < eh->e_phnum; i++) {
        if (ph[i].p_type == PT_LOAD && !have_bias) { bias = base - (ph[i].p_vaddr & ~0xfffu); have_bias = 1; }
    }
    for (int i = 0; i < eh->e_phnum; i++) if (ph[i].p_type == PT_DYNAMIC) dyn = (const Elf32_Dyn *)(bias + ph[i].p_vaddr);
    if (!dyn) return;
    const Elf32_Rel *rel = NULL;
    size_t rel_size = 0;
    const Elf32_Sym *symtab = NULL;
    const char *strtab = NULL;
    for (; dyn->d_tag != DT_NULL; dyn++) {
        if (dyn->d_tag == DT_JMPREL) rel = (const Elf32_Rel *)(bias + dyn->d_un.d_ptr);
        else if (dyn->d_tag == DT_PLTRELSZ) rel_size = dyn->d_un.d_val;
        else if (dyn->d_tag == DT_SYMTAB) symtab = (const Elf32_Sym *)(bias + dyn->d_un.d_ptr);
        else if (dyn->d_tag == DT_STRTAB) strtab = (const char *)(bias + dyn->d_un.d_ptr);
    }
    if (!rel || !symtab || !strtab) return;
    for (size_t i = 0; i < rel_size / sizeof *rel; i++) {
        if (ELF32_R_TYPE(rel[i].r_info) != R_ARM_JUMP_SLOT) continue;
        if (strcmp(strtab + symtab[ELF32_R_SYM(rel[i].r_info)].st_name, "property_get")) continue;
        void **slot = (void **)(bias + rel[i].r_offset);
        uintptr_t page = (uintptr_t)slot & ~(uintptr_t)0xfff;
        if (mprotect((void *)page, 0x1000, PROT_READ | PROT_WRITE)) { LOGE("renderer: GOT not writable (%d)", errno); return; }
        if (*slot != (void *)stagefright_property_get) {
            real_property_get = (property_get_fn)*slot;
            *slot = (void *)stagefright_property_get;
        }
        LOGI("renderer: frames are shown as YV12, not converted to RGB565");
        return;
    }
}

EXPORT void *createOMXPlugin(void) {
    int ready = host_available();
    offered_kinds = ready ? NKINDS : 1;
    if (ready) hook_renderer();
    LOGI("OneAEmu hardware video decoder plugin loaded (host program %s)", ready ? "ready" : "not running");
    return &the_plugin;
}
/* Android 2.x looked the factory up by its C++ name */
EXPORT void *_ZN7android15createOMXPluginEv(void) { return createOMXPlugin(); }
