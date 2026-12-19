#define _GNU_SOURCE
#include <dirent.h>
#include <errno.h>
#include <limits.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/inotify.h>
#include <sys/stat.h>
#include <unistd.h>

#ifndef PATH_MAX
#define PATH_MAX 4096
#endif
#define MAX_WATCHES 8192
#define MAX_ROOTS 16
#define EVENT_MASK (IN_CREATE | IN_MOVED_TO | IN_MOVED_FROM | IN_MODIFY | IN_CLOSE_WRITE | IN_ATTRIB | IN_DELETE | IN_DELETE_SELF | IN_MOVE_SELF)

typedef struct { int wd; char path[PATH_MAX]; } WatchEntry;
static WatchEntry watches[MAX_WATCHES];
static int watch_count = 0;
static char desired_roots[MAX_ROOTS][PATH_MAX];
static int root_count = 0;
static volatile sig_atomic_t stop_requested = 0;

static void on_signal(int sig) { (void)sig; stop_requested = 1; }

static int is_dir(const char *path) {
    struct stat st;
    return lstat(path, &st) == 0 && S_ISDIR(st.st_mode) && !S_ISLNK(st.st_mode);
}
static int path_is_prefix(const char *prefix, const char *path) {
    size_t n = strlen(prefix);
    if (strncmp(prefix, path, n) != 0) return 0;
    return path[n] == '\0' || (n > 0 && prefix[n - 1] == '/') || path[n] == '/';
}
static int already_watched_path(const char *path) {
    for (int i = 0; i < watch_count; i++)
        if (strcmp(watches[i].path, path) == 0) return 1;
    return 0;
}
static int add_watch_one(int fd, const char *path) {
    if (!is_dir(path) || already_watched_path(path)) return 0;
    int wd = inotify_add_watch(fd, path, EVENT_MASK | IN_ONLYDIR | IN_DONT_FOLLOW);
    if (wd < 0) {
        printf("WATCH_ERROR\t%s\t%s\n", path, strerror(errno));
        fflush(stdout);
        return -1;
    }
    for (int i = 0; i < watch_count; i++)
        if (watches[i].wd == wd) return 0;
    if (watch_count >= MAX_WATCHES) {
        printf("WATCH_LIMIT\t%d\t%s\n", MAX_WATCHES, path);
        fflush(stdout);
        return -1;
    }
    watches[watch_count].wd = wd;
    snprintf(watches[watch_count].path, sizeof(watches[watch_count].path), "%s", path);
    watch_count++;
    return 1;
}
static void add_watch_tree(int fd, const char *path, int depth) {
    if (depth > 48 || !is_dir(path)) return;
    add_watch_one(fd, path);
    DIR *dir = opendir(path);
    if (!dir) return;
    struct dirent *entry;
    while ((entry = readdir(dir)) != NULL) {
        if (entry->d_name[0] == '.' &&
            (entry->d_name[1] == '\0' ||
             (entry->d_name[1] == '.' && entry->d_name[2] == '\0'))) continue;
        char child[PATH_MAX];
        int n = snprintf(child, sizeof(child), "%s/%s", path, entry->d_name);
        if (n <= 0 || n >= (int)sizeof(child)) continue;
        struct stat st;
        if (lstat(child, &st) == 0 && S_ISDIR(st.st_mode) && !S_ISLNK(st.st_mode))
            add_watch_tree(fd, child, depth + 1);
    }
    closedir(dir);
}
static void watch_nearest_existing_parent(int fd, const char *requested) {
    char candidate[PATH_MAX];
    snprintf(candidate, sizeof(candidate), "%s", requested);
    while (candidate[0] && !is_dir(candidate)) {
        char *slash = strrchr(candidate, '/');
        if (!slash) break;
        if (slash == candidate) { candidate[1] = '\0'; break; }
        *slash = '\0';
    }
    if (candidate[0] && is_dir(candidate)) add_watch_one(fd, candidate);
}
static void refresh_relevant_path(int fd, const char *event_path) {
    for (int i = 0; i < root_count; i++) {
        const char *root = desired_roots[i];
        if (path_is_prefix(root, event_path) || path_is_prefix(event_path, root)) {
            if (is_dir(event_path)) add_watch_tree(fd, event_path, 0);
            if (is_dir(root)) add_watch_tree(fd, root, 0);
            else watch_nearest_existing_parent(fd, root);
        }
    }
}
int main(int argc, char **argv) {
    setvbuf(stdout, NULL, _IOLBF, 0);
    signal(SIGTERM, on_signal);
    signal(SIGINT, on_signal);
    if (argc < 2 || argc - 1 > MAX_ROOTS) {
        fprintf(stderr, "Usage: scoutwatch ROOT [ROOT ...]\n");
        return 2;
    }
    int fd = inotify_init1(IN_CLOEXEC);
    if (fd < 0) { printf("FATAL\tinotify_init1\t%s\n", strerror(errno)); return 3; }

    for (int i = 1; i < argc; i++) {
        snprintf(desired_roots[root_count], PATH_MAX, "%s", argv[i]);
        root_count++;
        if (is_dir(argv[i])) {
            int before = watch_count;
            add_watch_tree(fd, argv[i], 0);
            printf("ROOT\t%s\tWATCHED\t%d\n", argv[i], watch_count - before);
        } else {
            watch_nearest_existing_parent(fd, argv[i]);
            printf("ROOT\t%s\tWAITING_FOR_CREATION\n", argv[i]);
        }
    }
    printf("READY\t%d\t%d\n", watch_count, root_count);
    if (watch_count == 0) {
        printf("FATAL\tno_watchable_root\tNo target root or parent directory is visible to root.\n");
        close(fd);
        return 4;
    }

    char buffer[64 * 1024] __attribute__((aligned(__alignof__(struct inotify_event))));
    while (!stop_requested) {
        ssize_t length = read(fd, buffer, sizeof(buffer));
        if (length < 0) {
            if (errno == EINTR) continue;
            printf("FATAL\tread\t%s\n", strerror(errno));
            break;
        }
        if (length == 0) continue;
        for (char *ptr = buffer; ptr < buffer + length;) {
            struct inotify_event *event = (struct inotify_event *)ptr;
            if (event->mask & IN_Q_OVERFLOW) {
                printf("OVERFLOW\t-1\t\n");
                fflush(stdout);
            } else {
                char base[PATH_MAX] = "";
                for (int i = 0; i < watch_count; i++) {
                    if (watches[i].wd == event->wd) {
                        snprintf(base, sizeof(base), "%s", watches[i].path);
                        break;
                    }
                }
                char full_path[PATH_MAX] = "";
                if (event->len > 0) snprintf(full_path, sizeof(full_path), "%s/%s", base, event->name);
                else snprintf(full_path, sizeof(full_path), "%s", base);
                printf("EVENT\t%08x\t%s\n", event->mask, full_path);
                if ((event->mask & IN_ISDIR) &&
                    (event->mask & (IN_CREATE | IN_MOVED_TO)) && full_path[0] != '\0')
                    refresh_relevant_path(fd, full_path);
            }
            ptr += sizeof(struct inotify_event) + event->len;
        }
    }
    close(fd);
    return 0;
}
