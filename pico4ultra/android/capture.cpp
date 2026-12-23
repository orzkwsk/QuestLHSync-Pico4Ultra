#include "sight.h"
#include <atomic>
#include <dlfcn.h>
#include <fcntl.h>
#include <poll.h>
#include <pthread.h>
#include <signal.h>
#include <sys/system_properties.h>
#include <sys/stat.h>
#include <errno.h>
#include <time.h>
#include <unistd.h>

// CameraReader's platform libc++ ABI on A9210, build 1786140970 only.
// The platform map borrows a single process-lifetime listener (empty shared_ptr owner).
struct Preview {
    alignas(8) unsigned char bytes[152];
};
struct Listener {
    void **vtable;
};
struct Node {
    Node *left, *right;
    void *parent;
    bool black;
    Preview *key;
    Listener *listener;
    void *owner;
};
struct Tree {
    Node *first, *root;
    size_t count;
};
static_assert(sizeof(Node) == 56 && sizeof(Tree) == 24);
static Preview preview;
static sight::Workspace detector;
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static std::atomic<int> failure{0};
static std::atomic<unsigned> frames{0};

template <class T> static T at(const void *p, size_t offset) {
    T x;
    memcpy(&x, static_cast<const char *>(p) + offset, sizeof x);
    return x;
}

static uint64_t now() {
    timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return uint64_t(ts.tv_sec) * 1000000000 + ts.tv_nsec;
}

static uint64_t qtimer() {
    uint64_t ticks, frequency;
    asm volatile("isb; mrs %0, cntvct_el0" : "=r"(ticks));
    asm volatile("mrs %0, cntfrq_el0" : "=r"(frequency));
    return uint64_t((__uint128_t(ticks) * 1000000000) / frequency);
}

static void destroy(void *) {}
static void onError(void *, int) { failure = 8; }

static void onFrame(void *, const void *data, const void *meta) {
    if (failure.load())
        return;
    if (!data || !meta || at<unsigned>(meta, 12) != 640 || at<unsigned>(meta, 16) != 481 ||
        at<unsigned>(meta, 20) != 291 || at<unsigned>(meta, 68) != 307840 || at<unsigned>(data, 0) != 640) {
        failure = 9;
        return;
    }
    if (at<unsigned>(meta, 8) != 2)
        return; // Short exposure, not the SLAM image.
    int cam;
    switch (at<unsigned>(meta, 4)) {
    case 1:
        cam = 0;
        break;
    case 2:
        cam = 1;
        break;
    case 4:
        cam = 3;
        break;
    case 8:
        cam = 2;
        break;
    default:
        failure = 10;
        return;
    }
    auto pixels = at<const uint8_t *>(data, 16);
    uint64_t image = at<uint64_t>(meta, 32), q = qtimer(), mono = now();
    if (!pixels || image > q || q - image > 500000000 || mono < q - image) {
        failure = 11;
        return;
    }
    char line[2048];
    pthread_mutex_lock(&lock);
    // The first row is the sensor header. Never send pixels across ADB.
    int n = detector.frame(pixels + 640, cam, at<unsigned>(meta, 48), mono - (q - image), line);
    if (write(STDOUT_FILENO, line, n) != n)
        failure = 12;
    else
        ++frames;
    pthread_mutex_unlock(&lock);
}

// The stock recorder can clear its destination. Claim an entirely new tree
// before enabling it, and never remove unknown files from that tree.
static int readCalibration(void *client, int (*set)(void *, const char *, const char *)) {
    constexpr const char *root = "/sdcard/maps";
    constexpr const char *exportDir = "/sdcard/maps/export_offline_data";
    constexpr const char *dir = "/sdcard/maps/export_offline_data/offline_data";
    constexpr const char *data = "/sdcard/maps/export_offline_data/offline_data/data";
    constexpr const char *file = "/sdcard/maps/export_offline_data/offline_data/data/offline_data_0.offline";
    if (mkdir(root, 0770))
        return errno == EEXIST ? 20 : 21;
    if (mkdir(exportDir, 0770) || mkdir(dir, 0770)) {
        rmdir(exportDir);
        rmdir(root);
        return 21;
    }
    usleep(500000);
    constexpr const char *key = "offline_data_save_enable";
    int rc = set(client, key, "1") ? 22 : 0;
    static unsigned char header[1229678]; // up to the last camera pose, no recorded frames
    if (!rc) {
        sleep(4);
        int stop = set(client, key, "0");
        for (int i = 0; stop && i < 3; ++i) {
            usleep(250000);
            stop = set(client, key, "0");
        }
        if (stop)
            return 23;
        sleep(2);
        int fd = open(file, O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
        if (fd >= 0) {
            size_t done = 0;
            while (done < sizeof header) {
                ssize_t n = read(fd, header + done, sizeof header - done);
                if (n <= 0) break;
                done += n;
            }
            close(fd);
            if (done != sizeof header) rc = 24;
            if (unlink(file)) rc = 25;
        } else {
            rc = 24;
        }
    }
    const char *dirs[] = {data, dir, exportDir, root};
    for (const char *path : dirs)
        if (rmdir(path) && errno != ENOENT) rc = 25;
    if (rc) return rc;
    // Only the metadata crosses loopback. Skip the four 640 x 480 pixel masks.
    size_t offset = 0;
    auto emit = [&](size_t n) {
        while (n) {
            ssize_t sent = write(STDOUT_FILENO, header + offset, n);
            if (sent <= 0) return false;
            offset += sent;
            n -= sent;
        }
        return true;
    };
    if (!emit(114)) return 12;
    for (int i = 0; i < 4; ++i) {
        if (!emit(29)) return 12;
        offset += 640 * 480;
        if (!emit(104)) return 12;
    }
    return emit(sizeof header - offset) ? 0 : 12;
}

static int capture(bool calibrate) {
    char value[PROP_VALUE_MAX];
    __system_property_get("ro.product.model", value);
    if (strcmp(value, "A9210"))
        return 2;
    __system_property_get("ro.build.version.incremental", value);
    if (strcmp(value, "1786140970"))
        return 2;
    void *tracking = dlopen("/system_ext/lib64/libtrackingclient.pxr.so", RTLD_NOW | RTLD_LOCAL);
    if (!tracking)
        return 3;
    auto create = (void *(*)())dlsym(tracking, "CreateClient");
    auto infoFn = (int (*)(void *, void *))dlsym(tracking, "getMonoCameraPreviewInfo");
    if (!create || !infoFn)
        return 3;
    void *client = create();
    if (!client)
        return 3;
    if (calibrate) {
        auto set = (int (*)(void *, const char *, const char *))dlsym(tracking, "SetTrackingParameters");
        if (!set)
            return 3;
        return readCalibration(client, set);
    }
    int info[12] = {}, rc = 101;
    for (int i = 0; i < 20 && rc; i++) {
        usleep(100000);
        rc = infoFn(client, info);
    }
    if (rc || info[0] != 15 || info[1] != 291 || info[2] != 640 || info[3] != 481)
        return 4;
    int defaults[8] = {0, 30, 0, 3, 0, 1, 0, 60};
    memcpy(preview.bytes + 24, defaults, sizeof defaults);
    preview.bytes[56] = 1;
    auto put = [](int offset, int v) { memcpy(preview.bytes + offset, &v, 4); };
    put(104, 16);
    put(108, 8);
    put(0, info[1]);
    put(4, info[2]);
    put(8, info[3]);
    put(76, info[4]);
    put(80, info[5]);
    put(28, info[6]);
    put(48, info[7]);

    void *lib = dlopen("/system_ext/lib64/libpvrcamerareaderclient.so", RTLD_NOW | RTLD_LOCAL);
    if (!lib)
        return 5;
    auto make = (void *(*)(const char *))dlsym(lib, "createCameraReaderClient");
    auto stop = (int (*)(void *, int))dlsym(lib, "_ZN3PXR22CameraReaderClientImpl12stopReadDataEi");
    auto start = (int (*)(void *, int, Tree *))dlsym(
        lib, "_ZN3PXR22CameraReaderClientImpl13startReadDataEiRNSt3__13mapIPNS_11PreviewInfoENS1_10shared_"
             "ptrINS_16PvrFrameListenerEEENS1_4lessIS4_EENS1_9allocatorINS1_4pairIKS4_S7_EEEEEE");
    if (!make || !stop || !start)
        return 5;
    // The SDK indexes its diagnostic camera reader by this fixed name (reader 6).
    void *reader = make("testprogram");
    if (!reader)
        return 6;
    static void *callbacks[] = {(void *)destroy, (void *)destroy, (void *)onFrame, (void *)onError};
    static Listener listener{callbacks};
    static Node node{};
    static Tree tree{&node, &node, 1};
    node.parent = &tree.root;
    node.black = true;
    node.key = &preview;
    node.listener = &listener;
    alarm(12);
    if (start(reader, 15, &tree))
        return 7;
    alarm(0);
    unsigned last = 0;
    int idle = 0;
    while (!failure.load()) {
        pollfd fd{STDOUT_FILENO, 0, 0};
        if (poll(&fd, 1, 250) != 0)
            break;
        unsigned count = frames.load();
        if (count != last)
            idle = 0;
        else if (++idle >= 32)
            failure = 13;
        last = count;
    }
    alarm(3);
    if (stop(reader, 15))
        return 14;
    return failure.load();
}

int main(int argc, char **argv) {
    // Closing the ADB channel can terminate the shell before its EXIT trap runs.
    // Drop only this running executable, while its mapped pages are still usable.
    constexpr char prefix[] = "/data/local/tmp/picolhsync-";
    char path[128]{};
    ssize_t size = readlink("/proc/self/exe", path, sizeof path);
    if (size != sizeof(prefix) - 1 + 36 || strncmp(path, prefix, sizeof(prefix) - 1) || unlink(path)) {
        dprintf(STDOUT_FILENO, "E 15\n");
        return 15;
    }
    signal(SIGPIPE, SIG_IGN);
    if (argc == 2 && !strcmp(argv[1], "--calibrate")) {
        // Finish stopping the diagnostic recorder even if the ADB client disconnects.
        signal(SIGHUP, SIG_IGN);
        int rc = capture(true);
        if (rc)
            dprintf(STDOUT_FILENO, "E %d\n", rc);
        _exit(rc);
    }
    int flags = fcntl(STDOUT_FILENO, F_GETFL);
    if (flags < 0 || fcntl(STDOUT_FILENO, F_SETFL, flags | O_NONBLOCK) < 0)
        return 1;
    int rc = capture(false);
    if (rc)
        dprintf(STDOUT_FILENO, "E %d\n", rc);
    _exit(rc);
}
