// Idle-priority spinner threads: they only ever run on a CPU that has nothing else to do, so they cannot slow the game,
// but they make that CPU (and the rest of its cluster) look busy, which keeps the kernel's clock governor at a high clock.
#define _GNU_SOURCE
#include <ctype.h>
#include <dirent.h>
#include <fcntl.h>
#include <jni.h>
#include <pthread.h>
#include <sched.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>
#include <android/log.h>

#define TAG "PerfBoost"
#define MAX_SPINNERS 8
#define MAX_TRACKED_TIDS 2048

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t scan_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_t threads[MAX_SPINNERS];
static int spinning = 0;
static atomic_int stop_flag = 1;

typedef struct {
    int tid;
    uint64_t ticks;
} TidTick;

typedef struct {
    uint64_t delta;
    int tid;
    int cpu;
} ThreadCandidate;

static TidTick tick_tables[2][MAX_TRACKED_TIDS];
static int active_table = 0;
static int prev_tick_count = 0;

static void *spin(void *arg) {
    int cpu = (int)(intptr_t)arg;

    cpu_set_t set;
    CPU_ZERO(&set);
    CPU_SET(cpu, &set);
    if (sched_setaffinity(0, sizeof(set), &set) != 0)
        __android_log_print(ANDROID_LOG_WARN, TAG, "affinity to cpu%d failed", cpu);

    struct sched_param param;
    memset(&param, 0, sizeof(param));
    if (sched_setscheduler(0, SCHED_IDLE, &param) != 0)
        __android_log_print(ANDROID_LOG_WARN, TAG, "SCHED_IDLE failed on cpu%d", cpu);

    volatile unsigned long sink = 0;
    while (!atomic_load_explicit(&stop_flag, memory_order_relaxed)) {
        for (int i = 0; i < 100000; i++) sink += (unsigned long)i * 2654435761UL;
    }
    return NULL;
}

static void stop_locked(void) {
    if (spinning == 0) return;
    atomic_store(&stop_flag, 1);
    for (int i = 0; i < spinning; i++) pthread_join(threads[i], NULL);
    spinning = 0;
}

// An empty array stops the spinners; otherwise one spinner per listed CPU replaces the current set.
JNIEXPORT void JNICALL
Java_com_orion_emu_core_PerformanceBooster_nativeSetSpinners(JNIEnv *env, jclass clazz, jintArray cpus) {
    (void)clazz;
    pthread_mutex_lock(&lock);
    stop_locked();

    jsize length = cpus ? (*env)->GetArrayLength(env, cpus) : 0;
    if (length > MAX_SPINNERS) length = MAX_SPINNERS;
    if (length > 0) {
        jint *list = (*env)->GetIntArrayElements(env, cpus, NULL);
        atomic_store(&stop_flag, 0);
        for (jsize i = 0; i < length; i++) {
            if (pthread_create(&threads[spinning], NULL, spin, (void *)(intptr_t)list[i]) == 0) spinning++;
        }
        (*env)->ReleaseIntArrayElements(env, cpus, list, JNI_ABORT);
        __android_log_print(ANDROID_LOG_DEBUG, TAG, "%d spinner(s) running", spinning);
    }
    pthread_mutex_unlock(&lock);
}

static int is_numeric_name(const char *s) {
    if (!s || !*s) return 0;
    for (const char *p = s; *p; p++) {
        if (!isdigit((unsigned char)*p)) return 0;
    }
    return 1;
}

static int cmp_tid_tick(const void *a, const void *b) {
    const TidTick *ta = (const TidTick *)a;
    const TidTick *tb = (const TidTick *)b;
    return (ta->tid > tb->tid) - (ta->tid < tb->tid);
}

static int cmp_candidate_desc(const void *a, const void *b) {
    const ThreadCandidate *ca = (const ThreadCandidate *)a;
    const ThreadCandidate *cb = (const ThreadCandidate *)b;
    if (cb->delta > ca->delta) return 1;
    if (cb->delta < ca->delta) return -1;
    return 0;
}

static int cmp_jint_asc(const void *a, const void *b) {
    jint ia = *(const jint *)a;
    jint ib = *(const jint *)b;
    return (ia > ib) - (ia < ib);
}

static int find_prev_ticks(const TidTick *table, int count, int tid, uint64_t *out_ticks) {
    int lo = 0, hi = count - 1;
    while (lo <= hi) {
        int mid = lo + (hi - lo) / 2;
        if (table[mid].tid == tid) {
            *out_ticks = table[mid].ticks;
            return 1;
        }
        if (table[mid].tid < tid) lo = mid + 1;
        else hi = mid - 1;
    }
    return 0;
}

static int parse_proc_stat_fd(int fd, uint64_t *out_ticks, int *out_cpu) {
    char buf[512];
    ssize_t n = read(fd, buf, sizeof(buf) - 1);
    if (n <= 0) return 0;
    buf[n] = '\0';

    char *rparen = strrchr(buf, ')');
    if (!rparen || rparen[1] != ' ' || !rparen[2]) return 0;

    char *p = rparen + 2;
    uint64_t utime = 0, stime = 0;
    int cpu = -1;
    int field = 0;

    while (*p) {
        while (*p == ' ') p++;
        if (!*p) break;
        char *end = p;
        while (*end && *end != ' ' && *end != '\n') end++;

        if (field == 11) {
            utime = strtoull(p, NULL, 10);
        } else if (field == 12) {
            stime = strtoull(p, NULL, 10);
        } else if (field == 36) {
            cpu = (int)strtol(p, NULL, 10);
            break;
        }
        field++;
        if (!*end) break;
        p = end + 1;
    }

    if (field < 12) return 0;
    *out_ticks = utime + stime;
    *out_cpu = cpu;
    return 1;
}

static long long read_sysfs_ll(const char *path) {
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return -1;
    char buf[32];
    ssize_t n = read(fd, buf, sizeof(buf) - 1);
    close(fd);
    if (n <= 0) return -1;
    buf[n] = '\0';
    char *end = NULL;
    long long v = strtoll(buf, &end, 10);
    return (end != buf && v > 0) ? v : -1;
}

JNIEXPORT void JNICALL
Java_com_orion_emu_core_PerformanceBooster_nativeResetScan(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    pthread_mutex_lock(&scan_lock);
    prev_tick_count = 0;
    active_table = 0;
    pthread_mutex_unlock(&scan_lock);
}

JNIEXPORT jint JNICALL
Java_com_orion_emu_core_PerformanceBooster_nativeScanBusyThreads(
        JNIEnv *env, jclass clazz, jint uid, jint maxThreads, jint maxSpinnerCpus,
        jintArray outTids, jintArray outCpus) {
    (void)clazz;
    if (!outTids || !outCpus || maxThreads <= 0 || maxSpinnerCpus <= 0) return -1;

    jsize tidsCap = (*env)->GetArrayLength(env, outTids);
    jsize cpusCap = (*env)->GetArrayLength(env, outCpus);
    if (tidsCap < maxThreads) maxThreads = tidsCap;
    if (cpusCap < maxSpinnerCpus) maxSpinnerCpus = cpusCap;
    if (maxThreads <= 0 || maxSpinnerCpus <= 0) return -1;

    DIR *proc_dir = opendir("/proc");
    if (!proc_dir) return -1;
    int proc_fd = dirfd(proc_dir);

    pthread_mutex_lock(&scan_lock);
    int next_table = 1 - active_table;
    TidTick *prev_tbl = tick_tables[active_table];
    TidTick *curr_tbl = tick_tables[next_table];
    int curr_count = 0;

    static ThreadCandidate candidates[MAX_TRACKED_TIDS];
    int cand_count = 0;

    struct dirent *pe;
    while ((pe = readdir(proc_dir)) != NULL) {
        if (!is_numeric_name(pe->d_name)) continue;

        struct stat pst;
        if (fstatat(proc_fd, pe->d_name, &pst, 0) != 0 || pst.st_uid != (uid_t)uid) continue;

        char task_rel[48];
        if (snprintf(task_rel, sizeof(task_rel), "%s/task", pe->d_name) >= (int)sizeof(task_rel)) continue;
        int task_fd = openat(proc_fd, task_rel, O_RDONLY | O_DIRECTORY | O_CLOEXEC);
        if (task_fd < 0) continue;

        DIR *task_dir = fdopendir(task_fd);
        if (!task_dir) {
            close(task_fd);
            continue;
        }

        struct dirent *te;
        while ((te = readdir(task_dir)) != NULL) {
            if (!is_numeric_name(te->d_name)) continue;
            int tid = atoi(te->d_name);
            if (tid <= 0) continue;

            char stat_rel[48];
            if (snprintf(stat_rel, sizeof(stat_rel), "%s/stat", te->d_name) >= (int)sizeof(stat_rel)) continue;
            int sfd = openat(task_fd, stat_rel, O_RDONLY | O_CLOEXEC);
            if (sfd < 0) continue;

            uint64_t ticks = 0;
            int cpu = -1;
            int parsed = parse_proc_stat_fd(sfd, &ticks, &cpu);
            close(sfd);
            if (!parsed) continue;

            if (curr_count < MAX_TRACKED_TIDS) {
                curr_tbl[curr_count].tid = tid;
                curr_tbl[curr_count].ticks = ticks;
                curr_count++;
            }

            uint64_t before = 0;
            if (find_prev_ticks(prev_tbl, prev_tick_count, tid, &before) && ticks > before) {
                if (cand_count < MAX_TRACKED_TIDS) {
                    candidates[cand_count].delta = ticks - before;
                    candidates[cand_count].tid = tid;
                    candidates[cand_count].cpu = cpu;
                    cand_count++;
                }
            }
        }
        closedir(task_dir);
    }
    closedir(proc_dir);

    if (curr_count > 1) qsort(curr_tbl, (size_t)curr_count, sizeof(TidTick), cmp_tid_tick);
    active_table = next_table;
    prev_tick_count = curr_count;

    if (cand_count > 1) qsort(candidates, (size_t)cand_count, sizeof(ThreadCandidate), cmp_candidate_desc);

    int tid_count = cand_count < maxThreads ? cand_count : maxThreads;
    jint tids_out[64];
    if (tid_count > 64) tid_count = 64;

    jint cpus_out[16];
    int cpu_count = 0;
    int cpu_cap = maxSpinnerCpus < 16 ? maxSpinnerCpus : 16;

    for (int i = 0; i < tid_count; i++) {
        tids_out[i] = candidates[i].tid;
        int cpu = candidates[i].cpu;
        if (cpu >= 0 && cpu_count < cpu_cap) {
            int seen = 0;
            for (int c = 0; c < cpu_count; c++) {
                if (cpus_out[c] == cpu) {
                    seen = 1;
                    break;
                }
            }
            if (!seen) cpus_out[cpu_count++] = cpu;
        }
    }
    pthread_mutex_unlock(&scan_lock);

    if (tid_count > 1) qsort(tids_out, (size_t)tid_count, sizeof(jint), cmp_jint_asc);
    if (cpu_count > 1) qsort(cpus_out, (size_t)cpu_count, sizeof(jint), cmp_jint_asc);

    if (tid_count > 0) (*env)->SetIntArrayRegion(env, outTids, 0, tid_count, tids_out);
    if (cpu_count > 0) (*env)->SetIntArrayRegion(env, outCpus, 0, cpu_count, cpus_out);

    return ((tid_count & 0xffff) << 8) | (cpu_count & 0xff);
}

JNIEXPORT jdouble JNICALL
Java_com_orion_emu_core_PerformanceBooster_nativeMeasureClockRatio(JNIEnv *env, jclass clazz, jintArray cpus) {
    (void)clazz;
    if (!cpus) return -1.0;
    jsize len = (*env)->GetArrayLength(env, cpus);
    if (len <= 0) return -1.0;

    jint *list = (*env)->GetIntArrayElements(env, cpus, NULL);
    if (!list) return -1.0;

    double sum = 0.0;
    int count = 0;
    char path[96];

    for (jsize i = 0; i < len; i++) {
        int cpu = list[i];
        if (cpu < 0) continue;

        snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/scaling_cur_freq", cpu);
        long long cur = read_sysfs_ll(path);
        if (cur <= 0) continue;

        snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", cpu);
        long long max = read_sysfs_ll(path);
        if (max <= 0) {
            snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/scaling_max_freq", cpu);
            max = read_sysfs_ll(path);
        }
        if (max <= 0) continue;

        double ratio = (double)cur / (double)max;
        sum += ratio > 1.0 ? 1.0 : ratio;
        count++;
    }

    (*env)->ReleaseIntArrayElements(env, cpus, list, JNI_ABORT);
    return count > 0 ? sum / count : -1.0;
}
