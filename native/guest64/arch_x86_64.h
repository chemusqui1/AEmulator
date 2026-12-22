// x86_64 host support layer for native/guest64/<api>/run64.c.
// Keeps all run64.c logic and shared headers speaking canonical Linux aarch64 syscall numbers
// and O_DIRECTORY/O_NOFOLLOW flags internally, translating at the host syscall, seccomp-BPF,
// and SIGSYS ucontext boundaries. Zero impact on aarch64 builds.
#pragma once

#ifdef __x86_64__

#define HOST_ELF_MACHINE 62u
#define XL64_ELF_MACHINE 183u
#define HOST_AUDIT_ARCH  0xC000003Eu
#define UC_SIGMASK_OFF   296
#define AEMU_TRAMP_NR(n) aemu_nr_to_x86(n)

extern long sc_host(long nr, long a, long b, long c, long d, long e, long f);
extern void rt_sigreturn_tramp(void);

// Linux x86_64 <-> aarch64 O_DIRECTORY (0200000 <-> 040000) and O_NOFOLLOW (0400000 <-> 0100000) swap.
// Also maps O_DIRECT (040000 <-> 0200000) and O_LARGEFILE (0100000 <-> 0400000); involution.
static inline long aemu_oflags_swap(long f) {
    long out = f & ~(040000L | 0100000L | 0200000L | 0400000L);
    if (f & 0200000L) out |= 040000L;
    if (f & 040000L)  out |= 0200000L;
    if (f & 0400000L) out |= 0100000L;
    if (f & 0100000L) out |= 0400000L;
    return out;
}

// Canonical Linux aarch64 syscall number -> Linux x86_64 host syscall number.
static inline long aemu_nr_to_x86(long nr) {
    switch (nr) {
    case 5:   return 188; // setxattr
    case 6:   return 189; // lsetxattr
    case 7:   return 190; // fsetxattr
    case 8:   return 191; // getxattr
    case 9:   return 192; // lgetxattr
    case 10:  return 193; // fgetxattr
    case 11:  return 194; // listxattr
    case 12:  return 195; // llistxattr
    case 13:  return 196; // flistxattr
    case 14:  return 197; // removexattr
    case 15:  return 198; // lremovexattr
    case 16:  return 199; // fremovexattr
    case 17:  return 79;  // getcwd
    case 19:  return 290; // eventfd2
    case 21:  return 233; // epoll_ctl
    case 22:  return 281; // epoll_pwait
    case 23:  return 32;  // dup
    case 24:  return 292; // dup3
    case 25:  return 72;  // fcntl
    case 27:  return 254; // inotify_add_watch
    case 29:  return 16;  // ioctl
    case 33:  return 259; // mknodat
    case 34:  return 258; // mkdirat
    case 35:  return 263; // unlinkat
    case 36:  return 266; // symlinkat
    case 37:  return 265; // linkat
    case 38:  return 264; // renameat
    case 39:  return 166; // umount2
    case 40:  return 165; // mount
    case 43:  return 137; // statfs
    case 45:  return 76;  // truncate
    case 46:  return 77;  // ftruncate
    case 48:  return 269; // faccessat
    case 49:  return 80;  // chdir
    case 50:  return 81;  // fchdir
    case 51:  return 161; // chroot
    case 52:  return 91;  // fchmod
    case 53:  return 268; // fchmodat
    case 54:  return 260; // fchownat
    case 55:  return 93;  // fchown
    case 56:  return 257; // openat
    case 57:  return 3;   // close
    case 61:  return 217; // getdents64
    case 62:  return 8;   // lseek
    case 63:  return 0;   // read
    case 64:  return 1;   // write
    case 66:  return 20;  // writev
    case 67:  return 17;  // pread64
    case 68:  return 18;  // pwrite64
    case 73:  return 271; // ppoll
    case 78:  return 267; // readlinkat
    case 79:  return 262; // newfstatat
    case 80:  return 5;   // fstat
    case 85:  return 283; // timerfd_create
    case 88:  return 280; // utimensat
    case 90:  return 125; // capget
    case 91:  return 126; // capset
    case 92:  return 135; // personality
    case 93:  return 60;  // exit
    case 94:  return 231; // exit_group
    case 97:  return 272; // unshare
    case 98:  return 202; // futex
    case 101: return 35;  // nanosleep
    case 107: return 222; // timer_create
    case 113: return 228; // clock_gettime
    case 119: return 144; // sched_setscheduler
    case 124: return 24;  // sched_yield
    case 132: return 131; // sigaltstack
    case 134: return 13;  // rt_sigaction
    case 135: return 14;  // rt_sigprocmask
    case 139: return 15;  // rt_sigreturn
    case 142: return 169; // reboot
    case 143: return 114; // setregid
    case 144: return 106; // setgid
    case 145: return 113; // setreuid
    case 146: return 105; // setuid
    case 147: return 117; // setresuid
    case 148: return 118; // getresuid
    case 149: return 119; // setresgid
    case 150: return 120; // getresgid
    case 151: return 122; // setfsuid
    case 152: return 123; // setfsgid
    case 158: return 115; // getgroups
    case 159: return 116; // setgroups
    case 160: return 63;  // uname
    case 164: return 160; // setrlimit
    case 166: return 95;  // umask
    case 167: return 157; // prctl
    case 168: return 309; // getcpu
    case 172: return 39;  // getpid
    case 173: return 110; // getppid
    case 174: return 102; // getuid
    case 175: return 107; // geteuid
    case 176: return 104; // getgid
    case 177: return 108; // getegid
    case 178: return 186; // gettid
    case 179: return 99;  // sysinfo
    case 198: return 41;  // socket
    case 199: return 53;  // socketpair
    case 200: return 49;  // bind
    case 201: return 50;  // listen
    case 203: return 42;  // connect
    case 204: return 51;  // getsockname
    case 205: return 52;  // getpeername
    case 206: return 44;  // sendto
    case 207: return 45;  // recvfrom
    case 208: return 54;  // setsockopt
    case 209: return 55;  // getsockopt
    case 210: return 48;  // shutdown
    case 211: return 46;  // sendmsg
    case 212: return 47;  // recvmsg
    case 214: return 12;  // brk
    case 215: return 11;  // munmap
    case 220: return 56;  // clone
    case 221: return 59;  // execve
    case 222: return 9;   // mmap
    case 226: return 10;  // mprotect
    case 228: return 149; // mlock
    case 230: return 151; // mlockall
    case 232: return 27;  // mincore
    case 233: return 28;  // madvise
    case 260: return 61;  // wait4
    case 261: return 302; // prlimit64
    case 268: return 308; // setns
    case 270: return 310; // process_vm_readv
    case 276: return 316; // renameat2
    case 277: return 317; // seccomp
    case 278: return 318; // getrandom
    case 279: return 319; // memfd_create
    case 280: return 321; // bpf
    case 281: return 322; // execveat
    case 282: return 323; // userfaultfd
    case 283: return 324; // membarrier
    case 284: return 325; // mlock2
    case 291: return 332; // statx
    case 434: return 434; // pidfd_open
    case 435: return 435; // clone3
    case 436: return 436; // close_range
    case 439: return 439; // faccessat2
    case 452: return 452; // fchmodat2
    default:  return -1;
    }
}

// Host x86_64 syscall -> canonical Linux aarch64 syscall (returns -1 if unhandled directly).
// Translates legacy non-*at x86_64 syscalls into their *at canonical equivalents.
static inline long aemu_x86_to_canon(long xnr, const long ha[6], long ca[6], long ts_buf[4]) {
    for (int i = 0; i < 6; i++) ca[i] = ha[i];
    switch (xnr) {
    // Legacy x86_64 non-*at syscalls -> canonical *at
    case 2:   ca[0] = -100; ca[1] = ha[0]; ca[2] = aemu_oflags_swap(ha[1]); ca[3] = ha[2]; return 56;  // open -> openat
    case 4:   ca[0] = -100; ca[1] = ha[0]; ca[2] = ha[1]; ca[3] = 0; return 79;                        // stat -> newfstatat
    case 6:   ca[0] = -100; ca[1] = ha[0]; ca[2] = ha[1]; ca[3] = 0x100; return 79;                    // lstat -> newfstatat(NOFOLLOW)
    case 21:  ca[0] = -100; ca[1] = ha[0]; ca[2] = ha[1]; ca[3] = 0; return 48;                        // access -> faccessat
    case 33:  ca[0] = ha[0]; ca[1] = ha[1]; ca[2] = 0; return 24;                                      // dup2 -> dup3 (old==new handled by caller)
    case 82:  ca[0] = -100; ca[1] = ha[0]; ca[2] = -100; ca[3] = ha[1]; return 38;                     // rename -> renameat
    case 83:  ca[0] = -100; ca[1] = ha[0]; ca[2] = ha[1]; return 34;                                   // mkdir -> mkdirat
    case 84:  ca[0] = -100; ca[1] = ha[0]; ca[2] = 0x200 /*AT_REMOVEDIR*/; return 35;                  // rmdir -> unlinkat
    case 85:  ca[0] = -100; ca[1] = ha[0]; ca[2] = 01101 /*WRONLY|CREAT|TRUNC*/; ca[3] = ha[1]; return 56; // creat -> openat
    case 86:  ca[0] = -100; ca[1] = ha[0]; ca[2] = -100; ca[3] = ha[1]; ca[4] = 0; return 37;          // link -> linkat
    case 87:  ca[0] = -100; ca[1] = ha[0]; ca[2] = 0; return 35;                                       // unlink -> unlinkat
    case 88:  ca[0] = ha[0]; ca[1] = -100; ca[2] = ha[1]; return 36;                                   // symlink -> symlinkat
    case 89:  ca[0] = -100; ca[1] = ha[0]; ca[2] = ha[1]; ca[3] = ha[2]; return 78;                    // readlink -> readlinkat
    case 90:  ca[0] = -100; ca[1] = ha[0]; ca[2] = ha[1]; ca[3] = 0; return 53;                        // chmod -> fchmodat
    case 92:  ca[0] = -100; ca[1] = ha[0]; ca[2] = ha[1]; ca[3] = ha[2]; ca[4] = 0; return 54;         // chown -> fchownat
    case 94:  ca[0] = -100; ca[1] = ha[0]; ca[2] = ha[1]; ca[3] = ha[2]; ca[4] = 0x100; return 54;     // lchown -> fchownat(NOFOLLOW)
    case 133: ca[0] = -100; ca[1] = ha[0]; ca[2] = ha[1]; ca[3] = ha[2]; return 33;                    // mknod -> mknodat
    case 235: { // utimes(path, tv[2]) -> utimensat(AT_FDCWD, path, ts[2], 0)
        ca[0] = -100; ca[1] = ha[0]; ca[3] = 0;
        if (ha[1]) {
            const long *tv = (const long *)ha[1];
            ts_buf[0] = tv[0]; ts_buf[1] = tv[1] * 1000L;
            ts_buf[2] = tv[2]; ts_buf[3] = tv[3] * 1000L;
            ca[2] = (long)ts_buf;
        } else {
            ca[2] = 0;
        }
        return 88;
    }
    // Standard x86_64 syscalls -> canonical aarch64
    case 0:   return 63;  // read
    case 1:   return 64;  // write
    case 3:   return 57;  // close
    case 5:   return 80;  // fstat
    case 8:   return 62;  // lseek
    case 9:   return 222; // mmap
    case 10:  return 226; // mprotect
    case 11:  return 215; // munmap
    case 13:  return 134; // rt_sigaction
    case 14:  return 135; // rt_sigprocmask
    case 15:  return 139; // rt_sigreturn
    case 16:  return 29;  // ioctl
    case 17:  return 67;  // pread64
    case 18:  return 68;  // pwrite64
    case 20:  return 66;  // writev
    case 24:  return 124; // sched_yield
    case 27:  return 232; // mincore
    case 28:  return 233; // madvise
    case 32:  return 23;  // dup
    case 35:  return 101; // nanosleep
    case 39:  return 172; // getpid
    case 41:  return 198; // socket
    case 42:  return 203; // connect
    case 44:  return 206; // sendto
    case 45:  return 207; // recvfrom
    case 46:  return 211; // sendmsg
    case 47:  return 212; // recvmsg
    case 48:  return 210; // shutdown
    case 49:  return 200; // bind
    case 50:  return 201; // listen
    case 51:  return 204; // getsockname
    case 52:  return 205; // getpeername
    case 53:  return 199; // socketpair
    case 54:  return 208; // setsockopt
    case 55:  return 209; // getsockopt
    case 56:  return 220; // clone
    case 59:  return 221; // execve
    case 60:  return 93;  // exit
    case 61:  return 260; // wait4
    case 63:  return 160; // uname
    case 72:  return 25;  // fcntl
    case 76:  return 45;  // truncate
    case 77:  return 46;  // ftruncate
    case 79:  return 17;  // getcwd
    case 80:  return 49;  // chdir
    case 81:  return 50;  // fchdir
    case 91:  return 52;  // fchmod
    case 93:  return 55;  // fchown
    case 95:  return 166; // umask
    case 99:  return 179; // sysinfo
    case 102: return 174; // getuid
    case 104: return 176; // getgid
    case 105: return 146; // setuid
    case 106: return 144; // setgid
    case 107: return 175; // geteuid
    case 108: return 177; // getegid
    case 110: return 173; // getppid
    case 113: return 145; // setreuid
    case 114: return 143; // setregid
    case 115: return 158; // getgroups
    case 116: return 159; // setgroups
    case 117: return 147; // setresuid
    case 118: return 148; // getresuid
    case 119: return 149; // setresgid
    case 120: return 150; // getresgid
    case 122: return 151; // setfsuid
    case 123: return 152; // setfsgid
    case 125: return 90;  // capget
    case 126: return 91;  // capset
    case 131: return 132; // sigaltstack
    case 135: return 92;  // personality
    case 137: return 43;  // statfs
    case 144: return 119; // sched_setscheduler
    case 149: return 228; // mlock
    case 151: return 230; // mlockall
    case 157: return 167; // prctl
    case 160: return 164; // setrlimit
    case 161: return 51;  // chroot
    case 165: return 40;  // mount
    case 166: return 39;  // umount2
    case 169: return 142; // reboot
    case 186: return 178; // gettid
    case 188: return 5;   // setxattr
    case 189: return 6;   // lsetxattr
    case 190: return 7;   // fsetxattr
    case 191: return 8;   // getxattr
    case 192: return 9;   // lgetxattr
    case 193: return 10;  // fgetxattr
    case 194: return 11;  // listxattr
    case 195: return 12;  // llistxattr
    case 196: return 13;  // flistxattr
    case 197: return 14;  // removexattr
    case 198: return 15;  // lremovexattr
    case 199: return 16;  // fremovexattr
    case 217: return 61;  // getdents64
    case 222: return 107; // timer_create
    case 228: return 113; // clock_gettime
    case 231: return 94;  // exit_group
    case 233: return 21;  // epoll_ctl
    case 254: return 27;  // inotify_add_watch
    case 257: ca[2] = aemu_oflags_swap(ha[2]); return 56; // openat
    case 258: return 34;  // mkdirat
    case 259: return 33;  // mknodat
    case 260: return 54;  // fchownat
    case 262: return 79;  // newfstatat
    case 263: return 35;  // unlinkat
    case 264: return 38;  // renameat
    case 265: return 37;  // linkat
    case 266: return 36;  // symlinkat
    case 267: return 78;  // readlinkat
    case 268: return 53;  // fchmodat
    case 269: return 48;  // faccessat
    case 271: return 73;  // ppoll
    case 272: return 97;  // unshare
    case 280: return 88;  // utimensat
    case 283: return 85;  // timerfd_create
    case 290: return 19;  // eventfd2
    case 292: return 24;  // dup3
    case 302: return 261; // prlimit64
    case 308: return 268; // setns
    case 309: return 168; // getcpu
    case 310: return 270; // process_vm_readv
    case 316: return 276; // renameat2
    case 317: return 277; // seccomp
    case 318: return 278; // getrandom
    case 319: return 279; // memfd_create
    case 321: return 280; // bpf
    case 322: return 281; // execveat
    case 323: return 282; // userfaultfd
    case 324: return 283; // membarrier
    case 325: return 284; // mlock2
    case 332: return 291; // statx
    case 434: return 434; // pidfd_open
    case 435: return 435; // clone3
    case 436: return 436; // close_range
    case 439: return 439; // faccessat2
    case 452: return 452; // fchmodat2
    default:  return -1;
    }
}

static inline long sc(long canon_nr, long a, long b, long c, long d, long e, long f) {
    long xnr = aemu_nr_to_x86(canon_nr);
    if (xnr < 0) return -38; // -ENOSYS
    if (canon_nr == 56) {
        c = aemu_oflags_swap(c);
    } else if (canon_nr == 134 && b != 0) {
        // Linux x86_64 rt_sigaction requires SA_RESTORER (0x04000000) with a valid rt_sigreturn trampoline.
        struct { void *h; unsigned long flags; void *restorer; unsigned long mask; } ksa;
        const unsigned char *src = (const unsigned char *)b;
        unsigned char *dst = (unsigned char *)&ksa;
        for (unsigned long i = 0; i < sizeof ksa; i++) dst[i] = src[i];
        if ((unsigned long)ksa.h > 1UL && (!(ksa.flags & 0x04000000UL) || !ksa.restorer)) {
            ksa.flags |= 0x04000000UL;
            ksa.restorer = (void *)rt_sigreturn_tramp;
        }
        return sc_host(xnr, a, (long)&ksa, c, d, e, f);
    }
    return sc_host(xnr, a, b, c, d, e, f);
}

static const unsigned short aemu_x86_legacy_nrs[] = {
    2,   // open
    4,   // stat
    6,   // lstat
    21,  // access
    33,  // dup2
    82,  // rename
    83,  // mkdir
    84,  // rmdir
    85,  // creat
    86,  // link
    87,  // unlink
    88,  // symlink
    89,  // readlink
    90,  // chmod
    92,  // chown
    94,  // lchown
    133, // mknod
    235, // utimes
};

#else // __aarch64__

#define HOST_ELF_MACHINE 183u
#define XL64_ELF_MACHINE 62u
#define HOST_AUDIT_ARCH  0xC00000B7u
#define UC_SIGMASK_OFF   40
#define AEMU_TRAMP_NR(n) (n)

long sc(long nr, long a, long b, long c, long d, long e, long f);

#endif
