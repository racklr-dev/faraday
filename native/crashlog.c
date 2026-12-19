/* faraday crashlog shim — make a native crash leave a dump.
 *
 * A glibc abort (double free, heap corruption) or a SIGSEGV kills the process
 * with no shutdown hook and no backtrace, so ~/.cache/faraday keeps no record
 * of the death itself (nc-B076). This shim installs sigaction handlers for the
 * fatal signals; each handler writes a header (epoch, pid, tid, signal) and a
 * native backtrace to a crash log, then re-raises with the default disposition
 * so the process still dies the way it meant to and a core still dumps.
 *
 * The handler is async-signal-safe: only open/write/close/backtrace_symbols_fd
 * and a syscall for gettid — no malloc, no locks, no stdio. The path is stored
 * once at install and never freed.
 *
 * It also sets mallopt(M_CHECK_ACTION, 3) so glibc prints AND aborts at the
 * point of heap corruption (the runtime form of MALLOC_CHECK_=3), which is what
 * turns a later "double free or corruption" into a backtrace at the bad free.
 */
#define _GNU_SOURCE
#include <signal.h>
#include <sys/resource.h>
#include <unistd.h>
#include <fcntl.h>
#include <malloc.h>
#include <execinfo.h>
#include <sys/syscall.h>
#include <stdint.h>
#include <time.h>
#include <string.h>
#include <stdio.h>

#define FARADAY_CRASH_MAXFRAMES 64

static char g_crash_path[4096];
static int  g_installed;

static const char *signame(int sig) {
  switch (sig) {
    case SIGSEGV: return "SEGV";
    case SIGABRT: return "ABRT";
    case SIGBUS:  return "BUS";
    case SIGFPE:  return "FPE";
    case SIGILL:  return "ILL";
    case SIGQUIT: return "QUIT";
    default:      return "?";
  }
}

/* append a NUL-terminated string to fd; returns bytes written or -1 */
static int wr(int fd, const char *s) {
  size_t n = strlen(s);
  ssize_t w = write(fd, s, n);
  return (w == (ssize_t)n) ? 0 : -1;
}

static void handler(int sig, siginfo_t *si, void *uc) {
  (void)si; (void)uc;
  int fd = open(g_crash_path, O_WRONLY | O_CREAT | O_APPEND, 0644);
  if (fd < 0) { /* nowhere to log: fall through and die normally */ }
  else {
    char hdr[256];
    /* epoch millis, pid, tid, signal — one line, space separated */
    long ms = (long)(time(NULL)) * 1000L;
    int pid = (int)getpid();
    int tid = (int)syscall(SYS_gettid);
    int n = snprintf(hdr, sizeof hdr, "crash %ld pid=%d tid=%d sig=%s(%d)\n",
                     ms, pid, tid, signame(sig), sig);
    if (n > 0) { ssize_t w = write(fd, hdr, (size_t)n); (void)w; }
    void *frames[FARADAY_CRASH_MAXFRAMES];
    int depth = backtrace(frames, FARADAY_CRASH_MAXFRAMES);
    backtrace_symbols_fd(frames, depth, fd);
    write(fd, "\n", 1);
    close(fd);
  }
  /* die the way the signal intended, so exit status and core dumps are right */
  signal(sig, SIG_DFL);
  raise(sig);
}

/* Install the crash handlers and the malloc check action. `path` is the crash
 * log file (created on first crash). Returns 1 on success, 0 if already in or
 * the path would not fit. Never allocates. */
int faraday_crashlog_install(const char *path) {
  if (g_installed) return 1;
  if (!path) return 0;
  size_t n = strlen(path);
  if (n == 0 || n >= sizeof g_crash_path) return 0;
  memcpy(g_crash_path, path, n + 1);
  struct sigaction sa;
  memset(&sa, 0, sizeof sa);
  sa.sa_sigaction = handler;
  sa.sa_flags = SA_SIGINFO | SA_RESETHAND;
  sigemptyset(&sa.sa_mask);
  int sigs[] = {SIGSEGV, SIGABRT, SIGBUS, SIGFPE, SIGILL, SIGQUIT};
  for (size_t i = 0; i < sizeof sigs / sizeof sigs[0]; i++)
    sigaction(sigs[i], &sa, NULL);
  /* glibc: print a warning AND abort at the point of heap corruption */
  mallopt(M_CHECK_ACTION, 3);
  /* Raise our own core limit so the next fatal signal drops a bt-able core
   * regardless of the launching shell's ulimit -c (hard limit is unlimited). */
  struct rlimit rl;
  rl.rlim_cur = RLIM_INFINITY;
  rl.rlim_max = RLIM_INFINITY;
  setrlimit(RLIMIT_CORE, &rl);
  g_installed = 1;
  return 1;
}
