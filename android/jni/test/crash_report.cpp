// android/jni/CrashReport.h: each case is a program of its own (fork) that crashes on purpose; its report is read back.
#include "../CrashReport.h"
#include <cstdio>
#include <functional>
#include <string>
#include <sys/mman.h>
#include <sys/prctl.h>
#include <sys/wait.h>
#include <thread>
static int checks, failed;
static void check(const char* what, bool ok) { ++checks; if (!ok) ++failed; std::printf("%s%s\n", ok ? "ok      " : "FAILED  ", what); }

struct Result { std::string text; int signal; double seconds; };
static Result run(const std::function<void()>& crash)
{
    int p[2];
    if (pipe(p)) _exit(3);
    const long start = crashreport::milliseconds();
    const pid_t child = fork();
    if (!child) {
        dup2(p[1], 2); close(p[0]); close(p[1]);
        crashreport::install();
        crash();
        _exit(0);
    }
    close(p[1]);
    Result r {};
    char b[4096];
    for (ssize_t n; (n = read(p[0], b, sizeof b)) > 0;) r.text.append(b, std::size_t(n));
    close(p[0]);
    int status = 0;
    waitpid(child, &status, 0);
    r.signal = WIFSIGNALED(status) ? WTERMSIG(status) : 0;
    r.seconds = double(crashreport::milliseconds() - start) / 1000;
    return r;
}
static bool has(const Result& r, const char* s) { return r.text.find(s) != std::string::npos; }
static int count(const Result& r, const char* s) { int n = 0; for (std::size_t at = 0; (at = r.text.find(s, at)) != std::string::npos; ++at) ++n; return n; }
static void name(const char* n) { prctl(PR_SET_NAME, n); }

extern "C" __attribute__((noinline)) int busyInTheNet(volatile int* go) { int n = 0; while (*go) { usleep(1000); ++n; } return n + 1; }
extern "C" __attribute__((noinline)) int writesToNowhere(volatile int* p) { *p = 1; return *p + 1; }
extern "C" __attribute__((noinline)) int deeper(volatile char* above) { volatile char room[4096]; room[0] = *above; return deeper(room) + room[0]; }
static void* overflow(void*)
{
    static char spare[64 * 1024];
    stack_t s {}; s.ss_sp = spare; s.ss_size = sizeof spare; sigaltstack(&s, nullptr);      // Android's threads have one already
    name("deep one");
    volatile char c = 0;
    deeper(&c);
    return nullptr;
}

int main(int argc, char**)
{
    static volatile int go = 1;
    Result r = run([] {
        std::thread a([] { name("network"); busyInTheNet(&go); }), b([] { name("sound"); busyInTheNet(&go); });
        usleep(50000);
        name("SDLThread");
        writesToNowhere(reinterpret_cast<int*>(0x18));
    });
    if (argc > 1) std::printf("%s", r.text.c_str());
    check("a bad address: ends with the same signal", r.signal == SIGSEGV);
    check("  the first line is as before", r.text.rfind("\n[crash] signal 11 (Segmentation fault), fault address 0x18\n  thread \"SDLThread\" (", 0) == 0);
    check("  the address has no memory", has(r, "the address is in no memory of the game: 0x"));
    check("  not called a full stack", !has(r, "stack is full"));
    check("  the crashed function is in the stack", has(r, "writesToNowhere") && r.text.find("writesToNowhere") < r.text.find("the other threads:"));
    check("  both other threads wrote theirs", has(r, "    thread \"network\" (") && has(r, "    thread \"sound\" (") && count(r, " busyInTheNet") == 2);
    check("  nobody was left without an answer", !has(r, "no answer") && r.seconds < 8);
    const std::size_t others = r.text.find("the other threads:");
    check("  only the crashed thread's frames have two spaces", others != std::string::npos && r.text.find("\n  #", others) == std::string::npos);

    static const char* const said = "Scudo ERROR: corrupted chunk header at address 0x200007a2c8f5e10";
    r = run([] {
        // as bionic's android_set_abort_message lays it out: two marks, the length, the text. Android names the anonymous
        // memory "abort message"; a PC's kernel may not, so here a memory file has the name
        const int fd = memfd_create("abort message", 0);
        if (fd < 0 || ftruncate(fd, 4096)) _exit(4);
        char* m = static_cast<char*>(mmap(nullptr, 4096, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0));
        const std::uint64_t head[3] = {0xb18e40886ac388f0ull, 0xc6dfba755a1de0b5ull, strlen(said) + 1};
        memcpy(m, head, sizeof head); strcpy(m + sizeof head, said);
        abort();
    });
    check("Android's own message about a damaged heap is in it", r.signal == SIGABRT && has(r, (std::string("  Android says: ") + said + "\n").c_str()));
    check("  and no message is made up without one", !has(run([] { abort(); }), "Android says"));

    r = run([] {
        pthread_attr_t a; pthread_attr_init(&a); pthread_attr_setstacksize(&a, 256 * 1024);
        pthread_t t; pthread_create(&t, &a, overflow, nullptr); pthread_join(t, nullptr);
    });
    check("a full stack is called that", r.signal == SIGSEGV && has(r, "thread \"deep one\" (") && has(r, "  the thread's stack is full (stack pointer 0x"));
    check("  with the function that filled it", count(r, " deeper") > 30);

    r = run([] {
        std::atomic<int> ready {0};
        auto both = [&](const char* n) { name(n); ++ready; while (ready != 2) {} abort(); };
        std::thread a([&] { both("first"); }), b([&] { both("second"); });
        a.join(); b.join();
    });
    check("two threads at once: one report, the other named", r.signal == SIGABRT && count(r, "[crash] signal") == 1 && count(r, "crashed too: signal 6") == 1);
    check("  and both stacks", has(r, "thread \"first\"") && has(r, "thread \"second\""));

    r = run([] {
        std::thread a([] { sigset_t all; sigfillset(&all); pthread_sigmask(SIG_BLOCK, &all, nullptr); name("deaf"); busyInTheNet(&go); });
        usleep(50000);
        writesToNowhere(reinterpret_cast<int*>(0x18));
    });
    check("a thread that does not answer does not stop the report", r.signal == SIGSEGV && has(r, "thread \"deaf\"") && has(r, "(no answer)") && r.seconds < 8);

    r = run([] {
        for (int i = 0; i < 80; ++i) std::thread([] { busyInTheNet(&go); }).detach();
        usleep(100000);
        abort();
    });
    check("with 80 threads it stays short", r.signal == SIGABRT && has(r, "(and more)") && r.text.size() < 250000 && r.seconds < 8);

    r = run([] {
        char* m = static_cast<char*>(mmap(nullptr, 8192, PROT_READ | PROT_WRITE, MAP_ANONYMOUS | MAP_PRIVATE, -1, 0));
        mprotect(m + 4096, 4096, PROT_READ);
        writesToNowhere(reinterpret_cast<int*>(m + 4096 + 64));
    });
    check("a write to read-only memory names it", r.signal == SIGSEGV && has(r, "the address is in ") && has(r, "(r--p), 0x40 after its start"));
    std::printf("%d checks, %d failed\n", checks, failed);
    return failed ? 1 : 0;
}
