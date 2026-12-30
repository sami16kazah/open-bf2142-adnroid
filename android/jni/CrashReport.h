// What a native crash writes at the end of the game's log: the signal, the thread, what Android says about it (a damaged
// heap is found long after the mistake, and only Android's own message names it), the memory the bad address is in, the
// registers, the stack, and then what the other threads were doing. No adb: this is all that ever leaves a phone.
// Nothing here allocates: the heap may be what is broken. One thread reports, others that crash meanwhile wait.
// Both ports have this file (open-bf2-android, open-bf2142-adnroid). Test: tools/test_crash_report.sh
#pragma once
#include <atomic>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dlfcn.h>
#include <fcntl.h>
#include <initializer_list>
#include <signal.h>
#include <sys/syscall.h>
#include <ctime>
#include <ucontext.h>
#include <unistd.h>
#include <unwind.h>

namespace crashreport {

// ---- a stack, one line a frame (library + offset, symbolised against out/android/symbols). The crashed thread's lines
// start with two spaces and "#": the launcher and the inbox sort crashes by them. Other threads' have four.
struct Frames { int depth, most; const char* indent; };
inline _Unwind_Reason_Code frame(struct _Unwind_Context* context, void* arg)
{
    Frames* f = static_cast<Frames*>(arg);
    const uintptr_t pc = _Unwind_GetIP(context);
    if (!pc) return _URC_END_OF_STACK;
    Dl_info info {};
    if (dladdr(reinterpret_cast<void*>(pc), &info) && info.dli_fname) {
        const char* lib = strrchr(info.dli_fname, '/');
        dprintf(2, "%s#%02d pc %p %s+0x%lx %s\n", f->indent, f->depth, reinterpret_cast<void*>(pc), lib ? lib + 1 : info.dli_fname,
                static_cast<unsigned long>(pc - reinterpret_cast<uintptr_t>(info.dli_fbase)), info.dli_sname ? info.dli_sname : "");
    } else {
        dprintf(2, "%s#%02d pc %p\n", f->indent, f->depth, reinterpret_cast<void*>(pc));
    }
    return ++f->depth < f->most ? _URC_NO_REASON : _URC_END_OF_STACK;
}
inline void stack(int most = 48, const char* indent = "  ")
{
    Frames f {0, most, indent};
    _Unwind_Backtrace(frame, &f);
}

inline pid_t threadId() { return static_cast<pid_t>(syscall(SYS_gettid)); }
inline void threadName(pid_t id, char (&name)[32])
{
    char path[64];
    snprintf(path, sizeof path, "/proc/self/task/%d/comm", id);
    const int fd = open(path, O_RDONLY | O_CLOEXEC);
    const ssize_t n = fd < 0 ? 0 : read(fd, name, sizeof name - 1);
    if (fd >= 0) close(fd);
    name[n > 0 ? n : 0] = 0;
    for (char* c = name; *c; ++c) {
        if (*c == '\n') { *c = 0; break; }
        if (*c < ' ' || *c > '~') *c = '?';
    }
}

// ---- the process's memory map
struct Region { uintptr_t from, to; char rights[5]; char name[80]; };
// Calls visit(region) for each until it returns true. Only the reporting thread may be in here (static buffer).
template <class Visit> void eachRegion(Visit visit)
{
    static char buffer[8192];
    const int fd = open("/proc/self/maps", O_RDONLY | O_CLOEXEC);
    if (fd < 0) return;
    std::size_t have = 0;
    for (bool more = true, stop = false; !stop && (more || have);) {
        const ssize_t n = more ? read(fd, buffer + have, sizeof buffer - 1 - have) : 0;
        if (n > 0) have += static_cast<std::size_t>(n);
        else more = false;
        buffer[have] = 0;
        char* line = buffer;
        while (!stop) {
            char* end = strchr(line, '\n');
            if (!end) break;
            *end = 0;
            Region r {};
            char* at = nullptr;
            r.from = strtoull(line, &at, 16);
            if (*at == '-') r.to = strtoull(at + 1, &at, 16);
            if (*at == ' ' && strlen(at) > 5) {
                memcpy(r.rights, at + 1, 4);
                // offset, device and inode, then the name: a file's without its folders, or [something]
                const char* name = at + 5;
                for (int field = 0; field < 3; ++field) { while (*name == ' ') ++name; while (*name && *name != ' ') ++name; }
                while (*name == ' ') ++name;
                const char* slash = *name == '[' ? nullptr : strrchr(name, '/');
                snprintf(r.name, sizeof r.name, "%s", slash ? slash + 1 : *name ? name : "(no name)");
                stop = visit(r);
            }
            line = end + 1;
        }
        const std::size_t used = static_cast<std::size_t>(line - buffer);
        if (!used && (have == sizeof buffer - 1 || !more)) break;
        memmove(buffer, line, have - used);
        have -= used;
    }
    close(fd);
}
inline void where(const char* what, uintptr_t address)
{
#if defined(__aarch64__)
    address &= (uintptr_t(1) << 56) - 1;        // Android marks heap addresses in the top byte
#endif
    Region before {}, after {};
    bool in = false;
    eachRegion([&](const Region& r) {
        if (address >= r.to) { before = r; return false; }
        after = r;
        in = address >= r.from;
        return true;
    });
    if (in) {
        dprintf(2, "  %s is in %s (%s), 0x%lx after its start, 0x%lx before its end\n", what, after.name, after.rights,
                static_cast<unsigned long>(address - after.from), static_cast<unsigned long>(after.to - address));
    } else {
        dprintf(2, "  %s is in no memory of the game:", what);
        if (before.to) dprintf(2, " 0x%lx after the end of %s (%s)", static_cast<unsigned long>(address - before.to), before.name, before.rights);
        if (after.to) dprintf(2, "%s 0x%lx before %s (%s)", before.to ? "," : "", static_cast<unsigned long>(after.from - address), after.name, after.rights);
        dprintf(2, "\n");
    }
}
// Why Android itself ended the program ("Scudo ERROR: corrupted chunk header ..."): bionic keeps the text in a mapping
// of that name, behind two marks and its length. The first readable words in it are the message.
inline void abortMessage()
{
    eachRegion([](const Region& r) {
        if (!strstr(r.name, "abort message") || r.rights[0] != 'r') return false;
        const char* const all = reinterpret_cast<const char*>(r.from);
        const std::size_t size = r.to - r.from < 4096 ? r.to - r.from : 4096;
        for (std::size_t i = 0, run = 0; i < size; ++i) {
            const bool readable = all[i] >= ' ' && all[i] <= '~';
            if (readable) { ++run; continue; }
            if (run >= 6) {
                dprintf(2, "  Android says: %.*s\n", static_cast<int>(run < 600 ? run : 600), all + i - run);
                return true;
            }
            run = 0;
        }
        return false;
    });
}

inline void registers(void* context)
{
#if defined(__aarch64__)
    const auto& m = static_cast<ucontext_t*>(context)->uc_mcontext;
    dprintf(2, "  pc %016llx  lr %016llx  sp %016llx\n", static_cast<unsigned long long>(m.pc), static_cast<unsigned long long>(m.regs[30]),
            static_cast<unsigned long long>(m.sp));
    for (int i = 0; i < 30; i += 5)
        dprintf(2, "  x%-2d %016llx %016llx %016llx %016llx %016llx\n", i, static_cast<unsigned long long>(m.regs[i]),
                static_cast<unsigned long long>(m.regs[i + 1]), static_cast<unsigned long long>(m.regs[i + 2]),
                static_cast<unsigned long long>(m.regs[i + 3]), static_cast<unsigned long long>(m.regs[i + 4]));
#else
    (void)context;
#endif
}
inline uintptr_t stackPointer(void* context)
{
#if defined(__aarch64__)
    return static_cast<ucontext_t*>(context)->uc_mcontext.sp;
#elif defined(__x86_64__)
    return static_cast<uintptr_t>(static_cast<ucontext_t*>(context)->uc_mcontext.gregs[REG_RSP]);
#else
    (void)context;
    return 0;
#endif
}

// ---- the other threads: each is interrupted in turn and writes its own stack
constexpr int askSignal = SIGUSR2;
inline std::atomic<int> asked {0};             // the thread that may write now; negative while it does; 0 when done
inline void answer(int, siginfo_t*, void*)
{
    int me = threadId();
    if (!asked.compare_exchange_strong(me, -me)) return;       // too late, or not asked by a crash
    stack(24, "    ");
    asked.store(0);
}
inline long milliseconds()
{
    timespec t {};
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000L + t.tv_nsec / 1000000L;
}
inline void otherThreads(int most, long wait)
{
    struct sigaction action {};
    action.sa_sigaction = answer;
    action.sa_flags = SA_SIGINFO | SA_ONSTACK | SA_RESTART;
    sigaction(askSignal, &action, nullptr);
    const pid_t process = getpid(), self = threadId();
    const long until = milliseconds() + wait;
    const int fd = open("/proc/self/task", O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (fd < 0) return;
    dprintf(2, "  the other threads:\n");
    struct Entry { std::uint64_t inode; std::int64_t next; unsigned short size; unsigned char type; char name[1]; };        // linux_dirent64
    alignas(8) static char entries[4096];
    for (long n; (n = syscall(SYS_getdents64, fd, entries, sizeof entries)) > 0;)
        for (long at = 0; at < n;) {
            const Entry* const e = reinterpret_cast<const Entry*>(entries + at);
            at += e->size;
            const int id = atoi(e->name);
            if (id <= 0 || id == self) continue;
            if (most-- <= 0 || milliseconds() > until) {
                dprintf(2, "    (and more)\n");
                close(fd);
                return;
            }
            char name[32];
            threadName(id, name);
            dprintf(2, "    thread \"%s\" (%d)\n", name, id);
            asked.store(id);
            if (syscall(SYS_tgkill, process, id, askSignal) != 0) { asked.store(0); continue; }
            const long asleep = milliseconds() + 600, stuck = asleep + 900;      // a busy phone takes a while
            while (asked.load() != 0) {
                const long now = milliseconds();
                int waiting = id;
                if ((now > asleep && asked.compare_exchange_strong(waiting, 0)) || now > stuck) {
                    dprintf(2, "    (no answer)\n");
                    asked.store(0);
                    break;
                }
                usleep(500);
            }
        }
    close(fd);
}

// ---- the signal handler
inline std::atomic<int> reporter {0};
inline void crashed(int sig, siginfo_t* info, void* context)
{
    const int self = threadId();
    int nobody = 0;
    if (!reporter.compare_exchange_strong(nobody, self)) {
        if (nobody != self) {                   // another thread is writing its crash; the game ends when it is done
            char name[32];
            threadName(self, name);
            dprintf(2, "    thread \"%s\" (%d) crashed too: signal %d, address %p\n", name, self, sig, info ? info->si_addr : nullptr);
            for (;;) pause();
        }
    } else {
        signal(SIGALRM, SIG_DFL);
        alarm(10);                              // should the report itself hang
        void* const address = info ? info->si_addr : nullptr;
        dprintf(2, "\n[crash] signal %d (%s), fault address %p\n", sig, strsignal(sig), address);
        char name[32];
        threadName(self, name);
        dprintf(2, "  thread \"%s\" (%d), signal code %d\n", name, self, info ? info->si_code : 0);
        abortMessage();
        if (sig == SIGSEGV || sig == SIGBUS) {
            const uintptr_t a = reinterpret_cast<uintptr_t>(address), sp = context ? stackPointer(context) : 0;
            if (sp && a + 65536 > sp && a < sp + 65536) dprintf(2, "  the thread's stack is full (stack pointer %p)\n", reinterpret_cast<void*>(sp));
            where("the address", a);
        }
        if (context) registers(context);
        stack();
        otherThreads(48, 4000);
    }
    signal(sig, SIG_DFL);
    raise(sig);
}
inline void install()
{
    struct sigaction action {};
    action.sa_sigaction = crashed;
    action.sa_flags = SA_SIGINFO | SA_ONSTACK;      // a full stack cannot run the handler; Android gives each thread another for it
    for (int sig : {SIGSEGV, SIGBUS, SIGILL, SIGFPE, SIGABRT}) sigaction(sig, &action, nullptr);
}

} // namespace crashreport
